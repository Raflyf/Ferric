//! Android native Oboe (`AAudio` with `OpenSL ES` and `i16` fallback) output backend.
//! Compiled exclusively on `target_os = "android"` so Windows Desktop `cpal` remains untouched.

use crate::engine::{AudioTelemetry, RingFrame, pop_epoch_frame_smooth};
use crate::{AudioError, AudioResult};
use oboe::{
    AudioApi, AudioOutputCallback, AudioOutputStream, AudioOutputStreamSafe, AudioStream,
    AudioStreamAsync, AudioStreamBase, AudioStreamBuilder, ContentType, DataCallbackResult, Output,
    PerformanceMode, SampleRateConversionQuality, SessionId, SharingMode, Stereo, Usage,
};
use std::ffi::{c_char, c_int};
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Arc, OnceLock};

unsafe extern "C" {
    fn __system_property_get(name: *const c_char, value: *mut c_char) -> c_int;
}

static LAST_OUTPUT_RATE: AtomicU32 = AtomicU32::new(48_000);

fn android_api_level() -> Option<u32> {
    static SDK: OnceLock<Option<u32>> = OnceLock::new();
    *SDK.get_or_init(|| {
        let mut buf = [0 as c_char; 92];
        // SAFETY: `ro.build.version.sdk` is a static NUL-terminated property key and `buf` has
        // Android Bionic's `PROP_VALUE_MAX` (92-byte) capacity.
        let len =
            unsafe { __system_property_get(c"ro.build.version.sdk".as_ptr(), buf.as_mut_ptr()) };
        if len <= 0 {
            return None;
        }
        let n = (len as usize).min(buf.len());
        // SAFETY: `buf` is initialized for `n` bytes by `__system_property_get`.
        let bytes: &[u8] = unsafe { std::slice::from_raw_parts(buf.as_ptr().cast::<u8>(), n) };
        std::str::from_utf8(bytes).ok()?.trim().parse::<u32>().ok()
    })
}

#[derive(Clone, Copy)]
enum SampleFormatChoice {
    F32,
    I16,
}

struct OboeRenderState {
    consumer: rtrb::Consumer<RingFrame>,
    telemetry: Arc<AudioTelemetry>,
    max_skip: usize,
    last_frame: [f32; 2],
}

impl OboeRenderState {
    fn new(
        consumer: rtrb::Consumer<RingFrame>,
        telemetry: Arc<AudioTelemetry>,
        ring_frames: usize,
    ) -> Self {
        Self {
            consumer,
            telemetry,
            max_skip: ring_frames.min(32_768),
            last_frame: [0.0, 0.0],
        }
    }

    #[inline]
    fn next_frame(&mut self, cur_epoch: u32) -> [f32; 2] {
        pop_epoch_frame_smooth(
            &mut self.consumer,
            cur_epoch,
            self.max_skip,
            &mut self.last_frame,
        )
    }
}

struct OboeRenderCallbackF32(OboeRenderState);

impl AudioOutputCallback for OboeRenderCallbackF32 {
    type FrameType = (f32, Stereo);

    fn on_audio_ready(
        &mut self,
        _stream: &mut dyn AudioOutputStreamSafe,
        frames: &mut [(f32, f32)],
    ) -> DataCallbackResult {
        self.0
            .telemetry
            .cb_heartbeat
            .fetch_add(1, Ordering::Relaxed);
        let cur_epoch = self.0.telemetry.active_epoch.load(Ordering::Acquire);
        for frame in frames.iter_mut() {
            let [l, r] = self.0.next_frame(cur_epoch);
            *frame = (l, r);
        }
        DataCallbackResult::Continue
    }

    fn on_error_after_close(
        &mut self,
        _stream: &mut dyn AudioOutputStreamSafe,
        _error: oboe::Error,
    ) {
        self.0.telemetry.mark_device_lost();
    }
}

struct OboeRenderCallbackI16(OboeRenderState);

impl AudioOutputCallback for OboeRenderCallbackI16 {
    type FrameType = (i16, Stereo);

    fn on_audio_ready(
        &mut self,
        _stream: &mut dyn AudioOutputStreamSafe,
        frames: &mut [(i16, i16)],
    ) -> DataCallbackResult {
        self.0
            .telemetry
            .cb_heartbeat
            .fetch_add(1, Ordering::Relaxed);
        let cur_epoch = self.0.telemetry.active_epoch.load(Ordering::Acquire);
        for frame in frames.iter_mut() {
            let [l, r] = self.0.next_frame(cur_epoch);
            let li = (l.clamp(-1.0, 1.0) * 32767.0).round() as i16;
            let ri = (r.clamp(-1.0, 1.0) * 32767.0).round() as i16;
            *frame = (li, ri);
        }
        DataCallbackResult::Continue
    }

    fn on_error_after_close(
        &mut self,
        _stream: &mut dyn AudioOutputStreamSafe,
        _error: oboe::Error,
    ) {
        self.0.telemetry.mark_device_lost();
    }
}

enum AndroidStreamKind {
    F32(AudioStreamAsync<Output, OboeRenderCallbackF32>),
    I16(AudioStreamAsync<Output, OboeRenderCallbackI16>),
}

impl AndroidStreamKind {
    fn start(&mut self) -> Result<(), String> {
        match self {
            Self::F32(s) => s.start().map_err(|e| format!("{e:?}")),
            Self::I16(s) => s.start().map_err(|e| format!("{e:?}")),
        }
    }

    fn pause(&mut self) -> Result<(), String> {
        match self {
            Self::F32(s) => s.pause().map_err(|e| format!("{e:?}")),
            Self::I16(s) => s.pause().map_err(|e| format!("{e:?}")),
        }
    }
}

pub(crate) struct AndroidOutputStream {
    stream: AndroidStreamKind,
}

impl AndroidOutputStream {
    pub(crate) fn play(&mut self) -> Result<(), String> {
        self.stream.start()
    }

    pub(crate) fn pause(&mut self) -> Result<(), String> {
        self.stream.pause()
    }
}

pub(crate) fn list_output_devices() -> Vec<String> {
    vec!["Android System Output".to_string()]
}

/// Opt into platform-default spatialization/system-effect behavior (`SpatializationBehavior::Auto`)
/// instead of Oboe C++'s internal fallback (`SpatializationBehavior::Never`).
///
/// `oboe 0.6.1` does not expose `set_spatialization_behavior()`, so `mSpatializationBehavior` stays
/// `Unspecified`, which `AudioStreamAAudio::open()` silently overwrites to `Never` on API 32+.
/// `Never` attaches `AUDIO_FLAG_NEVER_SPATIALIZE` (`0x8000`) to the stream's `AudioAttributes`,
/// causing OEM Dolby Atmos / DAP HALs (e.g. Xiaomi HyperOS) to disable content processing and
/// Volume Leveler (`dvle=0`), making native playback ~6-10 dB quieter than Spotify/YouTube/ExoPlayer.
fn enable_auto_spatialization<D, C, T>(builder: &mut AudioStreamBuilder<D, C, T>) {
    const {
        assert!(
            std::mem::size_of::<AudioStreamBuilder<D, C, T>>()
                == std::mem::size_of::<oboe_sys::oboe_AudioStreamBuilder>()
        );
        assert!(
            std::mem::align_of::<AudioStreamBuilder<D, C, T>>()
                == std::mem::align_of::<oboe_sys::oboe_AudioStreamBuilder>()
        );
    }
    // SAFETY: `oboe::AudioStreamBuilder` is `#[repr(transparent)]` over `AudioStreamBuilderHandle`,
    // which is `#[repr(transparent)]` over `oboe_sys::oboe_AudioStreamBuilder` (verified above by
    // compile-time size and alignment assertions). `oboe_AudioStreamBuilder_getBase` returns a valid
    // mutable pointer to the embedded `oboe_AudioStreamBase` struct for the lifetime of `builder`.
    unsafe {
        let raw_builder = (builder as *mut AudioStreamBuilder<D, C, T>)
            .cast::<oboe_sys::oboe_AudioStreamBuilder>();
        let base = oboe_sys::oboe_AudioStreamBuilder_getBase(raw_builder);
        if !base.is_null() {
            (*base).mSpatializationBehavior = oboe_sys::oboe_SpatializationBehavior_Auto;
        }
    }
}

fn open_oboe_stream(
    telemetry: &Arc<AudioTelemetry>,
    ring_frames: usize,
    api: AudioApi,
    fmt: SampleFormatChoice,
    session_id: SessionId,
) -> AudioResult<(AndroidStreamKind, rtrb::Producer<RingFrame>, u32)> {
    let (producer, consumer) = rtrb::RingBuffer::<RingFrame>::new(ring_frames);
    let state = OboeRenderState::new(consumer, Arc::clone(telemetry), ring_frames);

    let mut builder = AudioStreamBuilder::default()
        .set_audio_api(api)
        .set_performance_mode(PerformanceMode::None)
        .set_sharing_mode(SharingMode::Shared)
        .set_sample_rate_conversion_quality(SampleRateConversionQuality::Best)
        .set_format_conversion_allowed(true)
        .set_usage(Usage::Media)
        .set_content_type(ContentType::Music)
        .set_channel_count::<Stereo>();
    if session_id != SessionId::None {
        builder = builder.set_session_id(session_id);
    }
    if api != AudioApi::OpenSLES {
        enable_auto_spatialization(&mut builder);
    }

    let (kind, raw_rate) = match fmt {
        SampleFormatChoice::F32 => {
            let stream = builder
                .set_format::<f32>()
                .set_callback(OboeRenderCallbackF32(state))
                .open_stream()
                .map_err(|e| {
                    AudioError::Device(format!("oboe open_stream ({api:?}/f32) failed: {e:?}"))
                })?;
            let rate = stream.get_sample_rate();
            (AndroidStreamKind::F32(stream), rate)
        }
        SampleFormatChoice::I16 => {
            let stream = builder
                .set_format::<i16>()
                .set_callback(OboeRenderCallbackI16(state))
                .open_stream()
                .map_err(|e| {
                    AudioError::Device(format!("oboe open_stream ({api:?}/i16) failed: {e:?}"))
                })?;
            let rate = stream.get_sample_rate();
            (AndroidStreamKind::I16(stream), rate)
        }
    };

    let out_rate = u32::try_from(raw_rate).unwrap_or(48_000).max(8_000);
    Ok((kind, producer, out_rate))
}

fn open_with_exact_ring_and_start(
    telemetry: &Arc<AudioTelemetry>,
    initial_frames: usize,
    api: AudioApi,
    fmt: SampleFormatChoice,
    session_id: SessionId,
    start_playing: bool,
) -> AudioResult<(AndroidStreamKind, rtrb::Producer<RingFrame>, u32)> {
    let (mut stream, mut producer, mut out_rate) =
        open_oboe_stream(telemetry, initial_frames, api, fmt, session_id)?;

    let desired_frames =
        ((out_rate as usize).saturating_mul(250) / 1_000).clamp(initial_frames, 48_000);
    if desired_frames > initial_frames {
        drop(stream);
        let (rebuilt_stream, rebuilt_producer, rebuilt_rate) =
            open_oboe_stream(telemetry, desired_frames, api, fmt, session_id)?;
        stream = rebuilt_stream;
        producer = rebuilt_producer;
        out_rate = rebuilt_rate;
    }

    if start_playing {
        stream
            .start()
            .map_err(|e| AudioError::Device(format!("oboe start ({api:?}) failed: {e}")))?;
    }

    Ok((stream, producer, out_rate))
}

pub(crate) fn build_output_stream_and_producer(
    telemetry: &Arc<AudioTelemetry>,
    _preferred_device: Option<&str>,
    start_playing: bool,
) -> AudioResult<(AndroidOutputStream, rtrb::Producer<RingFrame>, u32, String)> {
    // 250 ms ring capacity sized from the last observed hardware output rate (default 48 kHz =
    // 12,000 frames) to avoid redundant HAL reopen churn across USB DACs.
    let cached_rate = LAST_OUTPUT_RATE.load(Ordering::Relaxed);
    let initial_frames = ((cached_rate as usize).saturating_mul(250) / 1_000).clamp(12_000, 48_000);

    // Android 9 (API 28) AAudio HALs on several OEMs (Samsung Exynos, MediaTek, MIUI 10/11)
    // suffer silent streams or deadlocks on shared float output; prefer OpenSL ES there and fall
    // back to OpenSL ES / i16 across all API levels if primary stream open or start fails.
    // On API 29+, prefer allocating an Android audio session ID so OEM system effects (Dolby
    // Atmos / MiSound / SoundAlive / Dirac) attach consistently with standard media players.
    let candidates: [(AudioApi, SampleFormatChoice, SessionId); 5] = if matches!(android_api_level(), Some(v) if v <= 28)
    {
        [
            (AudioApi::OpenSLES, SampleFormatChoice::F32, SessionId::None),
            (AudioApi::OpenSLES, SampleFormatChoice::I16, SessionId::None),
            (
                AudioApi::Unspecified,
                SampleFormatChoice::F32,
                SessionId::Allocate,
            ),
            (
                AudioApi::Unspecified,
                SampleFormatChoice::F32,
                SessionId::None,
            ),
            (
                AudioApi::Unspecified,
                SampleFormatChoice::I16,
                SessionId::None,
            ),
        ]
    } else {
        [
            (
                AudioApi::Unspecified,
                SampleFormatChoice::F32,
                SessionId::Allocate,
            ),
            (
                AudioApi::Unspecified,
                SampleFormatChoice::F32,
                SessionId::None,
            ),
            (AudioApi::OpenSLES, SampleFormatChoice::F32, SessionId::None),
            (AudioApi::OpenSLES, SampleFormatChoice::I16, SessionId::None),
            (
                AudioApi::Unspecified,
                SampleFormatChoice::I16,
                SessionId::None,
            ),
        ]
    };

    let mut last_err: Option<AudioError> = None;
    for (api, fmt, session_id) in candidates {
        match open_with_exact_ring_and_start(
            telemetry,
            initial_frames,
            api,
            fmt,
            session_id,
            start_playing,
        ) {
            Ok((stream, producer, out_rate)) => {
                LAST_OUTPUT_RATE.store(out_rate, Ordering::Relaxed);
                telemetry.output_rate.store(out_rate, Ordering::Relaxed);
                return Ok((
                    AndroidOutputStream { stream },
                    producer,
                    out_rate,
                    "Android System Output".to_string(),
                ));
            }
            Err(err) => {
                last_err = Some(err);
            }
        }
    }

    Err(last_err
        .unwrap_or_else(|| AudioError::Device("oboe failed all fallback streams".to_string())))
}
