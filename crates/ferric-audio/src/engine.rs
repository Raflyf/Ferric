use crate::dsp::{
    BassSwapMixer, SpectrumAnalyzer8, StereoEqProcessor, db_to_linear, smooth_fade_envelope,
};
use crate::{AudioError, AudioResult};
#[cfg(not(target_os = "android"))]
use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use ferric_core::eq::EqConfig;
use ferric_core::models::{FadeCurve, PlaybackDspSettings};
use rubato::audioadapter_buffers::direct::InterleavedSlice;
use rubato::{
    Adjustable, Async, FixedAsync, Indexing, Resampler, SincInterpolationParameters,
    SincInterpolationType, WindowFunction,
};
use std::path::{Path, PathBuf};
#[cfg(target_os = "android")]
use std::sync::OnceLock;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::Duration;
#[cfg(target_os = "android")]
use std::time::Instant;

/// Grace window on Android between Oboe `on_error_after_close` and reopening the default output
/// stream when playback was active. Gives `ACTION_AUDIO_BECOMING_NOISY` / `AudioDeviceCallback`
/// time to pause on headset/Bluetooth unplug so audio never blasts briefly out of the phone speaker,
/// while still auto-resuming smoothly when headphones/Bluetooth connect.
#[cfg(target_os = "android")]
const ANDROID_DISCONNECT_GRACE_MS: u64 = 320;

#[cfg(target_os = "android")]
#[inline]
fn monotonic_ms() -> u64 {
    static START: OnceLock<Instant> = OnceLock::new();
    // Always return >= 1 so the very first disconnect never stores `0` and never bypasses
    // the `lost_at != 0` guard for `ANDROID_DISCONNECT_GRACE_MS`.
    (START.get_or_init(Instant::now).elapsed().as_millis() as u64).saturating_add(1)
}
use symphonia::core::codecs::audio::{AudioDecoder, AudioDecoderOptions};
use symphonia::core::codecs::registry::CodecRegistry;
use symphonia::core::common::{Limit, Tier};
use symphonia::core::errors::Error as SymphoniaError;
use symphonia::core::formats::probe::Hint;
use symphonia::core::formats::{FormatOptions, FormatReader, SeekMode, SeekTo, TrackType};
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;
use symphonia::core::units::{Duration as SymDuration, Time};
use symphonia_opus::OpusDecoder;

/// Lock-free atomic snapshot read by the UI thread with zero mutex contention.
#[derive(Debug, Default)]
pub struct AudioTelemetry {
    pub is_playing: AtomicBool,
    pub position_ms: AtomicU64,
    pub duration_ms: AtomicU64,
    pub sample_rate: AtomicU32,
    pub output_rate: AtomicU32,
    pub track_finished_seq: AtomicU64,
    /// `true` when `Deck B` was already promoted gaplessly/crossfaded to `Deck A` on the most
    /// recent `track_finished_seq` increment so the UI updates metadata without cutting audio.
    pub auto_transitioned: AtomicBool,
    /// `true` while Deck A and Deck B are actively overlapping in a crossfade transition.
    pub is_crossfading: AtomicBool,
    /// Set to `true` when the frontend does not consume `spectrum_bins`, skipping DSP DFT work.
    pub spectrum_disabled: AtomicBool,
    /// Lock-free 8-band visualizer energy levels (`0..=1000`).
    pub spectrum_bins: [AtomicU32; 8],
    /// Monotonic epoch incremented on seek/load/stop so the RT callback drops stale frames
    /// without a race between `flush_ring` and newly pushed samples.
    pub(crate) active_epoch: AtomicU32,
    /// Set to `true` when WASAPI/cpal reports a stream disconnect or device stall.
    pub(crate) device_lost: AtomicBool,
    /// Monotonic counter incremented on every `mark_device_lost()` so a stale recovery or
    /// device-switch builder never clears a newer disconnect that arrived mid-build.
    pub(crate) device_lost_seq: AtomicU64,
    /// Monotonic counter bumped when `AudioEngine::send()` wakes playback so `decode_loop`
    /// never sets `idle_silent = true` across a concurrent Play/Load wake.
    pub(crate) wake_seq: AtomicU64,
    /// Monotonic timestamp (ms) when `mark_device_lost()` fired on Android.
    #[cfg(target_os = "android")]
    pub(crate) device_lost_at_ms: AtomicU64,
    /// Preserves intent to resume playback once a disconnected audio output recovers.
    pub(crate) resume_on_recovery: AtomicBool,
    /// Monotonic counter bumped on pause/stop/load-paused commands so a failing HAL `stream.play()`
    /// inside recovery or device switch never re-arms `resume_on_recovery` after a newer Pause/Stop.
    pub(crate) pause_intent_seq: AtomicU64,
    /// Incremented by the audio output callback on every render burst to detect silent stalls.
    pub(crate) cb_heartbeat: AtomicU64,
    /// Set to `true` once paused/stopped playback has finished microfade + ring-buffer drain so
    /// the host WASAPI stream can pause at 0 Hz CPU until the next play command.
    pub(crate) idle_silent: AtomicBool,
    /// `true` while `Deck A` has a loaded audio stream so `TogglePlayPause` only wakes a
    /// suspended output device when actually transitioning from paused to playing.
    pub(crate) has_deck: AtomicBool,
    /// Monotonic counter incremented when primary/crossfade deck open succeeds.
    pub load_ok_seq: AtomicU64,
    /// Monotonic counter incremented when primary/crossfade deck open fails.
    pub load_error_seq: AtomicU64,
    /// Monotonic counter incremented when an explicit `SeekMs` fails.
    pub seek_error_seq: AtomicU64,
    /// Human-readable error message from the most recent decode/seek failure (never locked in RT callback).
    last_error: Mutex<Option<String>>,
    /// Dedicated load-error message so a subsequent seek never clobbers a decode failure.
    last_load_error: Mutex<Option<String>>,
    /// Dedicated seek-error message.
    last_seek_error: Mutex<Option<String>>,
    /// Immediate wake signal for the background audio recovery supervisor thread.
    pub(crate) supervisor_wake: (Mutex<bool>, Condvar),
}

impl AudioTelemetry {
    #[inline]
    pub fn snapshot(&self) -> TelemetrySnapshot {
        // Acquire-load sequence counters FIRST so subsequent loads observe the metadata and
        // `auto_transitioned` writes published before `fetch_add(1, AcqRel)`.
        let track_finished_seq = self.track_finished_seq.load(Ordering::Acquire);
        let load_ok_seq = self.load_ok_seq.load(Ordering::Acquire);
        let load_error_seq = self.load_error_seq.load(Ordering::Acquire);
        let seek_error_seq = self.seek_error_seq.load(Ordering::Acquire);
        let auto_transitioned = self.auto_transitioned.load(Ordering::Acquire);
        let device_lost = self.device_lost.load(Ordering::Acquire);
        let is_playing = self.is_playing.load(Ordering::Acquire) && !device_lost;
        let mut bins = [0_u32; 8];
        if !self.spectrum_disabled.load(Ordering::Relaxed) {
            for (dst, slot) in bins.iter_mut().zip(&self.spectrum_bins) {
                *dst = slot.load(Ordering::Relaxed);
            }
        }
        TelemetrySnapshot {
            is_playing,
            position_ms: self.position_ms.load(Ordering::Relaxed),
            duration_ms: self.duration_ms.load(Ordering::Relaxed),
            sample_rate: self.sample_rate.load(Ordering::Relaxed),
            output_rate: self.output_rate.load(Ordering::Relaxed),
            track_finished_seq,
            auto_transitioned,
            is_crossfading: self.is_crossfading.load(Ordering::Relaxed),
            spectrum_bins: bins,
            load_ok_seq,
            load_error_seq,
            seek_error_seq,
            device_lost,
        }
    }

    pub fn last_error(&self) -> Option<String> {
        self.last_error
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .clone()
    }

    pub fn last_load_error(&self) -> Option<String> {
        self.last_load_error
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .clone()
    }

    pub fn last_seek_error(&self) -> Option<String> {
        self.last_seek_error
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .clone()
    }

    pub(crate) fn record_load_error(&self, msg: String) {
        *self
            .last_load_error
            .lock()
            .unwrap_or_else(|p| p.into_inner()) = Some(msg.clone());
        *self.last_error.lock().unwrap_or_else(|p| p.into_inner()) = Some(msg);
        self.load_error_seq.fetch_add(1, Ordering::AcqRel);
    }

    pub(crate) fn record_seek_error(&self, msg: String) {
        *self
            .last_seek_error
            .lock()
            .unwrap_or_else(|p| p.into_inner()) = Some(msg.clone());
        *self.last_error.lock().unwrap_or_else(|p| p.into_inner()) = Some(msg);
        self.seek_error_seq.fetch_add(1, Ordering::AcqRel);
    }

    pub(crate) fn wake_supervisor(&self) {
        let (lock, cv) = &self.supervisor_wake;
        let mut flag = lock.lock().unwrap_or_else(|p| p.into_inner());
        *flag = true;
        cv.notify_all();
    }

    pub(crate) fn mark_device_lost(&self) {
        self.device_lost_seq.fetch_add(1, Ordering::AcqRel);
        if self.is_playing.swap(false, Ordering::AcqRel) {
            self.resume_on_recovery.store(true, Ordering::Release);
        }
        #[cfg(target_os = "android")]
        self.device_lost_at_ms
            .store(monotonic_ms(), Ordering::Release);
        self.device_lost.store(true, Ordering::Release);
        self.wake_supervisor();
    }

    #[inline]
    pub(crate) fn bump_epoch(&self) -> u32 {
        self.active_epoch
            .fetch_add(1, Ordering::AcqRel)
            .wrapping_add(1)
    }

    #[inline]
    fn store_spectrum(&self, bins: [u32; 8]) {
        for (slot, val) in self.spectrum_bins.iter().zip(bins) {
            slot.store(val, Ordering::Relaxed);
        }
    }
}

#[derive(Debug, Clone, Copy, Default)]
pub struct TelemetrySnapshot {
    pub is_playing: bool,
    pub position_ms: u64,
    pub duration_ms: u64,
    pub sample_rate: u32,
    pub output_rate: u32,
    pub track_finished_seq: u64,
    pub auto_transitioned: bool,
    pub is_crossfading: bool,
    pub spectrum_bins: [u32; 8],
    pub load_ok_seq: u64,
    pub load_error_seq: u64,
    pub seek_error_seq: u64,
    pub device_lost: bool,
}

#[derive(Debug)]
pub enum EngineCommand {
    LoadAndPlay(PathBuf),
    LoadAndPlayTrack {
        path: PathBuf,
        replay_gain_db: i32,
        fallback_duration_ms: u64,
        seek_ms: u64,
    },
    LoadPausedTrack {
        path: PathBuf,
        replay_gain_db: i32,
        fallback_duration_ms: u64,
        seek_ms: u64,
    },
    CrossfadeToTrack {
        path: PathBuf,
        replay_gain_db: i32,
        fallback_duration_ms: u64,
        overlap_ms: u32,
    },
    QueueNext(Option<PathBuf>),
    QueueNextTrack {
        path: Option<PathBuf>,
        same_album_consecutive: bool,
        replay_gain_db: i32,
        fallback_duration_ms: u64,
    },
    Play,
    Pause,
    TogglePlayPause,
    Stop,
    SeekMs(u64),
    SetVolume(f32),
    /// Multiplicative audio-focus ducking (`true` ramps smoothly to `0.25x`, `false` restores `1.0x`)
    /// without altering the user's persisted volume setting.
    SetDucking(bool),
    SetEq(EqConfig),
    SetCrossfadeMs(u32),
    SetDspSettings(PlaybackDspSettings),
    #[doc(hidden)]
    ReplaceOutputRing {
        producer: rtrb::Producer<(u32, [f32; 2])>,
        out_rate: u32,
    },
    Shutdown,
}

#[inline]
pub(crate) fn pop_epoch_frame_smooth(
    consumer: &mut rtrb::Consumer<(u32, [f32; 2])>,
    active_epoch: u32,
    max_skip: usize,
    last_frame: &mut [f32; 2],
) -> [f32; 2] {
    for _ in 0..max_skip {
        match consumer.pop() {
            Ok((ep, frame)) if ep == active_epoch => {
                *last_frame = frame;
                return frame;
            }
            Ok(_) => continue,
            Err(_) => {
                // Smooth exponential tail (~2 ms decay at 48 kHz) avoids step-cliff crackle on brief underruns.
                last_frame[0] *= 0.96;
                last_frame[1] *= 0.96;
                if last_frame[0].abs() < 1e-5 && last_frame[1].abs() < 1e-5 {
                    *last_frame = [0.0, 0.0];
                }
                return *last_frame;
            }
        }
    }
    *last_frame = [0.0, 0.0];
    [0.0, 0.0]
}

pub(crate) type RingFrame = (u32, [f32; 2]);

/// Smooth multiplicative gain ramp for Android transient audio-focus ducking.
#[derive(Debug, Clone, Copy)]
pub(crate) struct DuckingState {
    ducked: bool,
    current_gain: f32,
}

impl Default for DuckingState {
    fn default() -> Self {
        Self {
            ducked: false,
            current_gain: 1.0,
        }
    }
}

impl DuckingState {
    const DUCK_TARGET_GAIN: f32 = 0.25;
    const RAMP_SECS: f32 = 0.12;

    pub(crate) fn set_ducked(&mut self, ducked: bool) {
        self.ducked = ducked;
    }

    #[cfg(test)]
    pub(crate) fn current_gain(self) -> f32 {
        self.current_gain
    }

    pub(crate) fn step_block(&mut self, frames: usize, out_rate: u32) {
        let target = if self.ducked {
            Self::DUCK_TARGET_GAIN
        } else {
            1.0
        };
        let diff = target - self.current_gain;
        if diff.abs() < 1e-4 {
            self.current_gain = target;
            return;
        }
        let ramp_frames = (out_rate.max(8_000) as f32 * Self::RAMP_SECS).max(1.0);
        let max_delta = (frames as f32 / ramp_frames).clamp(0.005, 1.0);
        if diff > 0.0 {
            self.current_gain = (self.current_gain + max_delta).min(target);
        } else {
            self.current_gain = (self.current_gain - max_delta).max(target);
        }
    }

    #[inline]
    pub(crate) fn effective_volume(self, user_volume: f32) -> f32 {
        (user_volume * self.current_gain).clamp(0.0, 1.5)
    }
}

#[cfg(not(target_os = "android"))]
struct PlatformOutputStream(cpal::Stream);

#[cfg(not(target_os = "android"))]
impl PlatformOutputStream {
    fn play(&mut self) -> Result<(), String> {
        self.0.play().map_err(|e| e.to_string())
    }

    fn pause(&mut self) -> Result<(), String> {
        self.0.pause().map_err(|e| e.to_string())
    }
}

#[cfg(target_os = "android")]
struct PlatformOutputStream(crate::android_oboe::AndroidOutputStream);

#[cfg(target_os = "android")]
impl PlatformOutputStream {
    fn play(&mut self) -> Result<(), String> {
        self.0.play()
    }

    fn pause(&mut self) -> Result<(), String> {
        self.0.pause()
    }
}

type OutputStreamBundle = (PlatformOutputStream, rtrb::Producer<RingFrame>, u32, String);

/// Enumerate available audio output device names on the host (deduplicated, sorted).
pub fn list_output_devices() -> Vec<String> {
    #[cfg(target_os = "android")]
    {
        crate::android_oboe::list_output_devices()
    }
    #[cfg(not(target_os = "android"))]
    {
        let host = cpal::default_host();
        let Ok(devices) = host.output_devices() else {
            return Vec::new();
        };
        let mut names = Vec::new();
        for dev in devices {
            if let Ok(desc) = dev.description() {
                let name = desc.name().trim().to_string();
                if !name.is_empty() && !names.iter().any(|existing: &String| existing == &name) {
                    names.push(name);
                }
            }
        }
        names.sort_by(|a, b| ferric_core::text::cmp_ascii_icase(a, b));
        names
    }
}

#[cfg(not(target_os = "android"))]
fn select_output_device(
    host: &cpal::Host,
    preferred_name: Option<&str>,
) -> AudioResult<(cpal::Device, String)> {
    if let Some(target) = preferred_name.map(str::trim).filter(|s| !s.is_empty())
        && let Ok(devices) = host.output_devices()
    {
        for dev in devices {
            if let Ok(desc) = dev.description()
                && desc.name().trim().eq_ignore_ascii_case(target)
            {
                let resolved = desc.name().trim().to_string();
                return Ok((dev, resolved));
            }
        }
    }
    let device = host
        .default_output_device()
        .ok_or(AudioError::NoOutputDevice)?;
    let active_name = device
        .description()
        .ok()
        .map(|d| d.name().trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "System Default".to_string());
    Ok((device, active_name))
}

#[cfg(target_os = "android")]
fn build_output_stream_and_producer(
    telemetry: &Arc<AudioTelemetry>,
    preferred_device: Option<&str>,
    start_playing: bool,
) -> AudioResult<OutputStreamBundle> {
    let (stream, producer, out_rate, name) = crate::android_oboe::build_output_stream_and_producer(
        telemetry,
        preferred_device,
        start_playing,
    )?;
    Ok((PlatformOutputStream(stream), producer, out_rate, name))
}

#[cfg(not(target_os = "android"))]
fn build_output_stream_and_producer(
    telemetry: &Arc<AudioTelemetry>,
    preferred_device: Option<&str>,
    start_playing: bool,
) -> AudioResult<OutputStreamBundle> {
    let host = cpal::default_host();
    let (device, active_name) = select_output_device(&host, preferred_device)?;
    let default_cfg = device
        .default_output_config()
        .map_err(|e| AudioError::Device(e.to_string()))?;

    let out_rate = default_cfg.sample_rate().max(8_000);
    let out_channels = usize::from(default_cfg.channels()).max(1);
    let sample_format = default_cfg.sample_format();
    let stream_cfg: cpal::StreamConfig = default_cfg.into();

    // ~260 ms wait-free SPSC ring buffer of epoch-tagged atomic stereo `[L, R]` frames.
    let ring_frames = ((out_rate as usize * 260) / 1000).max(4096);
    let (producer, mut consumer) = rtrb::RingBuffer::<(u32, [f32; 2])>::new(ring_frames);

    telemetry.output_rate.store(out_rate, Ordering::Relaxed);
    let cb_telemetry = Arc::clone(telemetry);
    let err_telemetry = Arc::clone(telemetry);

    let err_fn = move |_err| {
        err_telemetry.mark_device_lost();
    };

    let max_skip = ring_frames.min(16_384);
    let mut last_f32 = [0.0_f32; 2];
    let mut last_i16 = [0.0_f32; 2];
    let mut last_i32 = [0.0_f32; 2];
    let mut last_other = [0.0_f32; 2];
    let stream = match sample_format {
        cpal::SampleFormat::F32 => device.build_output_stream(
            stream_cfg,
            move |data: &mut [f32], _: &cpal::OutputCallbackInfo| {
                cb_telemetry.cb_heartbeat.fetch_add(1, Ordering::Relaxed);
                let cur_epoch = cb_telemetry.active_epoch.load(Ordering::Acquire);
                for frame in data.chunks_exact_mut(out_channels) {
                    let [l, r] =
                        pop_epoch_frame_smooth(&mut consumer, cur_epoch, max_skip, &mut last_f32);
                    if out_channels == 1 {
                        frame[0] = 0.5 * (l + r);
                    } else {
                        frame[0] = l;
                        frame[1] = r;
                        for ch in frame.iter_mut().skip(2) {
                            *ch = 0.0;
                        }
                    }
                }
            },
            err_fn,
            None,
        ),
        cpal::SampleFormat::I16 => device.build_output_stream(
            stream_cfg,
            {
                let mut dither_state: u32 = 0x9E37_79B9;
                move |data: &mut [i16], _: &cpal::OutputCallbackInfo| {
                    cb_telemetry.cb_heartbeat.fetch_add(1, Ordering::Relaxed);
                    let cur_epoch = cb_telemetry.active_epoch.load(Ordering::Acquire);
                    // Triangular-PDF (TPDF) 1-LSB dither eliminates harmonic quantization distortion at 16-bit output.
                    let mut next_tpdf = || -> f32 {
                        let mut next_u = || -> f32 {
                            dither_state ^= dither_state << 13;
                            dither_state ^= dither_state >> 17;
                            dither_state ^= dither_state << 5;
                            (dither_state >> 8) as f32 * (1.0 / 16_777_216.0)
                        };
                        (next_u() - next_u()) * (1.0 / 32_767.0)
                    };
                    for frame in data.chunks_exact_mut(out_channels) {
                        let [l, r] = pop_epoch_frame_smooth(
                            &mut consumer,
                            cur_epoch,
                            max_skip,
                            &mut last_i16,
                        );
                        let dl = l + next_tpdf();
                        let dr = r + next_tpdf();
                        let to_i16 = |s: f32| (s.clamp(-1.0, 1.0) * 32767.0).round() as i16;
                        if out_channels == 1 {
                            frame[0] = to_i16(0.5 * (dl + dr));
                        } else {
                            frame[0] = to_i16(dl);
                            frame[1] = to_i16(dr);
                            for ch in frame.iter_mut().skip(2) {
                                *ch = 0;
                            }
                        }
                    }
                }
            },
            err_fn,
            None,
        ),
        cpal::SampleFormat::I32 => device.build_output_stream(
            stream_cfg,
            move |data: &mut [i32], _: &cpal::OutputCallbackInfo| {
                cb_telemetry.cb_heartbeat.fetch_add(1, Ordering::Relaxed);
                let cur_epoch = cb_telemetry.active_epoch.load(Ordering::Acquire);
                for frame in data.chunks_exact_mut(out_channels) {
                    let [l, r] =
                        pop_epoch_frame_smooth(&mut consumer, cur_epoch, max_skip, &mut last_i32);
                    let to_i32 =
                        |s: f32| (f64::from(s.clamp(-1.0, 1.0)) * 2_147_483_647.0).round() as i32;
                    if out_channels == 1 {
                        frame[0] = to_i32(0.5 * (l + r));
                    } else {
                        frame[0] = to_i32(l);
                        frame[1] = to_i32(r);
                        for ch in frame.iter_mut().skip(2) {
                            *ch = 0;
                        }
                    }
                }
            },
            err_fn,
            None,
        ),
        _ => device.build_output_stream(
            stream_cfg,
            move |data: &mut [f32], _: &cpal::OutputCallbackInfo| {
                cb_telemetry.cb_heartbeat.fetch_add(1, Ordering::Relaxed);
                let cur_epoch = cb_telemetry.active_epoch.load(Ordering::Acquire);
                for frame in data.chunks_exact_mut(out_channels) {
                    let [l, r] =
                        pop_epoch_frame_smooth(&mut consumer, cur_epoch, max_skip, &mut last_other);
                    if out_channels == 1 {
                        frame[0] = 0.5 * (l + r);
                    } else {
                        frame[0] = l;
                        frame[1] = r;
                        for ch in frame.iter_mut().skip(2) {
                            *ch = 0.0;
                        }
                    }
                }
            },
            err_fn,
            None,
        ),
    }
    .map_err(|e| AudioError::Device(e.to_string()))?;

    let mut wrapped = PlatformOutputStream(stream);
    if start_playing {
        wrapped.play().map_err(AudioError::Device)?;
    }

    Ok((wrapped, producer, out_rate, active_name))
}

struct OutputSlotState {
    stream: Option<PlatformOutputStream>,
    preferred_device: Option<String>,
    active_device_name: String,
    stream_paused: bool,
    last_recovery_attempt: Option<std::time::Instant>,
    switch_epoch: u64,
}

fn poll_recovery_inner(
    slot_lock: &Mutex<OutputSlotState>,
    telemetry: &Arc<AudioTelemetry>,
    cmd_tx: &Sender<EngineCommand>,
) -> bool {
    let (preferred_device, old_stream, expected_epoch) = {
        let mut slot = slot_lock
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        if !slot.stream_paused
            && telemetry.idle_silent.load(Ordering::Acquire)
            && !telemetry.is_playing.load(Ordering::Acquire)
            && let Some(stream) = slot.stream.as_mut()
        {
            let _ = stream.pause();
            slot.stream_paused = true;
        }
        if !telemetry.device_lost.load(Ordering::Acquire) {
            return false;
        }
        #[cfg(target_os = "android")]
        if telemetry.resume_on_recovery.load(Ordering::Acquire) {
            let lost_at = telemetry.device_lost_at_ms.load(Ordering::Acquire);
            if lost_at != 0 && monotonic_ms().saturating_sub(lost_at) < ANDROID_DISCONNECT_GRACE_MS
            {
                return false;
            }
        }
        let now = std::time::Instant::now();
        if let Some(prev) = slot.last_recovery_attempt
            && now.duration_since(prev) < Duration::from_millis(1_500)
        {
            return false;
        }
        slot.last_recovery_attempt = Some(now);
        slot.switch_epoch = slot.switch_epoch.wrapping_add(1);
        (
            slot.preferred_device.clone(),
            slot.stream.take(),
            slot.switch_epoch,
        )
    };
    drop(old_stream);

    let lost_seq_before = telemetry.device_lost_seq.load(Ordering::Acquire);
    let want_play = telemetry.is_playing.load(Ordering::Acquire)
        || telemetry.resume_on_recovery.load(Ordering::Acquire);
    match build_output_stream_and_producer(telemetry, preferred_device.as_deref(), want_play) {
        Ok((mut new_stream, new_producer, new_rate, active_name)) => {
            let mut slot = slot_lock
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            if slot.switch_epoch != expected_epoch {
                drop(slot);
                drop(new_stream);
                return false;
            }
            let pause_before = telemetry.pause_intent_seq.load(Ordering::Acquire);
            let should_play = telemetry.is_playing.load(Ordering::Acquire)
                || telemetry.resume_on_recovery.swap(false, Ordering::AcqRel);
            let mut final_play = false;
            if should_play {
                let no_newer_pause_before =
                    telemetry.pause_intent_seq.load(Ordering::Acquire) == pause_before;
                if !no_newer_pause_before {
                    let _ = new_stream.pause();
                } else if !want_play && new_stream.play().is_err() {
                    // Never store an orphaned stream whose freshly built `new_producer` is dropped.
                    slot.stream_paused = true;
                    drop(slot);
                    drop(new_stream);
                    if telemetry.pause_intent_seq.load(Ordering::Acquire) == pause_before {
                        telemetry.resume_on_recovery.store(true, Ordering::Release);
                    }
                    telemetry.mark_device_lost();
                    return false;
                } else if telemetry.pause_intent_seq.load(Ordering::Acquire) != pause_before {
                    let _ = new_stream.pause();
                } else {
                    telemetry.is_playing.store(true, Ordering::Release);
                    final_play = true;
                }
            } else if want_play {
                let _ = new_stream.pause();
            }
            slot.stream = Some(new_stream);
            slot.stream_paused = !final_play;
            if telemetry.device_lost_seq.load(Ordering::Acquire) == lost_seq_before {
                telemetry.device_lost.store(false, Ordering::Release);
            } else {
                telemetry.wake_supervisor();
            }
            slot.active_device_name = active_name;
            let _ = cmd_tx.send(EngineCommand::ReplaceOutputRing {
                producer: new_producer,
                out_rate: new_rate,
            });
            true
        }
        Err(_) => {
            // Move active playback intent into resume_on_recovery so decode_loop sleeps
            // instead of spinning while recovery waits, and Pause still cancels resume.
            telemetry.mark_device_lost();
            let mut slot = slot_lock
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            if slot.switch_epoch == expected_epoch {
                slot.stream_paused = true;
            }
            false
        }
    }
}

pub struct AudioEngine {
    cmd_tx: Sender<EngineCommand>,
    telemetry: Arc<AudioTelemetry>,
    output_slot: Arc<Mutex<OutputSlotState>>,
    decode_handle: Option<thread::JoinHandle<()>>,
    supervisor_stop: Arc<AtomicBool>,
    supervisor_handle: Option<thread::JoinHandle<()>>,
    headless: bool,
    preferred_device: Option<String>,
    active_device_name: String,
}

impl AudioEngine {
    /// Start the real-time output stream on the system default device.
    pub fn start(initial_eq: EqConfig) -> AudioResult<Self> {
        Self::start_with_device(initial_eq, None)
    }

    /// Start the real-time output stream on `preferred_device` with an internal background
    /// supervisor thread that handles idle-silent suspension and Bluetooth/headset disconnect
    /// recovery even when no UI frame loop is running (recommended for Android background service).
    pub fn start_supervised(
        initial_eq: EqConfig,
        preferred_device: Option<String>,
    ) -> AudioResult<Self> {
        Self::start_internal(initial_eq, preferred_device, true)
    }

    /// Start the real-time output stream on `preferred_device` (falling back to the
    /// system default device when `None` or unavailable) and dedicated dual-deck decode+DSP thread.
    pub fn start_with_device(
        initial_eq: EqConfig,
        preferred_device: Option<String>,
    ) -> AudioResult<Self> {
        Self::start_internal(initial_eq, preferred_device, false)
    }

    fn start_internal(
        initial_eq: EqConfig,
        preferred_device: Option<String>,
        with_supervisor: bool,
    ) -> AudioResult<Self> {
        let telemetry = Arc::new(AudioTelemetry::default());
        telemetry.idle_silent.store(true, Ordering::Relaxed);
        let cleaned_pref = preferred_device
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(ToOwned::to_owned);
        let (stream, producer, out_rate, active_device_name) =
            build_output_stream_and_producer(&telemetry, cleaned_pref.as_deref(), false)?;

        let (cmd_tx, cmd_rx) = mpsc::channel();
        let thread_telemetry = Arc::clone(&telemetry);
        let handle = thread::Builder::new()
            .name("ferric-audio-dsp".to_string())
            .spawn(move || {
                decode_loop(
                    cmd_rx,
                    producer,
                    out_rate,
                    initial_eq,
                    thread_telemetry,
                    false,
                );
            })?;

        let output_slot = Arc::new(Mutex::new(OutputSlotState {
            stream: Some(stream),
            preferred_device: cleaned_pref.clone(),
            active_device_name: active_device_name.clone(),
            stream_paused: true,
            last_recovery_attempt: None,
            switch_epoch: 0,
        }));
        let supervisor_stop = Arc::new(AtomicBool::new(false));
        let supervisor_handle = if with_supervisor {
            let sup_slot = Arc::clone(&output_slot);
            let sup_tel = Arc::clone(&telemetry);
            let sup_tx = cmd_tx.clone();
            let sup_stop = Arc::clone(&supervisor_stop);
            thread::Builder::new()
                .name("ferric-audio-sup".to_string())
                .spawn(move || {
                    let (wake_lock, wake_cv) = &sup_tel.supervisor_wake;
                    while !sup_stop.load(Ordering::Acquire) {
                        poll_recovery_inner(&sup_slot, &sup_tel, &sup_tx);
                        let dev_lost = sup_tel.device_lost.load(Ordering::Acquire);
                        let active = sup_tel.is_playing.load(Ordering::Acquire)
                            || dev_lost
                            || !sup_tel.idle_silent.load(Ordering::Acquire);
                        let mut guard = wake_lock.lock().unwrap_or_else(|p| p.into_inner());
                        if sup_stop.load(Ordering::Acquire) {
                            break;
                        }
                        if *guard {
                            *guard = false;
                            continue;
                        }
                        if active {
                            let wait_ms = if dev_lost { 100 } else { 450 };
                            let (g, _) = wake_cv
                                .wait_timeout(guard, Duration::from_millis(wait_ms))
                                .unwrap_or_else(|p| p.into_inner());
                            let mut g = g;
                            *g = false;
                        } else {
                            // Standby while paused & drained: sleep indefinitely until Play/Drop wakes us.
                            let (g, _) = wake_cv
                                .wait_timeout(guard, Duration::from_secs(30))
                                .unwrap_or_else(|p| p.into_inner());
                            let mut g = g;
                            *g = false;
                        }
                    }
                })
                .ok()
        } else {
            None
        };

        Ok(Self {
            cmd_tx,
            telemetry,
            output_slot,
            decode_handle: Some(handle),
            supervisor_stop,
            supervisor_handle,
            headless: false,
            preferred_device: cleaned_pref,
            active_device_name,
        })
    }

    /// Headless no-device fallback (used when no sound card is attached, e.g., CI runners).
    pub fn start_headless(initial_eq: EqConfig) -> Self {
        let (cmd_tx, cmd_rx) = mpsc::channel();
        let telemetry = Arc::new(AudioTelemetry::default());
        telemetry.output_rate.store(48_000, Ordering::Relaxed);
        let thread_telemetry = Arc::clone(&telemetry);
        let (producer, _consumer) = rtrb::RingBuffer::<(u32, [f32; 2])>::new(4096);
        let handle = thread::Builder::new()
            .name("ferric-audio-headless".to_string())
            .spawn(move || {
                decode_loop(cmd_rx, producer, 48_000, initial_eq, thread_telemetry, true);
            })
            .ok();
        Self {
            cmd_tx,
            telemetry,
            output_slot: Arc::new(Mutex::new(OutputSlotState {
                stream: None,
                preferred_device: None,
                active_device_name: "Headless (No Audio Device)".to_string(),
                stream_paused: true,
                last_recovery_attempt: None,
                switch_epoch: 0,
            })),
            decode_handle: handle,
            supervisor_stop: Arc::new(AtomicBool::new(true)),
            supervisor_handle: None,
            headless: true,
            preferred_device: None,
            active_device_name: "Headless (No Audio Device)".to_string(),
        }
    }

    /// Currently active host audio output device name.
    #[must_use]
    pub fn active_device_name(&self) -> &str {
        &self.active_device_name
    }

    /// Configured preferred device (`None` means System Default).
    #[must_use]
    pub fn preferred_device(&self) -> Option<&str> {
        self.preferred_device.as_deref()
    }

    /// Hot-switch the live output stream to a specific device name (`None` = System Default)
    /// without restarting the application or losing playback position.
    pub fn switch_output_device(
        &mut self,
        preferred_device: Option<String>,
    ) -> AudioResult<String> {
        let cleaned_pref = preferred_device
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(ToOwned::to_owned);
        self.preferred_device = cleaned_pref.clone();
        if self.headless {
            return Ok(self.active_device_name.clone());
        }
        let want_play = self.telemetry.is_playing.load(Ordering::Acquire)
            || self.telemetry.resume_on_recovery.load(Ordering::Acquire);
        let (old_stream, expected_epoch) = {
            let mut slot = self
                .output_slot
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            slot.preferred_device = cleaned_pref.clone();
            slot.switch_epoch = slot.switch_epoch.wrapping_add(1);
            // Drop old stream outside the mutex so exclusive/shared audio sessions release cleanly.
            (slot.stream.take(), slot.switch_epoch)
        };
        drop(old_stream);
        let lost_seq_before = self.telemetry.device_lost_seq.load(Ordering::Acquire);
        match build_output_stream_and_producer(&self.telemetry, cleaned_pref.as_deref(), want_play)
        {
            Ok((mut new_stream, new_producer, new_rate, active_name)) => {
                let mut slot = self
                    .output_slot
                    .lock()
                    .unwrap_or_else(|poisoned| poisoned.into_inner());
                if slot.switch_epoch != expected_epoch {
                    let cur_name = slot.active_device_name.clone();
                    drop(slot);
                    drop(new_stream);
                    self.active_device_name = cur_name.clone();
                    return Ok(cur_name);
                }
                let pause_before = self.telemetry.pause_intent_seq.load(Ordering::Acquire);
                let should_play = self.telemetry.is_playing.load(Ordering::Acquire)
                    || self
                        .telemetry
                        .resume_on_recovery
                        .swap(false, Ordering::AcqRel);
                let mut final_play = false;
                if should_play {
                    let no_newer_pause_before =
                        self.telemetry.pause_intent_seq.load(Ordering::Acquire) == pause_before;
                    if !no_newer_pause_before {
                        let _ = new_stream.pause();
                    } else if !want_play && new_stream.play().is_err() {
                        slot.stream_paused = true;
                        drop(slot);
                        drop(new_stream);
                        if self.telemetry.pause_intent_seq.load(Ordering::Acquire) == pause_before {
                            self.telemetry
                                .resume_on_recovery
                                .store(true, Ordering::Release);
                        }
                        self.telemetry.mark_device_lost();
                        return Err(AudioError::Device(
                            "Failed to start switched audio output stream".to_string(),
                        ));
                    } else if self.telemetry.pause_intent_seq.load(Ordering::Acquire)
                        != pause_before
                    {
                        let _ = new_stream.pause();
                    } else {
                        self.telemetry.is_playing.store(true, Ordering::Release);
                        self.telemetry.idle_silent.store(false, Ordering::Release);
                        final_play = true;
                    }
                } else if want_play {
                    let _ = new_stream.pause();
                }
                slot.stream = Some(new_stream);
                slot.stream_paused = !final_play;
                if self.telemetry.device_lost_seq.load(Ordering::Acquire) == lost_seq_before {
                    self.telemetry.device_lost.store(false, Ordering::Release);
                } else {
                    self.telemetry.wake_supervisor();
                }
                slot.active_device_name = active_name.clone();
                self.active_device_name = active_name.clone();
                let _ = self.cmd_tx.send(EngineCommand::ReplaceOutputRing {
                    producer: new_producer,
                    out_rate: new_rate,
                });
                Ok(active_name)
            }
            Err(err) => {
                self.telemetry.mark_device_lost();
                let mut slot = self
                    .output_slot
                    .lock()
                    .unwrap_or_else(|poisoned| poisoned.into_inner());
                if slot.switch_epoch == expected_epoch {
                    slot.stream_paused = true;
                }
                drop(slot);
                self.wake_supervisor();
                Err(err)
            }
        }
    }

    /// Detect audio device disconnects/stalls (e.g., USB DAC or Bluetooth headset unplugged)
    /// and rebuild the output stream on the preferred or default device without wedging decode.
    /// Also suspends the host output stream once paused/stopped audio finishes draining so idle
    /// CPU drops to 0 Hz.
    pub fn poll_device_recovery(&mut self) -> bool {
        if self.headless {
            return false;
        }
        let recovered = poll_recovery_inner(&self.output_slot, &self.telemetry, &self.cmd_tx);
        if recovered {
            let slot = self
                .output_slot
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            self.active_device_name = slot.active_device_name.clone();
        }
        recovered
    }

    fn wake_supervisor(&self) {
        self.telemetry.wake_supervisor();
    }

    pub fn send(&self, mut cmd: EngineCommand) {
        if matches!(cmd, EngineCommand::TogglePlayPause)
            && self.telemetry.device_lost.load(Ordering::Acquire)
            && self.telemetry.resume_on_recovery.load(Ordering::Acquire)
        {
            // Cancelling a pending auto-resume while disconnected must pause immediately rather
            // than entering `needs_audio_wake` and forcing `TogglePlayPause -> Play`.
            cmd = EngineCommand::Pause;
        }
        if matches!(
            cmd,
            EngineCommand::Pause | EngineCommand::Stop | EngineCommand::LoadPausedTrack { .. }
        ) {
            // Immediately cancel any pending disconnect-recovery auto-resume (e.g. Android
            // ACTION_AUDIO_BECOMING_NOISY arriving during the route-change grace window).
            self.telemetry
                .pause_intent_seq
                .fetch_add(1, Ordering::AcqRel);
            self.telemetry
                .resume_on_recovery
                .store(false, Ordering::Release);
        }
        let has_deck = self.telemetry.has_deck.load(Ordering::Acquire);
        let explicit_play_start = matches!(
            cmd,
            EngineCommand::LoadAndPlay(_)
                | EngineCommand::LoadAndPlayTrack { .. }
                | EngineCommand::CrossfadeToTrack { .. }
                | EngineCommand::Play
        );
        let needs_audio_wake = explicit_play_start
            || (matches!(cmd, EngineCommand::TogglePlayPause)
                && has_deck
                && !self.telemetry.is_playing.load(Ordering::Acquire));
        if needs_audio_wake && !self.headless {
            self.telemetry.wake_seq.fetch_add(1, Ordering::AcqRel);
            self.telemetry.idle_silent.store(false, Ordering::Release);
            let mut wake_failed = false;
            {
                let mut slot = self
                    .output_slot
                    .lock()
                    .unwrap_or_else(|poisoned| poisoned.into_inner());
                if slot.stream_paused {
                    // If no active host stream exists (recovery pending/failed), stay paused
                    // and route through `wake_failed` so `TogglePlayPause` converts to `Play`.
                    let ok = match slot.stream.as_mut() {
                        Some(stream) => stream.play().is_ok(),
                        None => false,
                    };
                    slot.stream_paused = !ok;
                    wake_failed = !ok;
                }
            }
            if wake_failed {
                // Only occurs when `slot.stream_paused` was true (paused/drained). Convert
                // `TogglePlayPause` into explicit `Play` so `decode_loop` cannot flip intent to pause,
                // enqueue the command before waking the supervisor, and arm `resume_on_recovery`.
                if matches!(cmd, EngineCommand::TogglePlayPause) {
                    cmd = EngineCommand::Play;
                }
                let resume = explicit_play_start || matches!(cmd, EngineCommand::Play);
                if resume {
                    self.telemetry
                        .resume_on_recovery
                        .store(true, Ordering::Release);
                }
                let _ = self.cmd_tx.send(cmd);
                self.telemetry.mark_device_lost();
            } else {
                let _ = self.cmd_tx.send(cmd);
                self.wake_supervisor();
            }
        } else {
            if needs_audio_wake {
                self.telemetry.idle_silent.store(false, Ordering::Release);
            }
            let _ = self.cmd_tx.send(cmd);
        }
    }

    #[inline]
    pub fn telemetry(&self) -> TelemetrySnapshot {
        self.telemetry.snapshot()
    }

    #[inline]
    pub fn last_error(&self) -> Option<String> {
        self.telemetry.last_error()
    }

    #[inline]
    pub fn last_load_error(&self) -> Option<String> {
        self.telemetry.last_load_error()
    }

    #[inline]
    pub fn last_seek_error(&self) -> Option<String> {
        self.telemetry.last_seek_error()
    }

    #[inline]
    pub fn telemetry_arc(&self) -> &Arc<AudioTelemetry> {
        &self.telemetry
    }

    /// Enable or disable 8-band FFT/Goertzel spectrum calculation on the decode/DSP thread.
    #[inline]
    pub fn set_spectrum_enabled(&self, enabled: bool) {
        self.telemetry
            .spectrum_disabled
            .store(!enabled, Ordering::Relaxed);
    }
}

impl Drop for AudioEngine {
    fn drop(&mut self) {
        self.supervisor_stop.store(true, Ordering::Release);
        self.wake_supervisor();
        let _ = self.cmd_tx.send(EngineCommand::Shutdown);
        if let Some(sup) = self.supervisor_handle.take() {
            let _ = sup.join();
        }
        {
            let mut slot = self
                .output_slot
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            slot.stream = None;
        }
        if let Some(handle) = self.decode_handle.take() {
            let _ = handle.join();
        }
    }
}

#[derive(Debug, Clone)]
struct QueuedTrackSpec {
    path: PathBuf,
    same_album_consecutive: bool,
    replay_gain_db: i32,
    fallback_duration_ms: u64,
}

#[derive(Debug, Clone, Copy)]
struct ActiveCrossfade {
    elapsed_frames: u64,
    total_frames: u64,
    curve: FadeCurve,
    is_manual_switch: bool,
    ui_handed_off: bool,
}

#[derive(Debug, Clone, Copy)]
enum MicroFade {
    Steady(f32),
    FadingIn {
        start_gain: f32,
        elapsed_frames: u64,
        total_frames: u64,
    },
    Pausing {
        start_gain: f32,
        elapsed_frames: u64,
        total_frames: u64,
    },
}

impl MicroFade {
    #[inline]
    fn current_gain(self) -> f32 {
        match self {
            Self::Steady(g) => g,
            Self::FadingIn {
                start_gain,
                elapsed_frames,
                total_frames,
            } => {
                let t = (elapsed_frames as f32 / total_frames.max(1) as f32).clamp(0.0, 1.0);
                start_gain + (1.0 - start_gain) * smooth_fade_envelope(t)
            }
            Self::Pausing {
                start_gain,
                elapsed_frames,
                total_frames,
            } => {
                let t = (elapsed_frames as f32 / total_frames.max(1) as f32).clamp(0.0, 1.0);
                start_gain * (1.0 - smooth_fade_envelope(t))
            }
        }
    }

    #[inline]
    fn step_frame(&mut self) -> (f32, bool) {
        match self {
            Self::Steady(g) => (*g, false),
            Self::FadingIn {
                start_gain,
                elapsed_frames,
                total_frames,
            } => {
                let total = (*total_frames).max(1);
                let t = (*elapsed_frames as f32 / total as f32).clamp(0.0, 1.0);
                let g = *start_gain + (1.0 - *start_gain) * smooth_fade_envelope(t);
                *elapsed_frames += 1;
                if *elapsed_frames >= total {
                    *self = Self::Steady(1.0);
                }
                (g, false)
            }
            Self::Pausing {
                start_gain,
                elapsed_frames,
                total_frames,
            } => {
                let total = (*total_frames).max(1);
                let t = (*elapsed_frames as f32 / total as f32).clamp(0.0, 1.0);
                let g = *start_gain * (1.0 - smooth_fade_envelope(t));
                *elapsed_frames += 1;
                if *elapsed_frames >= total {
                    *self = Self::Steady(0.0);
                    return (0.0, true);
                }
                (g, false)
            }
        }
    }
}

struct ActiveDeck {
    path: PathBuf,
    format: Box<dyn FormatReader>,
    decoder: Box<dyn AudioDecoder>,
    track_id: u32,
    sample_rate: u32,
    channels: usize,
    duration_ms: u64,
    time_base: Option<symphonia::core::units::TimeBase>,
    resampler: Option<StereoResampler>,
    pending_stereo: Vec<f32>,
    stereo_scratch: Vec<f32>,
    splice_tail: Vec<f32>,
    pending_offset: usize,
    pos_ms_f64: f64,
    replay_gain_db: i32,
    replay_gain_linear: f32,
    has_explicit_rg: bool,
    integrated_rms: f32,
    auto_rg_linear: f32,
    rg_current_linear: f32,
    last_chunk_rms: f32,
    quiet_outro_frames: usize,
    eof: bool,
    tail_flushed: bool,
}

#[inline]
fn safe_speed(speed: f32) -> f32 {
    if speed.is_finite() {
        speed.clamp(0.5, 2.0)
    } else {
        1.0
    }
}

fn read_ebml_vint(buf: &[u8], pos: usize, keep_marker: bool) -> Option<(u64, usize)> {
    let first = *buf.get(pos)?;
    if first == 0 {
        return None;
    }
    let lz = first.leading_zeros() as usize;
    let len = lz + 1;
    if len > 8 || pos + len > buf.len() {
        return None;
    }
    let mut val = if keep_marker {
        u64::from(first)
    } else {
        u64::from(first & (0x7f_u8 >> lz))
    };
    for &b in &buf[pos + 1..pos + len] {
        val = (val << 8) | u64::from(b);
    }
    Some((val, len))
}

fn parse_ebml_info_duration_ms(buf: &[u8]) -> Option<u64> {
    // Locate Matroska Segment/Info element (ID 0x1549A966) and read TimecodeScale + Duration.
    const INFO_ID: [u8; 4] = [0x15, 0x49, 0xA9, 0x66];
    let mut offset = 0usize;
    while let Some(rel) = buf[offset..].windows(4).position(|w| w == INFO_ID) {
        let start = offset + rel;
        if let Some((info_size, size_len)) = read_ebml_vint(buf, start + 4, false)
            && (4..=4096).contains(&info_size)
        {
            let body_start = start + 4 + size_len;
            let body_end = body_start.saturating_add(info_size as usize).min(buf.len());
            let mut cur = body_start;
            let mut timecode_scale_ns: u64 = 1_000_000;
            let mut duration_units: Option<f64> = None;

            while cur < body_end {
                let Some((id, id_len)) = read_ebml_vint(buf, cur, true) else {
                    break;
                };
                cur += id_len;
                let Some((sz, sz_len)) = read_ebml_vint(buf, cur, false) else {
                    break;
                };
                cur += sz_len;
                let Ok(sz_usize) = usize::try_from(sz) else {
                    break;
                };
                let end = cur.saturating_add(sz_usize);
                if end > body_end {
                    break;
                }
                let payload = &buf[cur..end];
                match id {
                    0x2AD7B1 if !payload.is_empty() && payload.len() <= 8 => {
                        let mut v = 0u64;
                        for &b in payload {
                            v = (v << 8) | u64::from(b);
                        }
                        if v > 0 {
                            timecode_scale_ns = v;
                        }
                    }
                    0x4489 if payload.len() == 4 => {
                        let d = f64::from(f32::from_be_bytes([
                            payload[0], payload[1], payload[2], payload[3],
                        ]));
                        if d.is_finite() && d > 0.0 {
                            duration_units = Some(d);
                        }
                    }
                    0x4489 if payload.len() == 8 => {
                        let d = f64::from_be_bytes([
                            payload[0], payload[1], payload[2], payload[3], payload[4], payload[5],
                            payload[6], payload[7],
                        ]);
                        if d.is_finite() && d > 0.0 {
                            duration_units = Some(d);
                        }
                    }
                    _ => {}
                }
                cur = end;
            }
            if let Some(d) = duration_units {
                let ms = (d * (timecode_scale_ns as f64) / 1_000_000.0).round();
                if ms.is_finite() && ms > 0.0 {
                    return Some(ms as u64);
                }
            }
        }
        offset = start + 1;
    }
    None
}

fn probe_webm_duration_ms(path: &Path) -> Option<u64> {
    let ext = path
        .extension()
        .and_then(|s| s.to_str())
        .map(str::to_ascii_lowercase)
        .unwrap_or_default();
    if ext != "webm" && ext != "mkv" {
        return None;
    }
    use std::io::Read;
    let mut f = crate::content::open_audio_file(path).ok()?;
    let mut buf = [0u8; 8192];
    let n = f.read(&mut buf).ok()?;
    parse_ebml_info_duration_ms(&buf[..n])
}

impl ActiveDeck {
    fn open(
        path: &Path,
        out_rate: u32,
        playback_speed: f32,
        replay_gain_db: i32,
        fallback_duration_ms: u64,
        codecs: &CodecRegistry,
    ) -> AudioResult<Self> {
        let file = crate::content::open_audio_file(path)?;
        let mss = MediaSourceStream::new(Box::new(file), Default::default());
        let mut hint = Hint::new();
        if let Some(ext) = path.extension().and_then(|e| e.to_str()) {
            hint.with_extension(ext);
        }
        let meta_opts = MetadataOptions::default()
            .limit_tag_bytes(Limit::Maximum(0))
            .limit_visual_bytes(Limit::Maximum(0));
        let format = symphonia::default::get_probe()
            .probe(&hint, mss, FormatOptions::default(), meta_opts)
            .map_err(|e| AudioError::Decode(e.to_string()))?;

        let track = format
            .default_track(TrackType::Audio)
            .ok_or_else(|| AudioError::Decode("no audio track found".to_string()))?;
        let track_id = track.id;
        let time_base = track.time_base;
        let num_frames = track.num_frames;
        let codec_params = track
            .codec_params
            .as_ref()
            .and_then(|p| p.audio())
            .ok_or_else(|| AudioError::Decode("missing audio codec parameters".to_string()))?
            .clone();

        let sample_rate = codec_params.sample_rate.unwrap_or(44_100);
        if sample_rate == 0 {
            return Err(AudioError::Decode(
                "invalid audio sample rate (0 Hz)".to_string(),
            ));
        }
        let channels = codec_params
            .channels
            .as_ref()
            .map(|c| c.count())
            .unwrap_or(2)
            .max(1);
        let probed_duration_ms = match (time_base, num_frames) {
            (Some(tb), Some(frames)) => tb
                .calc_duration(SymDuration::from(frames))
                .map(|t| t.as_millis().max(0) as u64)
                .unwrap_or(0),
            (_, Some(frames)) if sample_rate > 0 => {
                frames.saturating_mul(1_000) / u64::from(sample_rate)
            }
            _ => 0,
        };
        let duration_ms = if probed_duration_ms > 0 {
            probed_duration_ms
        } else if let Some(wd) = probe_webm_duration_ms(path).filter(|&d| d > 0) {
            wd
        } else {
            fallback_duration_ms
        };

        let decoder = codecs
            .make_audio_decoder(&codec_params, &AudioDecoderOptions::default())
            .map_err(|e| AudioError::Decode(e.to_string()))?;

        let clamped_speed = safe_speed(playback_speed);
        let needs_resampler = sample_rate != out_rate || (clamped_speed - 1.0).abs() > 1e-4;
        let resampler = if needs_resampler {
            Some(StereoResampler::new(sample_rate, out_rate, clamped_speed)?)
        } else {
            None
        };

        let rg_clamped = replay_gain_db.clamp(-12, 0);
        let has_explicit_rg = rg_clamped < 0;
        let replay_gain_linear = if has_explicit_rg {
            db_to_linear(rg_clamped as f32)
        } else {
            1.0
        };

        Ok(Self {
            path: path.to_path_buf(),
            format,
            decoder,
            track_id,
            sample_rate,
            channels,
            duration_ms,
            time_base,
            resampler,
            pending_stereo: Vec::with_capacity(8192),
            stereo_scratch: Vec::new(),
            splice_tail: Vec::new(),
            pending_offset: 0,
            pos_ms_f64: 0.0,
            replay_gain_db: rg_clamped,
            replay_gain_linear,
            has_explicit_rg,
            integrated_rms: 0.0,
            auto_rg_linear: 1.0,
            rg_current_linear: 1.0,
            last_chunk_rms: 1.0,
            quiet_outro_frames: 0,
            eof: false,
            tail_flushed: false,
        })
    }

    fn apply_pending_splice(&mut self) {
        if self.splice_tail.len() < 2 || self.pending_stereo.len() < 2 {
            return;
        }
        let frames = (self.splice_tail.len() / 2).min(self.pending_stereo.len() / 2);
        if frames > 0 {
            let denom = frames as f32;
            for f in 0..frames {
                let t = (f as f32 + 0.5) / denom;
                let a = 1.0 - t;
                let idx = f * 2;
                self.pending_stereo[idx] = self.splice_tail[idx] * a + self.pending_stereo[idx] * t;
                self.pending_stereo[idx + 1] =
                    self.splice_tail[idx + 1] * a + self.pending_stereo[idx + 1] * t;
            }
        }
        self.splice_tail.clear();
    }

    fn set_playback_speed(&mut self, out_rate: u32, speed: f32) {
        let clamped = safe_speed(speed);
        let needs_resampler = self.sample_rate != out_rate || (clamped - 1.0).abs() > 1e-4;
        match (&mut self.resampler, needs_resampler) {
            (Some(res), true) => {
                res.set_speed(clamped);
            }
            (Some(_), false) => {
                // Returning to 1.0x when native sample rate matches output rate:
                // flush buffered resampler samples smoothly and release the resampler so 1.0x
                // runs with 0% resampling CPU overhead.
                if let Some(mut old_res) = self.resampler.take() {
                    old_res.set_speed(1.0);
                    let mut combined = Vec::new();
                    if self.pending_offset < self.pending_stereo.len() {
                        combined.extend_from_slice(&self.pending_stereo[self.pending_offset..]);
                    }
                    old_res.flush_tail(&mut combined);
                    self.pending_stereo.clear();
                    self.pending_offset = 0;
                    self.splice_tail.clear();
                    let splice_samples = (combined.len() & !1).min(128);
                    if splice_samples >= 2 {
                        let split = combined.len() - splice_samples;
                        self.splice_tail.extend_from_slice(&combined[split..]);
                        self.pending_stereo.extend_from_slice(&combined[..split]);
                    }
                }
            }
            (None, true) => {
                if let Ok(mut res) = StereoResampler::new(self.sample_rate, out_rate, clamped) {
                    let unread_len = self
                        .pending_stereo
                        .len()
                        .saturating_sub(self.pending_offset);
                    if unread_len >= 2 {
                        let unread: Vec<f32> = self.pending_stereo[self.pending_offset..].to_vec();
                        let splice_samples = (unread.len() & !1).min(128);
                        self.splice_tail.clear();
                        self.splice_tail
                            .extend_from_slice(&unread[..splice_samples]);
                        self.pending_stereo.clear();
                        self.pending_offset = 0;
                        res.process_stereo(&unread, &mut self.pending_stereo);
                        if self.pending_stereo.len() >= 2 {
                            self.apply_pending_splice();
                        }
                    }
                    self.resampler = Some(res);
                }
            }
            (None, false) => {}
        }
    }

    fn update_output_rate(&mut self, out_rate: u32, speed: f32) {
        let clamped = safe_speed(speed);
        self.pending_stereo.clear();
        self.splice_tail.clear();
        self.pending_offset = 0;
        let needs_resampler = self.sample_rate != out_rate || (clamped - 1.0).abs() > 1e-4;
        self.resampler = if needs_resampler {
            StereoResampler::new(self.sample_rate, out_rate, clamped).ok()
        } else {
            None
        };
    }

    fn seek_ms(&mut self, target_ms: u64, playback_speed: f32) -> AudioResult<u64> {
        let clamped_ms = if self.duration_ms > 50 {
            target_ms.min(self.duration_ms.saturating_sub(50))
        } else {
            target_ms
        };
        let seeked = self
            .format
            .seek(
                SeekMode::Accurate,
                SeekTo::Time {
                    time: Time::from_millis_u64(clamped_ms),
                    track_id: Some(self.track_id),
                },
            )
            .map_err(|e| AudioError::Decode(e.to_string()))?;
        self.decoder.reset();
        self.pending_stereo.clear();
        self.splice_tail.clear();
        self.pending_offset = 0;
        self.eof = false;
        self.tail_flushed = false;
        self.last_chunk_rms = 1.0;
        self.quiet_outro_frames = 0;
        if let Some(res) = &mut self.resampler {
            res.reset(playback_speed);
        }
        // Symphonia demuxers land on the preceding keyframe/Cue/Ogg page (`actual_ts <= required_ts`).
        // Fast-forward decode and discard intermediate packets so WebM/Opus/Ogg/MP3 seeks land
        // accurately instead of snapping backward by 2-8 seconds.
        let mut landed_ts = seeked.actual_ts;
        if seeked.actual_ts < seeked.required_ts {
            for _ in 0..256 {
                match self.format.next_packet() {
                    Ok(Some(packet)) => {
                        if packet.track_id != self.track_id {
                            continue;
                        }
                        let pkt_end = packet.pts.saturating_add(packet.dur);
                        let _ = self.decoder.decode(&packet);
                        landed_ts = pkt_end;
                        if pkt_end >= seeked.required_ts {
                            break;
                        }
                    }
                    Ok(None) | Err(_) => break,
                }
            }
        }
        let actual_ms = self
            .time_base
            .and_then(|tb| tb.calc_time(landed_ts))
            .map(|t| t.as_millis().max(0) as u64)
            .unwrap_or(clamped_ms);
        self.pos_ms_f64 = actual_ms as f64;
        Ok(actual_ms)
    }

    #[inline]
    fn current_pos_ms(&self) -> u64 {
        let raw = if self.pos_ms_f64.is_finite() {
            self.pos_ms_f64.max(0.0).round() as u64
        } else {
            0
        };
        if self.duration_ms > 0 {
            raw.min(self.duration_ms)
        } else {
            raw
        }
    }

    #[inline]
    fn remaining_ms(&self) -> u64 {
        self.duration_ms.saturating_sub(self.current_pos_ms())
    }

    /// Pre-decode the initial chunk and optionally skip leading digital silence (`|sample| < 0.0025`,
    /// up to `max_trim_secs` seconds) so `Deck B` enters with zero dead gap.
    fn prime_first_chunk(
        &mut self,
        raw_buf: &mut Vec<f32>,
        trim_leading_silence: bool,
        max_trim_secs: f32,
        out_rate: u32,
        playback_speed: f32,
    ) {
        if !trim_leading_silence {
            if self.pending_offset >= self.pending_stereo.len() {
                self.decode_next_chunk(raw_buf);
            }
            return;
        }

        let max_trim_frames = ((out_rate.max(8_000) as f32) * max_trim_secs).round() as usize;
        let step_ms =
            (1_000.0 * f64::from(safe_speed(playback_speed))) / f64::from(out_rate.max(8_000));
        let mut trimmed = 0usize;

        while trimmed < max_trim_frames {
            if self.pending_offset + 1 >= self.pending_stereo.len()
                && !self.decode_next_chunk(raw_buf)
            {
                break;
            }
            while self.pending_offset + 1 < self.pending_stereo.len() && trimmed < max_trim_frames {
                let l = self.pending_stereo[self.pending_offset];
                let r = self.pending_stereo[self.pending_offset + 1];
                if l.abs() < 0.0025 && r.abs() < 0.0025 {
                    self.pending_offset += 2;
                    self.pos_ms_f64 += step_ms;
                    trimmed += 1;
                } else {
                    // Reset quiet-outro counter after priming so intro level starts clean.
                    self.quiet_outro_frames = 0;
                    return;
                }
            }
        }
        self.quiet_outro_frames = 0;
    }

    #[inline]
    fn next_stereo_frame(
        &mut self,
        raw_buf: &mut Vec<f32>,
        out_rate: u32,
        playback_speed: f32,
        apply_replay_gain: bool,
    ) -> Option<(f32, f32)> {
        if self.pending_offset + 1 >= self.pending_stereo.len() && !self.decode_next_chunk(raw_buf)
        {
            return None;
        }
        if self.pending_offset + 1 >= self.pending_stereo.len() {
            return None;
        }
        let mut l = self.pending_stereo[self.pending_offset];
        let mut r = self.pending_stereo[self.pending_offset + 1];
        self.pending_offset += 2;

        let step_ms =
            (1_000.0 * f64::from(safe_speed(playback_speed))) / f64::from(out_rate.max(8_000));
        self.pos_ms_f64 += step_ms;

        if self.last_chunk_rms < 0.003 && l.abs() < 0.004 && r.abs() < 0.004 {
            self.quiet_outro_frames = self.quiet_outro_frames.saturating_add(1);
        } else {
            self.quiet_outro_frames = 0;
        }

        let target_rg = if apply_replay_gain {
            if self.has_explicit_rg {
                self.replay_gain_linear
            } else {
                self.auto_rg_linear
            }
        } else {
            1.0
        };
        if (target_rg - self.rg_current_linear).abs() > 1e-4 {
            self.rg_current_linear += (target_rg - self.rg_current_linear) * 0.0025;
        } else {
            self.rg_current_linear = target_rg;
        }
        if (self.rg_current_linear - 1.0).abs() > 1e-4 {
            l *= self.rg_current_linear;
            r *= self.rg_current_linear;
        }
        Some((l, r))
    }

    /// Decode next chunk into stereo `f32` samples at hardware `out_rate`.
    /// Returns `true` if `pending_stereo` now contains unread frames.
    fn decode_next_chunk(&mut self, raw_buf: &mut Vec<f32>) -> bool {
        if self.eof {
            if !self.tail_flushed {
                self.tail_flushed = true;
                if let Some(res) = &mut self.resampler {
                    self.pending_stereo.clear();
                    self.pending_offset = 0;
                    res.flush_tail(&mut self.pending_stereo);
                    if self.pending_stereo.len() >= 2 {
                        self.last_chunk_rms = compute_rms(&self.pending_stereo);
                        return true;
                    }
                }
            }
            return false;
        }

        const MAX_CONSECUTIVE_DECODE_ERRORS: usize = 64;
        const MAX_CONSECUTIVE_RESETS: usize = 8;
        let mut consecutive_decode_errors = 0usize;
        let mut consecutive_resets = 0usize;

        loop {
            let packet = match self.format.next_packet() {
                Ok(Some(pkt)) => pkt,
                Ok(None) => {
                    self.eof = true;
                    return self.decode_next_chunk(raw_buf);
                }
                Err(SymphoniaError::IoError(err))
                    if err.kind() == std::io::ErrorKind::UnexpectedEof =>
                {
                    self.eof = true;
                    return self.decode_next_chunk(raw_buf);
                }
                Err(SymphoniaError::ResetRequired) => {
                    consecutive_resets += 1;
                    if consecutive_resets > MAX_CONSECUTIVE_RESETS {
                        self.eof = true;
                        return false;
                    }
                    self.decoder.reset();
                    continue;
                }
                Err(_) => {
                    self.eof = true;
                    return false;
                }
            };

            if packet.track_id != self.track_id {
                continue;
            }

            match self.decoder.decode(&packet) {
                Ok(audio_slice) => {
                    consecutive_decode_errors = 0;
                    consecutive_resets = 0;
                    if audio_slice.frames() == 0 {
                        continue;
                    }
                    let ch = audio_slice.num_planes().max(1);
                    self.channels = ch;
                    raw_buf.clear();
                    audio_slice.copy_to_vec_interleaved::<f32>(raw_buf);

                    self.pending_stereo.clear();
                    self.pending_offset = 0;
                    if ch == 2 {
                        if let Some(res) = &mut self.resampler {
                            res.process_stereo(raw_buf, &mut self.pending_stereo);
                        } else {
                            self.pending_stereo.extend_from_slice(raw_buf);
                        }
                    } else if ch == 1 {
                        if let Some(res) = &mut self.resampler {
                            self.stereo_scratch.clear();
                            self.stereo_scratch.reserve(raw_buf.len() * 2);
                            for &s in raw_buf.iter() {
                                self.stereo_scratch.push(s);
                                self.stereo_scratch.push(s);
                            }
                            res.process_stereo(&self.stereo_scratch, &mut self.pending_stereo);
                        } else {
                            self.pending_stereo.reserve(raw_buf.len() * 2);
                            for &s in raw_buf.iter() {
                                self.pending_stereo.push(s);
                                self.pending_stereo.push(s);
                            }
                        }
                    } else if let Some(res) = &mut self.resampler {
                        self.stereo_scratch.clear();
                        self.stereo_scratch.reserve((raw_buf.len() / ch) * 2);
                        for frame in raw_buf.chunks_exact(ch) {
                            let (dl, dr) = downmix_multichannel_frame(frame);
                            self.stereo_scratch.push(dl);
                            self.stereo_scratch.push(dr);
                        }
                        res.process_stereo(&self.stereo_scratch, &mut self.pending_stereo);
                    } else {
                        self.pending_stereo.reserve((raw_buf.len() / ch) * 2);
                        for frame in raw_buf.chunks_exact(ch) {
                            let (dl, dr) = downmix_multichannel_frame(frame);
                            self.pending_stereo.push(dl);
                            self.pending_stereo.push(dr);
                        }
                    }
                    if self.pending_stereo.len() >= 2 {
                        self.apply_pending_splice();
                        let (chunk_rms, chunk_peak) = compute_rms_and_peak(&self.pending_stereo);
                        self.last_chunk_rms = chunk_rms;
                        if !self.has_explicit_rg
                            && chunk_rms.is_finite()
                            && chunk_peak.is_finite()
                            && chunk_rms >= 0.015
                        {
                            self.integrated_rms = if self.integrated_rms <= 0.0 {
                                chunk_rms
                            } else {
                                self.integrated_rms * 0.85 + chunk_rms * 0.15
                            };
                            let target = (0.20 / self.integrated_rms.max(0.01)).clamp(0.28, 2.0);
                            let safe_headroom = 0.96 / chunk_peak.max(0.01);
                            self.auto_rg_linear = target.min(safe_headroom).clamp(0.25, 2.0);
                        }
                        return true;
                    }
                }
                Err(SymphoniaError::DecodeError(_)) => {
                    consecutive_decode_errors += 1;
                    if consecutive_decode_errors > MAX_CONSECUTIVE_DECODE_ERRORS {
                        self.eof = true;
                        return false;
                    }
                    continue;
                }
                Err(_) => {
                    self.eof = true;
                    return false;
                }
            }
        }
    }
}

/// ITU-R BS.775 stereo downmix handling 3.0, 4.0, 5.1, and 7.1 surround channel layouts while
/// skipping the LFE channel (`frame[3]`) on >=5ch streams and attenuating cleanly before limiting.
#[inline]
fn downmix_multichannel_frame(frame: &[f32]) -> (f32, f32) {
    const CENTER_ATTEN: f32 = std::f32::consts::FRAC_1_SQRT_2;
    let ch = frame.len();
    if ch < 2 {
        let m = frame.first().copied().unwrap_or(0.0);
        return (m, m);
    }
    let fl = frame[0];
    let fr = frame[1];
    let (l, r, norm) = match ch {
        3 => {
            let fc = frame[2] * CENTER_ATTEN;
            (fl + fc, fr + fc, 0.72_f32)
        }
        4 => {
            // 4.0 quad: FL, FR, RL, RR
            (
                fl + frame[2] * CENTER_ATTEN,
                fr + frame[3] * CENTER_ATTEN,
                0.70_f32,
            )
        }
        5 | 6 => {
            // 5.0 / 5.1: FL, FR, FC, (LFE skipped), BL/SL, BR/SR
            let fc = frame[2] * CENTER_ATTEN;
            let (ls, rs) = if ch == 6 {
                (frame[4] * CENTER_ATTEN, frame[5] * CENTER_ATTEN)
            } else {
                (frame[3] * CENTER_ATTEN, frame[4] * CENTER_ATTEN)
            };
            (fl + fc + ls, fr + fc + rs, 0.54_f32)
        }
        _ => {
            // 7.1 (8ch+): FL, FR, FC, LFE(3 skipped), BL, BR, SL, SR
            let fc = frame[2] * CENTER_ATTEN;
            let back_l = frame[4] * CENTER_ATTEN;
            let back_r = frame[5] * CENTER_ATTEN;
            let side_l = frame.get(6).copied().unwrap_or(0.0) * CENTER_ATTEN;
            let side_r = frame.get(7).copied().unwrap_or(0.0) * CENTER_ATTEN;
            (
                fl + fc + back_l + side_l,
                fr + fc + back_r + side_r,
                0.45_f32,
            )
        }
    };
    ((l * norm).clamp(-1.0, 1.0), (r * norm).clamp(-1.0, 1.0))
}

#[inline]
fn compute_rms(samples: &[f32]) -> f32 {
    compute_rms_and_peak(samples).0
}

#[inline]
fn compute_rms_and_peak(samples: &[f32]) -> (f32, f32) {
    if samples.is_empty() {
        return (0.0, 0.0);
    }
    let mut sum = 0.0_f64;
    let mut peak = 0.0_f32;
    let mut valid_count = 0usize;
    for &s in samples {
        if !s.is_finite() {
            continue;
        }
        let a = s.abs();
        if a > peak {
            peak = a;
        }
        let sd = f64::from(s);
        sum += sd * sd;
        valid_count += 1;
    }
    if valid_count == 0 {
        return (0.0, 0.0);
    }
    let rms = (sum / (valid_count as f64)).sqrt();
    (if rms.is_finite() { rms as f32 } else { 0.0 }, peak)
}

struct StereoResampler {
    inner: Async<f32>,
    in_fifo: Vec<f32>,
    out_scratch: Vec<f32>,
    output_delay_remaining: usize,
}

impl StereoResampler {
    fn new(in_rate: u32, out_rate: u32, playback_speed: f32) -> AudioResult<Self> {
        let base_ratio = f64::from(out_rate.max(8_000)) / f64::from(in_rate.max(8_000));
        // 64-tap BlackmanHarris2 Linear Sinc fits inside L1d cache (~16 KB), initializes in
        // <0.2 ms, keeps stopband rejection >95 dB, and runs ~6x faster than 256-tap Cubic Sinc
        // on mobile ARM & Windows CPUs so speed changes (0.5x..2.0x) never starve the output ring.
        let chunk_frames = 256;
        let sinc_params = SincInterpolationParameters::new(64, WindowFunction::BlackmanHarris2)
            .oversampling_factor(64)
            .interpolation(SincInterpolationType::Linear);
        let mut inner = Async::<f32>::new_sinc(
            base_ratio,
            2.2,
            &sinc_params,
            chunk_frames,
            2,
            FixedAsync::Input,
        )
        .map_err(|e| AudioError::Decode(e.to_string()))?;
        let rel = 1.0 / f64::from(playback_speed.clamp(0.5, 2.0));
        inner
            .set_resample_ratio_relative(rel, false)
            .map_err(|e| AudioError::Decode(e.to_string()))?;
        let out_max = inner.output_frames_max().max(inner.output_frames_next()) * 2 + 64;
        let output_delay_remaining = inner.output_delay();
        Ok(Self {
            inner,
            in_fifo: Vec::with_capacity(chunk_frames * 4),
            out_scratch: vec![0.0; out_max],
            output_delay_remaining,
        })
    }

    fn set_speed(&mut self, playback_speed: f32) {
        let rel = 1.0 / f64::from(playback_speed.clamp(0.5, 2.0));
        let _ = self.inner.set_resample_ratio_relative(rel, true);
    }

    fn reset(&mut self, playback_speed: f32) {
        self.inner.reset();
        self.in_fifo.clear();
        let rel = 1.0 / f64::from(playback_speed.clamp(0.5, 2.0));
        let _ = self.inner.set_resample_ratio_relative(rel, false);
        self.output_delay_remaining = self.inner.output_delay();
    }

    fn process_stereo(&mut self, input: &[f32], output: &mut Vec<f32>) {
        self.in_fifo.extend_from_slice(input);
        loop {
            let needed_frames = self.inner.input_frames_next();
            let needed_samples = needed_frames * 2;
            if self.in_fifo.len() < needed_samples {
                break;
            }
            let out_needed_frames = self
                .inner
                .output_frames_next()
                .max(self.inner.output_frames_max());
            if self.out_scratch.len() < out_needed_frames * 2 {
                self.out_scratch.resize(out_needed_frames * 2, 0.0);
            }
            let in_adapter =
                InterleavedSlice::new(&self.in_fifo[..needed_samples], 2, needed_frames);
            let out_adapter = InterleavedSlice::new_mut(
                &mut self.out_scratch[..out_needed_frames * 2],
                2,
                out_needed_frames,
            );
            match (in_adapter, out_adapter) {
                (Ok(in_buf), Ok(mut out_buf)) => {
                    match self.inner.process_into_buffer(&in_buf, &mut out_buf, None) {
                        Ok((_, frames_out)) => {
                            let skip = self.output_delay_remaining.min(frames_out);
                            self.output_delay_remaining -= skip;
                            if frames_out > skip {
                                output
                                    .extend_from_slice(&self.out_scratch[skip * 2..frames_out * 2]);
                            }
                            self.in_fifo.drain(..needed_samples);
                        }
                        Err(_) => break,
                    }
                }
                _ => break,
            }
        }
    }

    /// Flush remaining `< chunk_frames` plus filter latency tail at EOF or speed-bypass so
    /// 0ms gapless album transitions and `1.0x` resampler release lose zero tail samples.
    fn flush_tail(&mut self, output: &mut Vec<f32>) {
        let rem_frames = self.in_fifo.len() / 2;
        let delay_frames = self.inner.output_delay();
        let target_out_frames =
            ((rem_frames as f64) * self.inner.resample_ratio()).round() as usize + delay_frames;
        if target_out_frames == 0 {
            self.in_fifo.clear();
            return;
        }
        let mut emitted = 0usize;
        let mut first_pass = true;
        while emitted < target_out_frames {
            let needed_frames = self.inner.input_frames_next();
            let needed_samples = needed_frames * 2;
            let partial = if first_pass {
                first_pass = false;
                rem_frames.min(needed_frames)
            } else {
                0
            };
            if self.in_fifo.len() < needed_samples {
                self.in_fifo.resize(needed_samples, 0.0);
            } else if partial == 0 {
                self.in_fifo[..needed_samples].fill(0.0);
            }
            let out_needed_frames = self
                .inner
                .output_frames_next()
                .max(self.inner.output_frames_max());
            if self.out_scratch.len() < out_needed_frames * 2 {
                self.out_scratch.resize(out_needed_frames * 2, 0.0);
            }
            let indexing = Indexing::new().partial_len(partial);
            let in_adapter =
                InterleavedSlice::new(&self.in_fifo[..needed_samples], 2, needed_frames);
            let out_adapter = InterleavedSlice::new_mut(
                &mut self.out_scratch[..out_needed_frames * 2],
                2,
                out_needed_frames,
            );
            let Ok(in_buf) = in_adapter else { break };
            let Ok(mut out_buf) = out_adapter else { break };
            let Ok((_, frames_out)) =
                self.inner
                    .process_into_buffer(&in_buf, &mut out_buf, Some(&indexing))
            else {
                break;
            };
            let skip = self.output_delay_remaining.min(frames_out);
            self.output_delay_remaining -= skip;
            let usable = frames_out.saturating_sub(skip);
            let take = usable.min(target_out_frames - emitted);
            if take > 0 {
                output.extend_from_slice(&self.out_scratch[skip * 2..(skip + take) * 2]);
                emitted += take;
            }
            if frames_out == 0 {
                break;
            }
        }
        self.in_fifo.clear();
    }
}

#[inline]
fn ms_to_frames(ms: u32, sample_rate: u32) -> u64 {
    (u64::from(ms) * u64::from(sample_rate.max(8_000))) / 1_000
}

fn build_codec_registry() -> CodecRegistry {
    let mut codecs = CodecRegistry::new();
    symphonia::default::register_enabled_codecs(&mut codecs);
    codecs.register_audio_decoder_at_tier::<OpusDecoder>(Tier::Fallback);
    codecs
}

/// Decode `[start_ms .. start_ms + duration_ms]` from any supported local/cached audio path into
/// a 16-bit stereo PCM WAV file at `target_rate` Hz with smooth fade-in and fade-out ramps.
#[allow(clippy::too_many_arguments)]
pub fn export_audio_clip_wav(
    path: &Path,
    start_ms: u64,
    duration_ms: u64,
    target_rate: u32,
    fallback_duration_ms: u64,
    replay_gain_db: i32,
    apply_replay_gain: bool,
    out_wav: &Path,
) -> AudioResult<u64> {
    use std::io::{BufWriter, Write};

    let out_rate = target_rate.clamp(16_000, 96_000);
    let clamped_dur_ms = duration_ms.clamp(5_000, 65_000);
    let codecs = build_codec_registry();
    let mut decoder = ActiveDeck::open(
        path,
        out_rate,
        1.0,
        replay_gain_db,
        fallback_duration_ms,
        &codecs,
    )?;

    let mut landed_ms = 0u64;
    if start_ms > 20 {
        landed_ms = match decoder.seek_ms(start_ms, 1.0) {
            Ok(ms) => ms,
            Err(err) if start_ms > 12_000 => {
                return Err(AudioError::Decode(format!(
                    "could not seek clip to {start_ms}ms: {err}"
                )));
            }
            Err(_) => 0,
        };
    }

    let mut raw_buf = Vec::with_capacity(4096);
    if start_ms > landed_ms {
        let gap_ms = start_ms - landed_ms;
        if gap_ms > 12_000 {
            return Err(AudioError::Decode(format!(
                "clip seek landed too far from target ({landed_ms}ms vs {start_ms}ms)"
            )));
        }
        let skip_frames = (gap_ms.saturating_mul(u64::from(out_rate))) / 1_000;
        let max_skip = (u64::from(out_rate)).saturating_mul(12);
        for _ in 0..skip_frames.min(max_skip) {
            if decoder
                .next_stereo_frame(&mut raw_buf, out_rate, 1.0, false)
                .is_none()
            {
                break;
            }
        }
    }

    if apply_replay_gain && decoder.has_explicit_rg {
        decoder.rg_current_linear = decoder.replay_gain_linear;
    }

    let target_frames = ((clamped_dur_ms.saturating_mul(u64::from(out_rate))) / 1_000) as usize;
    if target_frames == 0 {
        return Err(AudioError::Decode(
            "decoded clip produced zero audio frames".to_string(),
        ));
    }

    let max_fade_in = (out_rate as usize * 180) / 1_000;
    let max_fade_out = (out_rate as usize * 420) / 1_000;
    // Pre-buffer up to ~1.26 s (~484 KB @ 48 kHz) before creating `out_wav` so:
    // 1) zero-frame decode failures never leave behind a corrupt 44-byte WAV file, and
    // 2) short clips / early EOFs get exact non-overlapping fade-in (`<= total/4`) and
    //    fade-out (`<= total/3`) envelopes while long clips stream with bounded ~160 KB tail RAM.
    let prebuf_cap = (max_fade_out * 3)
        .max(max_fade_in * 4)
        .max(1)
        .min(target_frames);
    let mut prebuf: Vec<(f32, f32)> = Vec::with_capacity(prebuf_cap);
    for _ in 0..prebuf_cap {
        let Some((l, r)) =
            decoder.next_stereo_frame(&mut raw_buf, out_rate, 1.0, apply_replay_gain)
        else {
            break;
        };
        prebuf.push((crate::dsp::soft_limit(l), crate::dsp::soft_limit(r)));
    }
    if prebuf.is_empty() {
        return Err(AudioError::Decode(
            "decoded clip produced zero audio frames".to_string(),
        ));
    }

    struct RemoveOnDrop<'a> {
        path: &'a Path,
        active: bool,
    }
    impl Drop for RemoveOnDrop<'_> {
        fn drop(&mut self) {
            if self.active {
                let _ = std::fs::remove_file(self.path);
            }
        }
    }

    if let Some(parent) = out_wav.parent().filter(|p| !p.as_os_str().is_empty()) {
        std::fs::create_dir_all(parent)?;
    }
    // Declared BEFORE `writer` so on any write/seek error `writer` closes the Windows handle
    // first, allowing `RemoveOnDrop` to delete the incomplete output file cleanly.
    let mut file_guard = RemoveOnDrop {
        path: out_wav,
        active: true,
    };
    let byte_rate = out_rate.saturating_mul(4);
    let mut writer = BufWriter::new(std::fs::File::create(out_wav)?);

    let mut pcm_bytes = [0u8; 4096 * 4];
    let mut pcm_bytes_len = 0usize;
    let flush_bytes = |w: &mut BufWriter<std::fs::File>, buf: &mut [u8], len: &mut usize| {
        if *len > 0 {
            w.write_all(&buf[..*len])?;
            *len = 0;
        }
        Ok::<(), std::io::Error>(())
    };
    let push_frame = |w: &mut BufWriter<std::fs::File>,
                      buf: &mut [u8],
                      len: &mut usize,
                      l: f32,
                      r: f32|
     -> std::io::Result<()> {
        let ql = (l.clamp(-1.0, 1.0) * 32_767.0).round() as i16;
        let qr = (r.clamp(-1.0, 1.0) * 32_767.0).round() as i16;
        buf[*len..*len + 2].copy_from_slice(&ql.to_le_bytes());
        buf[*len + 2..*len + 4].copy_from_slice(&qr.to_le_bytes());
        *len += 4;
        if *len == buf.len() {
            flush_bytes(w, buf, len)?;
        }
        Ok(())
    };
    let write_wav_header = |w: &mut BufWriter<std::fs::File>,
                            riff_size: u32,
                            data_bytes: u32|
     -> std::io::Result<()> {
        w.write_all(b"RIFF")?;
        w.write_all(&riff_size.to_le_bytes())?;
        w.write_all(b"WAVE")?;
        w.write_all(b"fmt ")?;
        w.write_all(&16u32.to_le_bytes())?;
        w.write_all(&1u16.to_le_bytes())?; // PCM
        w.write_all(&2u16.to_le_bytes())?; // Stereo
        w.write_all(&out_rate.to_le_bytes())?;
        w.write_all(&byte_rate.to_le_bytes())?;
        w.write_all(&4u16.to_le_bytes())?; // Block align
        w.write_all(&16u16.to_le_bytes())?; // Bits per sample
        w.write_all(b"data")?;
        w.write_all(&data_bytes.to_le_bytes())?;
        Ok(())
    };

    let total_frames: usize;
    if prebuf.len() < prebuf_cap || prebuf.len() >= target_frames {
        // Short clip or early EOF inside pre-buffer: final frame count is already exact.
        total_frames = prebuf.len();
        let fade_in_frames = max_fade_in.min(total_frames / 4);
        let fade_out_frames = max_fade_out.min(total_frames / 3);
        let fade_out_start = total_frames.saturating_sub(fade_out_frames);
        let data_bytes = (total_frames as u64).saturating_mul(4).min(u32::MAX as u64) as u32;
        let riff_size = 36u32.saturating_add(data_bytes);
        write_wav_header(&mut writer, riff_size, data_bytes)?;
        for (idx, (mut sl, mut sr)) in prebuf.into_iter().enumerate() {
            if idx < fade_in_frames {
                let t = (idx as f32) / (fade_in_frames.max(1) as f32);
                let env = 0.5 - 0.5 * (t * std::f32::consts::PI).cos();
                sl *= env;
                sr *= env;
            }
            if idx >= fade_out_start && fade_out_frames > 0 {
                let offset = idx - fade_out_start;
                let t = (offset as f32) / (fade_out_frames.max(1) as f32);
                let env = 0.5 + 0.5 * (t * std::f32::consts::PI).cos();
                sl *= env;
                sr *= env;
            }
            push_frame(&mut writer, &mut pcm_bytes, &mut pcm_bytes_len, sl, sr)?;
        }
        flush_bytes(&mut writer, &mut pcm_bytes, &mut pcm_bytes_len)?;
        writer.flush()?;
    } else {
        // Long clip (>= 1.26 s): `fade_in_frames == max_fade_in` and `fade_out_target == max_fade_out`
        // are guaranteed non-overlapping regardless of where subsequent EOF lands.
        use std::io::{Seek, SeekFrom};
        write_wav_header(&mut writer, 0, 0)?;
        let fade_in_frames = max_fade_in;
        let fade_out_target = max_fade_out;
        let mut tail_buf: std::collections::VecDeque<(f32, f32)> =
            std::collections::VecDeque::with_capacity(fade_out_target.max(1));
        let prebuf_len = prebuf.len();
        let tail_split = prebuf_len.saturating_sub(fade_out_target);
        for (idx, (mut sl, mut sr)) in prebuf.into_iter().enumerate() {
            if idx < fade_in_frames {
                let t = (idx as f32) / (fade_in_frames.max(1) as f32);
                let env = 0.5 - 0.5 * (t * std::f32::consts::PI).cos();
                sl *= env;
                sr *= env;
            }
            if idx < tail_split {
                push_frame(&mut writer, &mut pcm_bytes, &mut pcm_bytes_len, sl, sr)?;
            } else {
                tail_buf.push_back((sl, sr));
            }
        }
        let mut streamed_frames = prebuf_len;
        for _ in prebuf_len..target_frames {
            let Some((l, r)) =
                decoder.next_stereo_frame(&mut raw_buf, out_rate, 1.0, apply_replay_gain)
            else {
                break;
            };
            let sl = crate::dsp::soft_limit(l);
            let sr = crate::dsp::soft_limit(r);
            streamed_frames += 1;
            if fade_out_target > 0 {
                if tail_buf.len() == fade_out_target
                    && let Some((ol, or)) = tail_buf.pop_front()
                {
                    push_frame(&mut writer, &mut pcm_bytes, &mut pcm_bytes_len, ol, or)?;
                }
                tail_buf.push_back((sl, sr));
            } else {
                push_frame(&mut writer, &mut pcm_bytes, &mut pcm_bytes_len, sl, sr)?;
            }
        }
        total_frames = streamed_frames;
        let tail_len = tail_buf.len();
        for (offset, (tl, tr)) in tail_buf.into_iter().enumerate() {
            let t = (offset as f32) / (tail_len.max(1) as f32);
            let env = 0.5 + 0.5 * (t * std::f32::consts::PI).cos();
            push_frame(
                &mut writer,
                &mut pcm_bytes,
                &mut pcm_bytes_len,
                tl * env,
                tr * env,
            )?;
        }
        flush_bytes(&mut writer, &mut pcm_bytes, &mut pcm_bytes_len)?;

        let data_bytes = (total_frames as u64).saturating_mul(4).min(u32::MAX as u64) as u32;
        let riff_size = 36u32.saturating_add(data_bytes);
        writer.flush()?;
        writer.seek(SeekFrom::Start(4))?;
        writer.write_all(&riff_size.to_le_bytes())?;
        writer.seek(SeekFrom::Start(40))?;
        writer.write_all(&data_bytes.to_le_bytes())?;
        writer.flush()?;
    }

    drop(writer);
    file_guard.active = false;
    let exported_ms = ((total_frames as u64).saturating_mul(1_000)) / u64::from(out_rate);
    Ok(exported_ms)
}

fn promote_deck_b_to_a(
    deck_a: &mut Option<ActiveDeck>,
    deck_b: &mut Option<ActiveDeck>,
    crossfade_state: &mut Option<ActiveCrossfade>,
    bass_swap: &mut BassSwapMixer,
    telemetry: &AudioTelemetry,
    emit_finished_event: bool,
) -> bool {
    let Some(next_deck) = deck_b.take() else {
        return false;
    };
    *crossfade_state = None;
    bass_swap.reset();
    telemetry
        .duration_ms
        .store(next_deck.duration_ms, Ordering::Relaxed);
    telemetry
        .sample_rate
        .store(next_deck.sample_rate, Ordering::Relaxed);
    telemetry
        .position_ms
        .store(next_deck.current_pos_ms(), Ordering::Relaxed);
    if emit_finished_event {
        telemetry.auto_transitioned.store(true, Ordering::Release);
        telemetry.track_finished_seq.fetch_add(1, Ordering::AcqRel);
    }
    telemetry.has_deck.store(true, Ordering::Release);
    *deck_a = Some(next_deck);
    true
}

struct PreloadRequest {
    epoch: u64,
    spec: QueuedTrackSpec,
    out_rate: u32,
    playback_speed: f32,
    trim_lead: bool,
}

struct PreloadResult {
    epoch: u64,
    path: PathBuf,
    same_album_consecutive: bool,
    out_rate: u32,
    playback_speed: f32,
    deck: Option<ActiveDeck>,
}

struct DecodeRuntime {
    codecs: CodecRegistry,
    eq: StereoEqProcessor,
    bass_swap: BassSwapMixer,
    spectrum: SpectrumAnalyzer8,
    dsp: PlaybackDspSettings,
    deck_a: Option<ActiveDeck>,
    deck_b: Option<ActiveDeck>,
    deck_b_same_album: bool,
    queued_next: Option<QueuedTrackSpec>,
    crossfade_state: Option<ActiveCrossfade>,
    micro_fade: MicroFade,
    raw_scratch: Vec<f32>,
    preload_gen: u64,
    preload_requested_gen: Option<u64>,
    preload_req_tx: Option<Sender<PreloadRequest>>,
    preload_res_rx: Receiver<PreloadResult>,
    preload_res_tx: Sender<PreloadResult>,
    preloader_handle: Option<thread::JoinHandle<()>>,
}

impl Drop for DecodeRuntime {
    fn drop(&mut self) {
        self.preload_req_tx = None;
        if let Some(handle) = self.preloader_handle.take() {
            let _ = handle.join();
        }
    }
}

impl DecodeRuntime {
    fn new(out_rate: u32, eq_config: &EqConfig) -> Self {
        let (preload_res_tx, preload_res_rx) = mpsc::channel();
        Self {
            codecs: build_codec_registry(),
            eq: StereoEqProcessor::new(out_rate, eq_config),
            bass_swap: BassSwapMixer::new(out_rate),
            spectrum: SpectrumAnalyzer8::new(out_rate),
            dsp: PlaybackDspSettings::default(),
            deck_a: None,
            deck_b: None,
            deck_b_same_album: false,
            queued_next: None,
            crossfade_state: None,
            micro_fade: MicroFade::Steady(1.0),
            raw_scratch: Vec::with_capacity(8192),
            preload_gen: 1,
            preload_requested_gen: None,
            preload_req_tx: None,
            preload_res_rx,
            preload_res_tx,
            preloader_handle: None,
        }
    }

    fn ensure_preloader_started(&mut self) -> Option<&Sender<PreloadRequest>> {
        if self.preload_req_tx.is_none() {
            let (req_tx, req_rx) = mpsc::channel::<PreloadRequest>();
            let res_tx = self.preload_res_tx.clone();
            if let Ok(handle) = thread::Builder::new()
                .name("ferric-audio-preload".to_string())
                .spawn(move || {
                    let codecs = build_codec_registry();
                    let mut scratch = Vec::with_capacity(8192);
                    while let Ok(req) = req_rx.recv() {
                        // Drain queued obsolete requests so only the latest generation opens disk/FFmpeg.
                        let mut latest = req;
                        while let Ok(newer) = req_rx.try_recv() {
                            latest = newer;
                        }
                        let deck = match ActiveDeck::open(
                            &latest.spec.path,
                            latest.out_rate,
                            latest.playback_speed,
                            latest.spec.replay_gain_db,
                            latest.spec.fallback_duration_ms,
                            &codecs,
                        ) {
                            Ok(mut d) => {
                                d.prime_first_chunk(
                                    &mut scratch,
                                    latest.trim_lead,
                                    4.0,
                                    latest.out_rate,
                                    latest.playback_speed,
                                );
                                Some(d)
                            }
                            Err(_) => None,
                        };
                        let _ = res_tx.send(PreloadResult {
                            epoch: latest.epoch,
                            path: latest.spec.path,
                            same_album_consecutive: latest.spec.same_album_consecutive,
                            out_rate: latest.out_rate,
                            playback_speed: latest.playback_speed,
                            deck,
                        });
                    }
                })
            {
                self.preload_req_tx = Some(req_tx);
                self.preloader_handle = Some(handle);
            }
        }
        self.preload_req_tx.as_ref()
    }

    fn bump_preload_gen(&mut self) {
        self.preload_gen = self.preload_gen.wrapping_add(1);
        self.preload_requested_gen = None;
    }

    fn apply_preloaded_result(&mut self, res: PreloadResult, out_rate: u32) -> bool {
        if res.epoch != self.preload_gen {
            return false;
        }
        // The in-flight request for the active preload generation has arrived; clear the
        // marker so EOF promotion never blocks waiting on an already-delivered result.
        self.preload_requested_gen = None;
        if self.deck_b.is_some() {
            return false;
        }
        let matches = self
            .queued_next
            .as_ref()
            .is_some_and(|s| s.path == res.path);
        if !matches {
            return false;
        }
        if res.out_rate != out_rate {
            // Keep `queued_next` intact so Deck B is re-opened at the new device sample rate
            // instead of playing `pending_stereo` resampled for the stale rate.
            return false;
        }
        self.queued_next = None;
        if let Some(mut deck) = res.deck {
            if (res.playback_speed - self.dsp.playback_speed).abs() > 1e-4 {
                deck.set_playback_speed(out_rate, self.dsp.playback_speed);
            }
            self.deck_b_same_album = res.same_album_consecutive;
            self.deck_b = Some(deck);
            true
        } else {
            false
        }
    }

    fn poll_preloaded_deck_b(&mut self, out_rate: u32) {
        while let Ok(res) = self.preload_res_rx.try_recv() {
            let _ = self.apply_preloaded_result(res, out_rate);
        }
    }

    fn maybe_dispatch_deck_b_preload(&mut self, out_rate: u32) {
        if self.deck_b.is_some() || self.preload_requested_gen == Some(self.preload_gen) {
            return;
        }
        let (Some(da), Some(spec)) = (&self.deck_a, &self.queued_next) else {
            return;
        };
        let eff_xfade_ms = if self.dsp.gapless_album_lock && spec.same_album_consecutive {
            0
        } else {
            self.dsp.crossfade_ms
        };
        let preopen_window_ms = u64::from(eff_xfade_ms.saturating_add(8_000).max(12_000));
        if da.duration_ms > 0 && da.remaining_ms() > preopen_window_ms {
            return;
        }
        let trim_lead =
            self.dsp.trim_silence && !(self.dsp.gapless_album_lock && spec.same_album_consecutive);
        let req = PreloadRequest {
            epoch: self.preload_gen,
            spec: spec.clone(),
            out_rate,
            playback_speed: self.dsp.playback_speed,
            trim_lead,
        };
        if let Some(tx) = self.ensure_preloader_started()
            && tx.send(req).is_ok()
        {
            self.preload_requested_gen = Some(self.preload_gen);
        }
    }

    fn promote_or_open_queued_next(&mut self, out_rate: u32, telemetry: &AudioTelemetry) -> bool {
        self.poll_preloaded_deck_b(out_rate);
        if self.deck_b.is_none() && self.preload_requested_gen == Some(self.preload_gen) {
            // Wait briefly for in-flight preloader instead of opening the same file a second time.
            while let Ok(res) = self.preload_res_rx.recv_timeout(Duration::from_millis(600)) {
                let res_epoch = res.epoch;
                if self.apply_preloaded_result(res, out_rate) || res_epoch == self.preload_gen {
                    break;
                }
            }
        }
        if self.deck_b.is_none()
            && let Some(s) = self.queued_next.take()
            && let Ok(mut next_deck) = ActiveDeck::open(
                &s.path,
                out_rate,
                self.dsp.playback_speed,
                s.replay_gain_db,
                s.fallback_duration_ms,
                &self.codecs,
            )
        {
            let trim_lead =
                self.dsp.trim_silence && !(self.dsp.gapless_album_lock && s.same_album_consecutive);
            next_deck.prime_first_chunk(
                &mut self.raw_scratch,
                trim_lead,
                4.0,
                out_rate,
                self.dsp.playback_speed,
            );
            self.deck_b_same_album = s.same_album_consecutive;
            self.deck_b = Some(next_deck);
        }
        self.promote_deck_b(telemetry, true)
    }

    fn load_primary(
        &mut self,
        path: &Path,
        replay_gain_db: i32,
        fallback_duration_ms: u64,
        out_rate: u32,
        telemetry: &AudioTelemetry,
    ) {
        self.load_primary_with_state(
            path,
            replay_gain_db,
            fallback_duration_ms,
            out_rate,
            telemetry,
            true,
            0,
        );
    }

    #[allow(clippy::too_many_arguments)]
    fn load_primary_with_state(
        &mut self,
        path: &Path,
        replay_gain_db: i32,
        fallback_duration_ms: u64,
        out_rate: u32,
        telemetry: &AudioTelemetry,
        start_playing: bool,
        seek_ms: u64,
    ) {
        match ActiveDeck::open(
            path,
            out_rate,
            self.dsp.playback_speed,
            replay_gain_db,
            fallback_duration_ms,
            &self.codecs,
        ) {
            Ok(mut deck) => {
                if self.dsp.trim_silence && seek_ms == 0 {
                    deck.prime_first_chunk(
                        &mut self.raw_scratch,
                        true,
                        0.5,
                        out_rate,
                        self.dsp.playback_speed,
                    );
                }
                if seek_ms > 0
                    && let Err(err) = deck.seek_ms(seek_ms, self.dsp.playback_speed)
                {
                    telemetry.record_seek_error(err.to_string());
                }
                telemetry.bump_epoch();
                telemetry.auto_transitioned.store(false, Ordering::Release);
                telemetry.is_crossfading.store(false, Ordering::Relaxed);
                telemetry
                    .duration_ms
                    .store(deck.duration_ms, Ordering::Relaxed);
                telemetry
                    .sample_rate
                    .store(deck.sample_rate, Ordering::Relaxed);
                telemetry
                    .position_ms
                    .store(deck.current_pos_ms(), Ordering::Relaxed);
                let device_lost_now =
                    start_playing && telemetry.device_lost.load(Ordering::Acquire);
                if device_lost_now {
                    telemetry.resume_on_recovery.store(true, Ordering::Release);
                    telemetry.is_playing.store(false, Ordering::Release);
                } else {
                    telemetry.is_playing.store(start_playing, Ordering::Release);
                }
                telemetry.load_ok_seq.fetch_add(1, Ordering::AcqRel);
                self.eq.reset();
                self.bass_swap.reset();
                self.crossfade_state = None;
                self.deck_b = None;
                self.queued_next = None;
                self.bump_preload_gen();
                self.micro_fade = if !start_playing || device_lost_now {
                    MicroFade::Steady(0.0)
                } else if self.dsp.fade_in_play_ms > 0 {
                    MicroFade::FadingIn {
                        start_gain: 0.0,
                        elapsed_frames: 0,
                        total_frames: ms_to_frames(self.dsp.fade_in_play_ms, out_rate).max(1),
                    }
                } else {
                    MicroFade::Steady(1.0)
                };
                telemetry.has_deck.store(true, Ordering::Release);
                self.deck_a = Some(deck);
            }
            Err(err) => {
                telemetry.bump_epoch();
                telemetry.is_playing.store(false, Ordering::Release);
                telemetry.has_deck.store(false, Ordering::Release);
                telemetry.is_crossfading.store(false, Ordering::Relaxed);
                telemetry.position_ms.store(0, Ordering::Relaxed);
                telemetry.duration_ms.store(0, Ordering::Relaxed);
                telemetry.record_load_error(err.to_string());
                telemetry.resume_on_recovery.store(false, Ordering::Release);
                self.deck_a = None;
                self.deck_b = None;
                self.queued_next = None;
                self.bump_preload_gen();
                self.crossfade_state = None;
                self.bass_swap.reset();
            }
        }
    }

    /// Seamlessly crossfade from currently playing `Deck A` directly into a newly chosen track
    /// without cutting Deck A abruptly (used when user clicks Next or selects another song).
    fn crossfade_to_primary(
        &mut self,
        path: &Path,
        replay_gain_db: i32,
        fallback_duration_ms: u64,
        overlap_ms: u32,
        out_rate: u32,
        telemetry: &AudioTelemetry,
    ) {
        let is_active = self.deck_a.is_some()
            && telemetry.is_playing.load(Ordering::Acquire)
            && overlap_ms >= 200;
        if !is_active {
            self.load_primary(
                path,
                replay_gain_db,
                fallback_duration_ms,
                out_rate,
                telemetry,
            );
            return;
        }
        match ActiveDeck::open(
            path,
            out_rate,
            self.dsp.playback_speed,
            replay_gain_db,
            fallback_duration_ms,
            &self.codecs,
        ) {
            Ok(mut next_deck) => {
                next_deck.prime_first_chunk(
                    &mut self.raw_scratch,
                    self.dsp.trim_silence,
                    2.5,
                    out_rate,
                    self.dsp.playback_speed,
                );
                // If already mid-crossfade, promote current B to A first so the new track overlaps cleanly
                if self.crossfade_state.is_some()
                    && let Some(old_b) = self.deck_b.take()
                {
                    self.deck_a = Some(old_b);
                }
                telemetry
                    .duration_ms
                    .store(next_deck.duration_ms, Ordering::Relaxed);
                telemetry
                    .sample_rate
                    .store(next_deck.sample_rate, Ordering::Relaxed);
                telemetry
                    .position_ms
                    .store(next_deck.current_pos_ms(), Ordering::Relaxed);
                self.deck_b = Some(next_deck);
                self.deck_b_same_album = false;
                self.queued_next = None;
                self.bump_preload_gen();
                self.bass_swap.reset();
                self.crossfade_state = Some(ActiveCrossfade {
                    elapsed_frames: 0,
                    total_frames: ms_to_frames(overlap_ms.min(6_000), out_rate).max(1),
                    curve: self.dsp.fade_curve,
                    is_manual_switch: true,
                    ui_handed_off: true,
                });
                telemetry.is_crossfading.store(true, Ordering::Relaxed);
                if telemetry.device_lost.load(Ordering::Acquire) {
                    telemetry.resume_on_recovery.store(true, Ordering::Release);
                    telemetry.is_playing.store(false, Ordering::Release);
                    self.micro_fade = MicroFade::Steady(0.0);
                } else {
                    telemetry.is_playing.store(true, Ordering::Release);
                    self.micro_fade = MicroFade::Steady(1.0);
                }
                telemetry.load_ok_seq.fetch_add(1, Ordering::AcqRel);
            }
            Err(err) => {
                telemetry.bump_epoch();
                telemetry.is_playing.store(false, Ordering::Release);
                telemetry.has_deck.store(false, Ordering::Release);
                telemetry.is_crossfading.store(false, Ordering::Relaxed);
                telemetry.position_ms.store(0, Ordering::Relaxed);
                telemetry.duration_ms.store(0, Ordering::Relaxed);
                telemetry.record_load_error(err.to_string());
                telemetry.resume_on_recovery.store(false, Ordering::Release);
                self.deck_a = None;
                self.deck_b = None;
                self.queued_next = None;
                self.bump_preload_gen();
                self.crossfade_state = None;
                self.bass_swap.reset();
            }
        }
    }

    fn set_queued_next(
        &mut self,
        path: Option<PathBuf>,
        same_album_consecutive: bool,
        replay_gain_db: i32,
        fallback_duration_ms: u64,
        telemetry: &AudioTelemetry,
    ) {
        let abort_pre_handoff_if_mismatched = |rt: &mut Self, incoming: Option<&PathBuf>| {
            if let Some(xf) = rt.crossfade_state
                && !xf.is_manual_switch
                && !xf.ui_handed_off
            {
                let same_target = incoming
                    .zip(rt.deck_b.as_ref())
                    .is_some_and(|(p, db)| db.path == *p);
                if !same_target {
                    rt.crossfade_state = None;
                    rt.deck_b = None;
                    rt.bass_swap.reset();
                    telemetry.is_crossfading.store(false, Ordering::Relaxed);
                }
            }
        };
        match path {
            Some(p) => {
                abort_pre_handoff_if_mismatched(self, Some(&p));
                if self.crossfade_state.is_none()
                    && let Some(existing_b) = &self.deck_b
                    && existing_b.path == p
                {
                    self.deck_b_same_album = same_album_consecutive;
                    self.queued_next = None;
                    return;
                }
                if self.crossfade_state.is_none()
                    && self.queued_next.as_ref().is_some_and(|s| {
                        s.path == p
                            && s.same_album_consecutive == same_album_consecutive
                            && s.replay_gain_db == replay_gain_db
                            && s.fallback_duration_ms == fallback_duration_ms
                    })
                {
                    return;
                }
                if self.crossfade_state.is_none() {
                    self.deck_b = None;
                }
                self.bump_preload_gen();
                self.queued_next = Some(QueuedTrackSpec {
                    path: p,
                    same_album_consecutive,
                    replay_gain_db,
                    fallback_duration_ms,
                });
            }
            None => {
                abort_pre_handoff_if_mismatched(self, None);
                self.queued_next = None;
                self.bump_preload_gen();
                if self.crossfade_state.is_none() {
                    self.deck_b = None;
                }
            }
        }
    }

    fn promote_deck_b(&mut self, telemetry: &AudioTelemetry, emit_finished_event: bool) -> bool {
        telemetry.is_crossfading.store(false, Ordering::Relaxed);
        promote_deck_b_to_a(
            &mut self.deck_a,
            &mut self.deck_b,
            &mut self.crossfade_state,
            &mut self.bass_swap,
            telemetry,
            emit_finished_event,
        )
    }
}

fn decode_loop(
    cmd_rx: Receiver<EngineCommand>,
    mut producer: rtrb::Producer<(u32, [f32; 2])>,
    mut out_rate: u32,
    mut eq_config: EqConfig,
    telemetry: Arc<AudioTelemetry>,
    headless: bool,
) {
    let mut rt = DecodeRuntime::new(out_rate, &eq_config);
    let mut target_volume = 1.0_f32;
    let mut smoothed_volume = 1.0_f32;
    let mut ducking = DuckingState::default();
    let mut dsp_scratch = Vec::with_capacity(2048);

    let mut pending_cmd: Option<EngineCommand> = None;
    let mut last_hb = telemetry.cb_heartbeat.load(Ordering::Relaxed);
    let mut stall_ticks = 0u32;

    loop {
        while let Some(cmd) = pending_cmd.take().or_else(|| cmd_rx.try_recv().ok()) {
            match cmd {
                EngineCommand::LoadAndPlay(path) => {
                    if telemetry.device_lost.load(Ordering::Acquire) {
                        telemetry.resume_on_recovery.store(true, Ordering::Release);
                    }
                    rt.load_primary(&path, 0, 0, out_rate, &telemetry);
                }
                EngineCommand::LoadAndPlayTrack {
                    path,
                    replay_gain_db,
                    fallback_duration_ms,
                    seek_ms,
                } => {
                    if telemetry.device_lost.load(Ordering::Acquire) {
                        telemetry.resume_on_recovery.store(true, Ordering::Release);
                    }
                    rt.load_primary_with_state(
                        &path,
                        replay_gain_db,
                        fallback_duration_ms,
                        out_rate,
                        &telemetry,
                        true,
                        seek_ms,
                    );
                }
                EngineCommand::LoadPausedTrack {
                    path,
                    replay_gain_db,
                    fallback_duration_ms,
                    seek_ms,
                } => {
                    telemetry.resume_on_recovery.store(false, Ordering::Release);
                    rt.load_primary_with_state(
                        &path,
                        replay_gain_db,
                        fallback_duration_ms,
                        out_rate,
                        &telemetry,
                        false,
                        seek_ms,
                    );
                }
                EngineCommand::CrossfadeToTrack {
                    path,
                    replay_gain_db,
                    fallback_duration_ms,
                    overlap_ms,
                } => {
                    if telemetry.device_lost.load(Ordering::Acquire) {
                        telemetry.resume_on_recovery.store(true, Ordering::Release);
                    }
                    rt.crossfade_to_primary(
                        &path,
                        replay_gain_db,
                        fallback_duration_ms,
                        overlap_ms,
                        out_rate,
                        &telemetry,
                    );
                }
                EngineCommand::QueueNext(path) => {
                    rt.set_queued_next(path, false, 0, 0, &telemetry);
                }
                EngineCommand::QueueNextTrack {
                    path,
                    same_album_consecutive,
                    replay_gain_db,
                    fallback_duration_ms,
                } => {
                    rt.set_queued_next(
                        path,
                        same_album_consecutive,
                        replay_gain_db,
                        fallback_duration_ms,
                        &telemetry,
                    );
                }
                EngineCommand::Play => {
                    if rt.deck_a.is_some() {
                        if telemetry.device_lost.load(Ordering::Acquire) {
                            telemetry.resume_on_recovery.store(true, Ordering::Release);
                            telemetry.is_playing.store(false, Ordering::Release);
                            rt.micro_fade = MicroFade::Steady(0.0);
                        } else {
                            telemetry.resume_on_recovery.store(false, Ordering::Release);
                            let start_gain = if telemetry.is_playing.load(Ordering::Relaxed) {
                                rt.micro_fade.current_gain()
                            } else {
                                0.0
                            };
                            telemetry.is_playing.store(true, Ordering::Release);
                            rt.micro_fade = if rt.dsp.fade_in_play_ms > 0 {
                                MicroFade::FadingIn {
                                    start_gain,
                                    elapsed_frames: 0,
                                    total_frames: ms_to_frames(rt.dsp.fade_in_play_ms, out_rate)
                                        .max(1),
                                }
                            } else {
                                MicroFade::Steady(1.0)
                            };
                        }
                    }
                }
                EngineCommand::Pause => {
                    telemetry.resume_on_recovery.store(false, Ordering::Release);
                    if rt.deck_a.is_some()
                        && telemetry.is_playing.load(Ordering::Relaxed)
                        && !telemetry.device_lost.load(Ordering::Acquire)
                    {
                        if !matches!(rt.micro_fade, MicroFade::Pausing { .. }) {
                            rt.micro_fade = MicroFade::Pausing {
                                start_gain: rt.micro_fade.current_gain(),
                                elapsed_frames: 0,
                                total_frames: ms_to_frames(120, out_rate).max(1),
                            };
                        }
                    } else {
                        telemetry.is_playing.store(false, Ordering::Release);
                        rt.micro_fade = MicroFade::Steady(0.0);
                    }
                }
                EngineCommand::TogglePlayPause => {
                    if rt.deck_a.is_some() {
                        let lost = telemetry.device_lost.load(Ordering::Acquire);
                        let actively_playing = (telemetry.is_playing.load(Ordering::Relaxed)
                            || (lost && telemetry.resume_on_recovery.load(Ordering::Acquire)))
                            && !matches!(rt.micro_fade, MicroFade::Pausing { .. });
                        if actively_playing {
                            telemetry.resume_on_recovery.store(false, Ordering::Release);
                            if lost {
                                telemetry.is_playing.store(false, Ordering::Release);
                                rt.micro_fade = MicroFade::Steady(0.0);
                            } else {
                                rt.micro_fade = MicroFade::Pausing {
                                    start_gain: rt.micro_fade.current_gain(),
                                    elapsed_frames: 0,
                                    total_frames: ms_to_frames(120, out_rate).max(1),
                                };
                            }
                        } else if lost {
                            telemetry.resume_on_recovery.store(true, Ordering::Release);
                            telemetry.is_playing.store(false, Ordering::Release);
                            rt.micro_fade = MicroFade::Steady(0.0);
                        } else {
                            telemetry.resume_on_recovery.store(false, Ordering::Release);
                            let start_gain = if telemetry.is_playing.load(Ordering::Relaxed) {
                                rt.micro_fade.current_gain()
                            } else {
                                0.0
                            };
                            telemetry.is_playing.store(true, Ordering::Release);
                            rt.micro_fade = if rt.dsp.fade_in_play_ms > 0 {
                                MicroFade::FadingIn {
                                    start_gain,
                                    elapsed_frames: 0,
                                    total_frames: ms_to_frames(rt.dsp.fade_in_play_ms, out_rate)
                                        .max(1),
                                }
                            } else {
                                MicroFade::Steady(1.0)
                            };
                        }
                    }
                }
                EngineCommand::Stop => {
                    telemetry.bump_epoch();
                    telemetry.is_playing.store(false, Ordering::Release);
                    telemetry.has_deck.store(false, Ordering::Release);
                    telemetry.resume_on_recovery.store(false, Ordering::Release);
                    telemetry.is_crossfading.store(false, Ordering::Relaxed);
                    telemetry.auto_transitioned.store(false, Ordering::Release);
                    telemetry.position_ms.store(0, Ordering::Relaxed);
                    telemetry.store_spectrum([0; 8]);
                    rt.deck_a = None;
                    rt.deck_b = None;
                    rt.queued_next = None;
                    rt.bump_preload_gen();
                    rt.crossfade_state = None;
                    rt.micro_fade = MicroFade::Steady(0.0);
                    rt.bass_swap.reset();
                }
                EngineCommand::SeekMs(ms) => {
                    let seek_deck_b = rt
                        .crossfade_state
                        .is_some_and(|xf| xf.ui_handed_off || xf.is_manual_switch)
                        && rt.deck_b.is_some();
                    let speed = rt.dsp.playback_speed;
                    let seek_res: Option<AudioResult<u64>> = if seek_deck_b {
                        let res = rt.deck_b.as_mut().map(|db| db.seek_ms(ms, speed));
                        if matches!(res, Some(Ok(_))) {
                            rt.promote_deck_b(&telemetry, false);
                        }
                        res
                    } else {
                        rt.deck_a.as_mut().map(|da| da.seek_ms(ms, speed))
                    };
                    match seek_res {
                        Some(Ok(actual)) => {
                            telemetry.bump_epoch();
                            telemetry.position_ms.store(actual, Ordering::Relaxed);
                            rt.eq.reset();
                            if rt.crossfade_state.is_some() {
                                rt.crossfade_state = None;
                                if let Some(old_b) = rt.deck_b.take()
                                    && rt.queued_next.is_none()
                                {
                                    rt.queued_next = Some(QueuedTrackSpec {
                                        path: old_b.path,
                                        same_album_consecutive: rt.deck_b_same_album,
                                        replay_gain_db: old_b.replay_gain_db,
                                        fallback_duration_ms: old_b.duration_ms,
                                    });
                                    rt.bump_preload_gen();
                                }
                                telemetry.is_crossfading.store(false, Ordering::Relaxed);
                                rt.bass_swap.reset();
                            }
                            if rt.dsp.fade_in_play_ms > 0
                                && telemetry.is_playing.load(Ordering::Relaxed)
                                && !matches!(rt.micro_fade, MicroFade::Pausing { .. })
                            {
                                rt.micro_fade = MicroFade::FadingIn {
                                    start_gain: 0.0,
                                    elapsed_frames: 0,
                                    total_frames: ms_to_frames(rt.dsp.fade_in_play_ms, out_rate)
                                        .max(1),
                                };
                            }
                        }
                        Some(Err(err)) => {
                            telemetry.record_seek_error(err.to_string());
                        }
                        None => {
                            telemetry.record_seek_error("no active audio deck to seek".to_string());
                        }
                    }
                }
                EngineCommand::SetVolume(v) => {
                    if v.is_finite() {
                        target_volume = v.clamp(0.0, 1.5);
                    }
                }
                EngineCommand::SetDucking(ducked) => {
                    ducking.set_ducked(ducked);
                }
                EngineCommand::SetEq(cfg) => {
                    eq_config = cfg.sanitized();
                    rt.eq.apply_config(&eq_config);
                }
                EngineCommand::SetCrossfadeMs(ms) => {
                    rt.dsp.crossfade_ms = ms.min(12_000);
                }
                EngineCommand::SetDspSettings(new_dsp) => {
                    let sanitized = new_dsp.sanitized();
                    let speed_changed =
                        (sanitized.playback_speed - rt.dsp.playback_speed).abs() > 1e-4;
                    rt.dsp = sanitized;
                    if speed_changed {
                        if let Some(da) = &mut rt.deck_a {
                            da.set_playback_speed(out_rate, rt.dsp.playback_speed);
                        }
                        if let Some(db) = &mut rt.deck_b {
                            db.set_playback_speed(out_rate, rt.dsp.playback_speed);
                        }
                    }
                }
                EngineCommand::ReplaceOutputRing {
                    producer: new_producer,
                    out_rate: new_rate,
                } => {
                    producer = new_producer;
                    stall_ticks = 0;
                    last_hb = telemetry.cb_heartbeat.load(Ordering::Relaxed);
                    telemetry.bump_epoch();
                    if new_rate != out_rate {
                        let old_rate = out_rate.max(8_000);
                        out_rate = new_rate.max(8_000);
                        let rescale = |frames: u64| -> u64 {
                            frames.saturating_mul(u64::from(out_rate)) / u64::from(old_rate)
                        };
                        if let Some(xf) = &mut rt.crossfade_state {
                            xf.elapsed_frames = rescale(xf.elapsed_frames);
                            xf.total_frames = rescale(xf.total_frames).max(1);
                        }
                        match &mut rt.micro_fade {
                            MicroFade::FadingIn {
                                elapsed_frames,
                                total_frames,
                                ..
                            }
                            | MicroFade::Pausing {
                                elapsed_frames,
                                total_frames,
                                ..
                            } => {
                                *elapsed_frames = rescale(*elapsed_frames);
                                *total_frames = rescale(*total_frames).max(1);
                            }
                            MicroFade::Steady(_) => {}
                        }
                        rt.eq.set_sample_rate(out_rate, &eq_config);
                        rt.bass_swap.set_sample_rate(out_rate);
                        rt.spectrum = SpectrumAnalyzer8::new(out_rate);
                        if let Some(da) = &mut rt.deck_a {
                            da.update_output_rate(out_rate, rt.dsp.playback_speed);
                        }
                        if let Some(db) = &mut rt.deck_b {
                            db.update_output_rate(out_rate, rt.dsp.playback_speed);
                        }
                    }
                    // Restore envelope gain when recovery/device-switch resumes playback from a
                    // load/play/crossfade that happened while `device_lost` left `micro_fade` at
                    // `Steady(0.0)`. Never cancel an active `MicroFade::Pausing` fade-out.
                    if telemetry.is_playing.load(Ordering::Acquire)
                        && matches!(rt.micro_fade, MicroFade::Steady(g) if g <= 0.001)
                    {
                        rt.micro_fade = if rt.dsp.fade_in_play_ms > 0 {
                            MicroFade::FadingIn {
                                start_gain: 0.0,
                                elapsed_frames: 0,
                                total_frames: ms_to_frames(rt.dsp.fade_in_play_ms, out_rate).max(1),
                            }
                        } else {
                            MicroFade::Steady(1.0)
                        };
                    }
                }
                EngineCommand::Shutdown => return,
            }
        }

        let is_playing = telemetry.is_playing.load(Ordering::Relaxed);
        let device_lost = telemetry.device_lost.load(Ordering::Acquire);
        if !is_playing || rt.deck_a.is_none() || device_lost {
            if is_playing && rt.deck_a.is_some() && device_lost {
                // Move active playback intent out of is_playing so decode_loop sleeps
                // rather than spinning while the audio device is unavailable.
                telemetry.mark_device_lost();
            }
            let idle_bins = rt.spectrum.decay_idle();
            telemetry.store_spectrum(idle_bins);
            if idle_bins == [0; 8] {
                if !telemetry.idle_silent.load(Ordering::Acquire) {
                    let wake_before = telemetry.wake_seq.load(Ordering::Acquire);
                    // Let the 260 ms SPSC output ring finish draining cleanly before pausing WASAPI.
                    match cmd_rx.recv_timeout(Duration::from_millis(280)) {
                        Ok(cmd) => {
                            pending_cmd = Some(cmd);
                            continue;
                        }
                        Err(mpsc::RecvTimeoutError::Timeout) => {
                            if telemetry.wake_seq.load(Ordering::Acquire) == wake_before {
                                telemetry.idle_silent.store(true, Ordering::Release);
                            }
                        }
                        Err(mpsc::RecvTimeoutError::Disconnected) => return,
                    }
                }
                // True 0 Hz idle wait: blocks kernel-side until next command arrives (<0.1 ms wakeup).
                match cmd_rx.recv() {
                    Ok(cmd) => pending_cmd = Some(cmd),
                    Err(_) => return,
                }
            } else {
                thread::sleep(Duration::from_millis(16));
            }
            continue;
        }
        telemetry.idle_silent.store(false, Ordering::Relaxed);

        let max_frames = if headless {
            1024
        } else {
            let slots = producer.slots();
            if slots < 1024 {
                let hb = telemetry.cb_heartbeat.load(Ordering::Relaxed);
                if hb == last_hb {
                    stall_ticks = stall_ticks.saturating_add(1);
                    // ~450 ms with zero output callback progress => WASAPI stream silently died.
                    if stall_ticks >= 45 {
                        telemetry.mark_device_lost();
                        stall_ticks = 0;
                    }
                } else {
                    last_hb = hb;
                    stall_ticks = 0;
                }
                thread::sleep(Duration::from_millis(10));
                continue;
            }
            stall_ticks = 0;
            last_hb = telemetry.cb_heartbeat.load(Ordering::Relaxed);
            slots.min(1024)
        };

        // 1. Poll background Deck B preloader and dispatch non-blocking pre-open when approaching end.
        rt.poll_preloaded_deck_b(out_rate);
        rt.maybe_dispatch_deck_b_preload(out_rate);

        // 2. Evaluate Smart Trailing-Silence Trigger + Crossfade Overlap Start.
        if rt.crossfade_state.is_none()
            && rt.deck_b.is_some()
            && let Some(da) = &rt.deck_a
        {
            let album_locked = rt.dsp.gapless_album_lock && rt.deck_b_same_album;
            let raw_xfade_ms = if album_locked { 0 } else { rt.dsp.crossfade_ms };
            // Cap overlap to at most 1/3 of track length so short tracks/intros never skip on frame 0.
            let eff_xfade_ms = if da.duration_ms > 0 {
                raw_xfade_ms.min(u32::try_from(da.duration_ms / 3).unwrap_or(u32::MAX))
            } else {
                raw_xfade_ms
            };
            let rem_ms = da.remaining_ms();
            let sustained_silence = da.quiet_outro_frames >= (out_rate as usize / 12).max(512)
                && da.last_chunk_rms < 0.003;

            let time_trigger = eff_xfade_ms > 0
                && da.duration_ms >= 2_000
                && da.current_pos_ms() >= 1_000
                && rem_ms <= u64::from(eff_xfade_ms);
            let silence_trigger = !album_locked
                && rt.dsp.trim_silence
                && da.current_pos_ms() > 2_000
                && (da.duration_ms == 0 || rem_ms <= u64::from(eff_xfade_ms) + 4_500)
                && sustained_silence;

            if time_trigger || silence_trigger {
                let overlap_ms = if eff_xfade_ms > 0 { eff_xfade_ms } else { 180 };
                rt.bass_swap.reset();
                rt.crossfade_state = Some(ActiveCrossfade {
                    elapsed_frames: 0,
                    total_frames: ms_to_frames(overlap_ms, out_rate).max(1),
                    curve: rt.dsp.fade_curve,
                    is_manual_switch: false,
                    ui_handed_off: false,
                });
                telemetry.is_crossfading.store(true, Ordering::Relaxed);
            }
        }

        // 3. Render stereo frames seamlessly across Deck A / Deck B with zero gap.
        dsp_scratch.clear();
        let mut unqueued_track_ended = false;
        let mut pause_completed = false;

        for _ in 0..max_frames {
            let (env_gain, finished_pause) = rt.micro_fade.step_frame();
            if finished_pause {
                pause_completed = true;
                break;
            }

            let mixed_frame = if let Some(mut xfade) = rt.crossfade_state {
                let sample_a = rt
                    .deck_a
                    .as_mut()
                    .and_then(|da| {
                        da.next_stereo_frame(
                            &mut rt.raw_scratch,
                            out_rate,
                            rt.dsp.playback_speed,
                            rt.dsp.replay_gain,
                        )
                    })
                    .unwrap_or((0.0, 0.0));

                let sample_b = rt.deck_b.as_mut().and_then(|db| {
                    db.next_stereo_frame(
                        &mut rt.raw_scratch,
                        out_rate,
                        rt.dsp.playback_speed,
                        rt.dsp.replay_gain,
                    )
                });

                match sample_b {
                    Some(sb) => {
                        let progress = (xfade.elapsed_frames as f32
                            / xfade.total_frames.max(1) as f32)
                            .clamp(0.0, 1.0);
                        let (ml, mr) = rt.bass_swap.mix_frame(sample_a, sb, progress, xfade.curve);
                        xfade.elapsed_frames += 1;
                        // Adaptively hand off UI metadata & clock to incoming Deck B once it enters
                        // (~15% into the user's chosen crossfade duration) instead of waiting until
                        // the full crossfade tail finishes.
                        if !xfade.is_manual_switch && !xfade.ui_handed_off && progress >= 0.15 {
                            xfade.ui_handed_off = true;
                            if let Some(db) = &rt.deck_b {
                                telemetry
                                    .duration_ms
                                    .store(db.duration_ms, Ordering::Relaxed);
                                telemetry
                                    .sample_rate
                                    .store(db.sample_rate, Ordering::Relaxed);
                                telemetry
                                    .position_ms
                                    .store(db.current_pos_ms(), Ordering::Relaxed);
                            }
                            telemetry.auto_transitioned.store(true, Ordering::Release);
                            telemetry.track_finished_seq.fetch_add(1, Ordering::AcqRel);
                        }
                        if xfade.elapsed_frames >= xfade.total_frames {
                            let emit_now = !xfade.is_manual_switch && !xfade.ui_handed_off;
                            rt.promote_deck_b(&telemetry, emit_now);
                        } else {
                            rt.crossfade_state = Some(xfade);
                        }
                        Some((ml, mr))
                    }
                    None => {
                        rt.crossfade_state = None;
                        rt.deck_b = None;
                        telemetry.is_crossfading.store(false, Ordering::Relaxed);
                        if xfade.ui_handed_off {
                            if rt.promote_or_open_queued_next(out_rate, &telemetry) {
                                rt.deck_a.as_mut().and_then(|da| {
                                    da.next_stereo_frame(
                                        &mut rt.raw_scratch,
                                        out_rate,
                                        rt.dsp.playback_speed,
                                        rt.dsp.replay_gain,
                                    )
                                })
                            } else {
                                unqueued_track_ended = true;
                                None
                            }
                        } else {
                            Some(sample_a)
                        }
                    }
                }
            } else {
                let primary = rt.deck_a.as_mut().and_then(|da| {
                    da.next_stereo_frame(
                        &mut rt.raw_scratch,
                        out_rate,
                        rt.dsp.playback_speed,
                        rt.dsp.replay_gain,
                    )
                });

                match primary {
                    Some(frame) => Some(frame),
                    None => {
                        if rt.promote_or_open_queued_next(out_rate, &telemetry) {
                            rt.deck_a.as_mut().and_then(|da| {
                                da.next_stereo_frame(
                                    &mut rt.raw_scratch,
                                    out_rate,
                                    rt.dsp.playback_speed,
                                    rt.dsp.replay_gain,
                                )
                            })
                        } else {
                            unqueued_track_ended = true;
                            None
                        }
                    }
                }
            };

            let Some((mut l, mut r)) = mixed_frame else {
                break;
            };
            l *= env_gain;
            r *= env_gain;
            if rt.dsp.mono_audio {
                let mono = 0.5 * (l + r);
                l = mono;
                r = mono;
            }
            dsp_scratch.push(l);
            dsp_scratch.push(r);
        }

        let decoded_pos_ms = if let Some(xf) = rt.crossfade_state
            && (xf.is_manual_switch || xf.ui_handed_off)
            && let Some(db) = &rt.deck_b
        {
            Some(db.current_pos_ms())
        } else {
            rt.deck_a.as_ref().map(ActiveDeck::current_pos_ms)
        };

        if !dsp_scratch.is_empty() {
            ducking.step_block(dsp_scratch.len() / 2, out_rate);
            let effective_target = ducking.effective_volume(target_volume);
            rt.eq.process_interleaved_stereo_ramped(
                &mut dsp_scratch,
                &mut smoothed_volume,
                effective_target,
            );
            if !telemetry.spectrum_disabled.load(Ordering::Relaxed) {
                telemetry.store_spectrum(rt.spectrum.analyze_interleaved(&dsp_scratch));
            }
            if !headless {
                let push_epoch = telemetry.active_epoch.load(Ordering::Acquire);
                for &[l, r] in dsp_scratch.as_chunks::<2>().0 {
                    if producer.push((push_epoch, [l, r])).is_err() {
                        break;
                    }
                }
            } else {
                thread::sleep(Duration::from_millis(8));
            }
        }

        if let Some(raw_pos) = decoded_pos_ms {
            let audible_pos = if headless {
                raw_pos
            } else {
                let cap = producer.buffer().capacity();
                let queued_frames = cap.saturating_sub(producer.slots());
                let spd = f64::from(safe_speed(rt.dsp.playback_speed));
                let delay_ms = ((queued_frames as f64 * 1_000.0 * spd)
                    / f64::from(out_rate.max(8_000)))
                .round() as u64;
                raw_pos.saturating_sub(delay_ms)
            };
            telemetry.position_ms.store(audible_pos, Ordering::Relaxed);
        }

        if pause_completed {
            telemetry.is_playing.store(false, Ordering::Release);
            telemetry.store_spectrum([0; 8]);
        }

        if unqueued_track_ended {
            rt.deck_a = None;
            rt.crossfade_state = None;
            telemetry.is_playing.store(false, Ordering::Release);
            telemetry.has_deck.store(false, Ordering::Release);
            telemetry.auto_transitioned.store(false, Ordering::Release);
            telemetry.store_spectrum([0; 8]);
            telemetry.track_finished_seq.fetch_add(1, Ordering::AcqRel);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::demo_synth::ensure_demo_tracks;

    #[test]
    fn dual_deck_manual_and_auto_crossfade_overlap_with_zero_gap() {
        let dir = std::env::temp_dir().join(format!("ferric_xfade_test_{}", std::process::id()));
        let tracks = ensure_demo_tracks(&dir).expect("generate demo wav tracks");
        assert!(tracks.len() >= 2);
        let p0 = tracks[0].path.clone().expect("track 0 path");
        let p1 = tracks[1].path.clone().expect("track 1 path");
        let dur0 = tracks[0].duration_ms;
        let dur1 = tracks[1].duration_ms;

        let engine = AudioEngine::start_headless(EqConfig::default());
        let dsp = PlaybackDspSettings {
            crossfade_ms: 2_000,
            gapless_album_lock: false,
            trim_silence: false,
            ..Default::default()
        };
        engine.send(EngineCommand::SetDspSettings(dsp));

        // 1. Start track 0 and verify playback begins
        engine.send(EngineCommand::LoadAndPlayTrack {
            path: p0.clone(),
            replay_gain_db: 0,
            fallback_duration_ms: dur0,
            seek_ms: 0,
        });
        let started_deadline = std::time::Instant::now() + Duration::from_secs(6);
        let mut started = false;
        while std::time::Instant::now() < started_deadline {
            let s = engine.telemetry();
            if s.is_playing && s.duration_ms > 0 {
                started = true;
                break;
            }
            thread::sleep(Duration::from_millis(5));
        }
        assert!(started, "track 0 should start playing in headless engine");

        // 2. Manual CrossfadeToTrack must overlap Deck A -> Deck B without cutting playback
        engine.send(EngineCommand::CrossfadeToTrack {
            path: p1,
            replay_gain_db: 0,
            fallback_duration_ms: dur1,
            overlap_ms: 800,
        });
        let manual_deadline = std::time::Instant::now() + Duration::from_secs(8);
        let mut saw_manual_xfade = false;
        let mut manual_done = false;
        while std::time::Instant::now() < manual_deadline {
            let s = engine.telemetry();
            if s.is_crossfading {
                saw_manual_xfade = true;
            } else if saw_manual_xfade && s.is_playing {
                manual_done = true;
                break;
            }
            thread::sleep(Duration::from_millis(5));
        }
        assert!(
            saw_manual_xfade,
            "manual CrossfadeToTrack should enter dual-deck overlap"
        );
        assert!(
            manual_done,
            "manual crossfade should promote Deck B cleanly while staying playing"
        );
        assert_eq!(
            engine.telemetry().track_finished_seq,
            0,
            "manual crossfade switch must not emit spurious track_finished_seq"
        );

        // 3. Queue next track and seek near end to verify automatic overlap crossfade before EOF
        engine.send(EngineCommand::QueueNextTrack {
            path: Some(p0),
            same_album_consecutive: false,
            replay_gain_db: 0,
            fallback_duration_ms: dur0,
        });
        let seek_target = dur1.saturating_sub(2_400);
        engine.send(EngineCommand::SeekMs(seek_target));

        let auto_deadline = std::time::Instant::now() + Duration::from_secs(12);
        let mut saw_auto_xfade = false;
        let mut handed_off_during_xfade = false;
        let mut promoted = false;
        while std::time::Instant::now() < auto_deadline {
            let s = engine.telemetry();
            if s.is_crossfading {
                saw_auto_xfade = true;
                if s.track_finished_seq == 1 && s.auto_transitioned {
                    handed_off_during_xfade = true;
                }
            }
            if saw_auto_xfade
                && !s.is_crossfading
                && s.track_finished_seq == 1
                && s.auto_transitioned
            {
                promoted = true;
                break;
            }
            thread::sleep(Duration::from_millis(5));
        }
        assert!(
            saw_auto_xfade,
            "automatic end-of-track crossfade must start overlapping before Deck A ends"
        );
        assert!(
            handed_off_during_xfade,
            "UI must adaptively hand off to incoming Deck B during crossfade without waiting for tail completion"
        );
        assert!(
            promoted,
            "Deck B must finish promoting cleanly with exactly one track_finished_seq increment"
        );

        engine.send(EngineCommand::Shutdown);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn ducking_attenuates_independently_and_restores_exact_volume() {
        let mut duck = DuckingState::default();
        assert!((duck.current_gain() - 1.0).abs() < 1e-6);
        assert!((duck.effective_volume(0.85) - 0.85).abs() < 1e-6);

        duck.set_ducked(true);
        for _ in 0..120 {
            duck.step_block(256, 48_000);
        }
        assert!(duck.current_gain() <= 0.27 && duck.current_gain() >= 0.23);
        // Changing user volume while ducked must scale proportionally without corrupting stored volume.
        assert!((duck.effective_volume(0.60) - 0.15).abs() < 0.02);

        duck.set_ducked(false);
        for _ in 0..160 {
            duck.step_block(256, 48_000);
        }
        assert!((duck.current_gain() - 1.0).abs() < 1e-3);
        assert!((duck.effective_volume(0.60) - 0.60).abs() < 1e-3);
    }

    #[test]
    fn content_opener_decodes_content_uri_in_headless_engine() {
        use crate::content::{ContentOpener, register_scoped_content_opener_for_test};

        let dir = std::env::temp_dir().join(format!("ferric_content_uri_{}", std::process::id()));
        let tracks = ensure_demo_tracks(&dir).expect("demo wav");
        let wav_path = tracks[0].path.clone().expect("wav path");

        struct MapOpener(PathBuf);
        impl ContentOpener for MapOpener {
            fn open_file(&self, uri: &str) -> std::io::Result<std::fs::File> {
                if uri == "content://ferric-test/track0.wav" {
                    std::fs::File::open(&self.0)
                } else {
                    Err(std::io::Error::new(
                        std::io::ErrorKind::NotFound,
                        "unknown test content uri",
                    ))
                }
            }
        }

        let _guard = register_scoped_content_opener_for_test(Arc::new(MapOpener(wav_path)));
        let engine = AudioEngine::start_headless(EqConfig::default());
        engine.send(EngineCommand::SetDucking(true));
        engine.send(EngineCommand::LoadAndPlay(PathBuf::from(
            "content://ferric-test/track0.wav",
        )));

        let mut started = false;
        for _ in 0..100 {
            let s = engine.telemetry();
            if s.is_playing && s.duration_ms > 0 {
                started = true;
                break;
            }
            thread::sleep(Duration::from_millis(10));
        }
        assert!(
            started,
            "content:// URI must decode via registered ContentOpener"
        );
        engine.send(EngineCommand::SetDucking(false));
        engine.send(EngineCommand::Shutdown);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn duration_parsers_decode_webm_ebml_and_duration_tags() {
        // Synthetic Matroska Segment/Info containing TimecodeScale (1_000_000 ns) + float64 Duration (184_500.0 ms)
        let mut info_body = Vec::new();
        info_body.extend_from_slice(&[0x2A, 0xD7, 0xB1, 0x83, 0x0F, 0x42, 0x40]);
        info_body.extend_from_slice(&[0x44, 0x89, 0x88]);
        info_body.extend_from_slice(&184_500.0_f64.to_be_bytes());
        let mut ebml = vec![0x1A, 0x45, 0xDF, 0xA3, 0x15, 0x49, 0xA9, 0x66];
        ebml.push(0x80 | (info_body.len() as u8));
        ebml.extend_from_slice(&info_body);
        assert_eq!(parse_ebml_info_duration_ms(&ebml), Some(184_500));
    }

    #[test]
    fn export_audio_clip_wav_slices_exact_duration_and_valid_riff() {
        let dir = std::env::temp_dir().join(format!("ferric_clip_wav_{}", std::process::id()));
        let tracks = ensure_demo_tracks(&dir).expect("demo wav");
        let src_wav = tracks[0].path.clone().expect("wav path");
        let out_wav = dir.join("clip_out.wav");
        let dur_ms =
            export_audio_clip_wav(&src_wav, 1_000, 5_000, 48_000, 10_000, 0, false, &out_wav)
                .expect("export clip");
        assert!((4_900..=5_050).contains(&dur_ms), "unexpected dur {dur_ms}");
        let bytes = std::fs::read(&out_wav).expect("read out wav");
        assert!(bytes.len() > 44);
        assert_eq!(&bytes[0..4], b"RIFF");
        assert_eq!(&bytes[8..12], b"WAVE");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn export_audio_clip_wav_with_replay_gain_off_and_positive_tag_preserves_unity() {
        let dir = std::env::temp_dir().join(format!("ferric_clip_unity_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).expect("mkdir");
        let src_wav = dir.join("quiet_src.wav");
        // Write 6 seconds at 0.25 peak so ReplayGain ON would auto-boost, whereas OFF keeps 0.25.
        let frames = 48_000usize * 6;
        let data_bytes = (frames * 4) as u32;
        let mut raw = Vec::with_capacity(44 + data_bytes as usize);
        raw.extend_from_slice(b"RIFF");
        raw.extend_from_slice(&(36 + data_bytes).to_le_bytes());
        raw.extend_from_slice(b"WAVEfmt ");
        raw.extend_from_slice(&16_u32.to_le_bytes());
        raw.extend_from_slice(&1_u16.to_le_bytes());
        raw.extend_from_slice(&2_u16.to_le_bytes());
        raw.extend_from_slice(&48_000_u32.to_le_bytes());
        raw.extend_from_slice(&(48_000_u32 * 4).to_le_bytes());
        raw.extend_from_slice(&4_u16.to_le_bytes());
        raw.extend_from_slice(&16_u16.to_le_bytes());
        raw.extend_from_slice(b"data");
        raw.extend_from_slice(&data_bytes.to_le_bytes());
        for i in 0..frames {
            let phase = 2.0 * std::f32::consts::PI * 440.0 * (i as f32) / 48_000.0;
            let sample = (phase.sin() * 0.25 * 32767.0).round() as i16;
            raw.extend_from_slice(&sample.to_le_bytes());
            raw.extend_from_slice(&sample.to_le_bytes());
        }
        std::fs::write(&src_wav, raw).expect("write src wav");

        let out_wav = dir.join("clip_unity.wav");
        export_audio_clip_wav(&src_wav, 0, 5_000, 48_000, 6_000, 6, false, &out_wav)
            .expect("export unity clip");
        let bytes = std::fs::read(&out_wav).expect("read unity clip");
        let mut peak = 0_i32;
        for chunk in bytes[44..].as_chunks::<2>().0 {
            let s = i32::from(i16::from_le_bytes(*chunk)).abs();
            if s > peak {
                peak = s;
            }
        }
        let peak_norm = (peak as f32) / 32_767.0;
        assert!(
            (0.23..=0.27).contains(&peak_norm),
            "expected ~0.25 unity peak with apply_replay_gain=false, got {peak_norm}"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn invalid_audio_file_increments_load_error_seq_and_seek_without_deck_records_error() {
        let dir = std::env::temp_dir().join(format!("ferric_bad_audio_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let tracks = ensure_demo_tracks(&dir).expect("demo wav");
        let good_wav = tracks[0].path.clone().expect("good wav");
        let bad_file = dir.join("corrupt.mp3");
        std::fs::write(&bad_file, b"definitely-not-valid-audio-bytes").expect("write bad file");

        let engine = AudioEngine::start_headless(EqConfig::default());
        engine.send(EngineCommand::LoadAndPlay(good_wav));
        let mut loaded_ok = false;
        for _ in 0..100 {
            let s = engine.telemetry();
            if s.load_ok_seq >= 1 && s.is_playing && s.duration_ms > 0 {
                loaded_ok = true;
                break;
            }
            thread::sleep(Duration::from_millis(10));
        }
        assert!(loaded_ok, "valid wav must increment load_ok_seq and play");

        engine.send(EngineCommand::LoadAndPlay(bad_file));
        let mut errored = false;
        for _ in 0..100 {
            let s = engine.telemetry();
            if s.load_error_seq >= 1 {
                assert!(!s.is_playing, "failed load must clear is_playing");
                assert_eq!(s.position_ms, 0, "failed load must zero position_ms");
                assert_eq!(s.duration_ms, 0, "failed load must zero duration_ms");
                assert!(
                    engine.last_error().is_some(),
                    "failed load must record last_error"
                );
                errored = true;
                break;
            }
            thread::sleep(Duration::from_millis(10));
        }
        assert!(errored, "corrupt file must increment load_error_seq");

        let before_seek_err = engine.telemetry().seek_error_seq;
        engine.send(EngineCommand::SeekMs(5_000));
        let mut seek_errored = false;
        for _ in 0..100 {
            if engine.telemetry().seek_error_seq > before_seek_err {
                seek_errored = true;
                break;
            }
            thread::sleep(Duration::from_millis(10));
        }
        assert!(
            seek_errored,
            "seek with no active deck must increment seek_error_seq"
        );
        assert!(
            engine
                .last_load_error()
                .is_some_and(|m| !m.contains("no active audio deck")),
            "load error must not be clobbered by subsequent seek error"
        );

        // Atomic LoadAndPlayTrack with seek_ms > 0 on a corrupt file must report load_error only
        // and never fire a spurious seek_error_seq.
        let bad_file2 = dir.join("corrupt2.m4a");
        std::fs::write(&bad_file2, b"not-an-mp4-stream").expect("write bad file 2");
        let load_before = engine.telemetry().load_error_seq;
        let seek_before = engine.telemetry().seek_error_seq;
        engine.send(EngineCommand::LoadAndPlayTrack {
            path: bad_file2,
            replay_gain_db: 0,
            fallback_duration_ms: 120_000,
            seek_ms: 45_000,
        });
        let mut second_load_err = false;
        for _ in 0..100 {
            if engine.telemetry().load_error_seq > load_before {
                second_load_err = true;
                break;
            }
            thread::sleep(Duration::from_millis(10));
        }
        assert!(
            second_load_err,
            "corrupt LoadAndPlayTrack with seek_ms must increment load_error_seq"
        );
        assert_eq!(
            engine.telemetry().seek_error_seq,
            seek_before,
            "failed LoadAndPlayTrack with seek_ms must NOT emit a spurious seek_error_seq"
        );

        engine.send(EngineCommand::Shutdown);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn pause_while_device_lost_clears_playing_and_recovery_resume() {
        let dir = std::env::temp_dir().join(format!("ferric_dev_lost_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let tracks = ensure_demo_tracks(&dir).expect("demo wav");
        let wav_path = tracks[0].path.clone().expect("wav path");

        let engine = AudioEngine::start_headless(EqConfig::default());
        engine.send(EngineCommand::LoadAndPlay(wav_path));
        let mut started = false;
        for _ in 0..100 {
            let s = engine.telemetry();
            if s.is_playing && s.load_ok_seq >= 1 {
                started = true;
                break;
            }
            thread::sleep(Duration::from_millis(10));
        }
        assert!(started, "headless engine must start playing");

        engine.telemetry.mark_device_lost();
        assert!(!engine.telemetry.is_playing.load(Ordering::Acquire));
        assert!(engine.telemetry.resume_on_recovery.load(Ordering::Acquire));
        assert!(engine.telemetry().device_lost);

        engine.send(EngineCommand::Pause);
        let mut cleared = false;
        for _ in 0..100 {
            if !engine.telemetry.resume_on_recovery.load(Ordering::Acquire) {
                cleared = true;
                break;
            }
            thread::sleep(Duration::from_millis(5));
        }
        assert!(
            cleared,
            "Pause while device_lost must clear resume_on_recovery immediately"
        );
        assert!(!engine.telemetry().is_playing);

        engine.send(EngineCommand::Shutdown);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn promote_deck_b_to_a_preserves_paused_state() {
        let dir = std::env::temp_dir().join(format!("ferric_promote_pause_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).expect("mkdir");
        let wav = dir.join("b.wav");
        write_test_wav(&wav, 44_100, 0.25);
        let codecs = build_codec_registry();
        let deck = ActiveDeck::open(&wav, 48_000, 1.0, 0, 0, &codecs).expect("open wav");
        let mut deck_a = None;
        let mut deck_b = Some(deck);
        let mut xf = Some(ActiveCrossfade {
            elapsed_frames: 0,
            total_frames: 48_000,
            curve: FadeCurve::default(),
            is_manual_switch: true,
            ui_handed_off: true,
        });
        let mut bass = BassSwapMixer::new(48_000);
        let telemetry = AudioTelemetry::default();
        telemetry.is_playing.store(false, Ordering::Release);
        assert!(promote_deck_b_to_a(
            &mut deck_a,
            &mut deck_b,
            &mut xf,
            &mut bass,
            &telemetry,
            false
        ));
        assert!(!telemetry.is_playing.load(Ordering::Acquire));
        assert!(telemetry.has_deck.load(Ordering::Acquire));
        assert!(deck_a.is_some());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn apply_preloaded_result_rejects_stale_out_rate_without_clearing_queued_next() {
        let dir = std::env::temp_dir().join(format!("ferric_preload_rate_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).expect("mkdir");
        let wav = dir.join("next.wav");
        write_test_wav(&wav, 44_100, 0.25);
        let codecs = build_codec_registry();
        let deck = ActiveDeck::open(&wav, 44_100, 1.0, 0, 0, &codecs).expect("open wav");
        let mut rt = DecodeRuntime::new(48_000, &EqConfig::default());
        rt.queued_next = Some(QueuedTrackSpec {
            path: wav.clone(),
            same_album_consecutive: false,
            replay_gain_db: 0,
            fallback_duration_ms: 0,
        });
        let res = PreloadResult {
            epoch: rt.preload_gen,
            path: wav,
            same_album_consecutive: false,
            out_rate: 44_100,
            playback_speed: 1.0,
            deck: Some(deck),
        };
        assert!(!rt.apply_preloaded_result(res, 48_000));
        assert!(rt.deck_b.is_none());
        assert!(rt.queued_next.is_some());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn mark_device_lost_sets_supervisor_wake_immediately() {
        let telemetry = AudioTelemetry::default();
        assert!(!*telemetry.supervisor_wake.0.lock().unwrap());
        telemetry.is_playing.store(true, Ordering::Release);
        telemetry.mark_device_lost();
        assert!(telemetry.device_lost.load(Ordering::Acquire));
        assert!(telemetry.resume_on_recovery.load(Ordering::Acquire));
        assert!(*telemetry.supervisor_wake.0.lock().unwrap());
    }

    #[test]
    fn replay_gain_normalizes_tagged_and_untagged_tracks_while_off_is_unity() {
        let dir = std::env::temp_dir().join(format!("ferric_rg_norm_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).expect("mkdir");
        let quiet_wav = dir.join("quiet.wav");
        let loud_wav = dir.join("loud.wav");
        write_test_wav(&quiet_wav, 44_100, 0.06);
        write_test_wav(&loud_wav, 44_100, 0.80);

        let codecs = build_codec_registry();
        let mut raw_buf = Vec::new();
        let mut quiet_off =
            ActiveDeck::open(&quiet_wav, 48_000, 1.0, 0, 0, &codecs).expect("open quiet off");
        let mut quiet_on =
            ActiveDeck::open(&quiet_wav, 48_000, 1.0, 0, 0, &codecs).expect("open quiet auto");
        let mut tagged_attenuated =
            ActiveDeck::open(&loud_wav, 48_000, 1.0, -8, 0, &codecs).expect("open tagged -8dB");

        let mut off_sum = 0.0_f32;
        let mut on_sum = 0.0_f32;
        let mut atten_sum = 0.0_f32;
        let n = 4_000usize;
        for _ in 0..n {
            if let Some((l, _)) = quiet_off.next_stereo_frame(&mut raw_buf, 48_000, 1.0, false) {
                off_sum += l * l;
            }
            if let Some((l, _)) = quiet_on.next_stereo_frame(&mut raw_buf, 48_000, 1.0, true) {
                on_sum += l * l;
            }
            if let Some((l, _)) =
                tagged_attenuated.next_stereo_frame(&mut raw_buf, 48_000, 1.0, true)
            {
                atten_sum += l * l;
            }
        }
        let rms_off = (off_sum / n as f32).sqrt();
        let rms_on = (on_sum / n as f32).sqrt();
        let rms_atten = (atten_sum / n as f32).sqrt();
        assert!(
            rms_on > rms_off * 1.4,
            "untagged quiet track with ReplayGain ON ({rms_on}) must be louder than OFF ({rms_off})"
        );
        assert!(
            rms_atten < 0.40,
            "tagged loud track with -8 dB ReplayGain ON ({rms_atten}) must attenuate below original ~0.56 RMS"
        );

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn playback_speed_transitions_stay_continuous_and_release_resampler_at_unity() {
        let dir = std::env::temp_dir().join(format!("ferric_speed_test_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).expect("mkdir");
        let wav = dir.join("sine48k.wav");
        // Write 6 seconds of clean 440 Hz stereo sine at 48 kHz.
        let sample_rate = 48_000u32;
        let frames = (sample_rate * 6) as usize;
        let data_bytes = (frames * 4) as u32;
        let mut buf = Vec::with_capacity(44 + data_bytes as usize);
        buf.extend_from_slice(b"RIFF");
        buf.extend_from_slice(&(36 + data_bytes).to_le_bytes());
        buf.extend_from_slice(b"WAVEfmt ");
        buf.extend_from_slice(&16_u32.to_le_bytes());
        buf.extend_from_slice(&1_u16.to_le_bytes());
        buf.extend_from_slice(&2_u16.to_le_bytes());
        buf.extend_from_slice(&sample_rate.to_le_bytes());
        buf.extend_from_slice(&(sample_rate * 4).to_le_bytes());
        buf.extend_from_slice(&4_u16.to_le_bytes());
        buf.extend_from_slice(&16_u16.to_le_bytes());
        buf.extend_from_slice(b"data");
        buf.extend_from_slice(&data_bytes.to_le_bytes());
        for i in 0..frames {
            let phase = 2.0 * std::f32::consts::PI * 440.0 * (i as f32) / (sample_rate as f32);
            let sample = (phase.sin() * 0.50 * 32767.0).round() as i16;
            buf.extend_from_slice(&sample.to_le_bytes());
            buf.extend_from_slice(&sample.to_le_bytes());
        }
        std::fs::write(&wav, buf).expect("write sine wav");

        let codecs = build_codec_registry();
        let mut raw_buf = Vec::with_capacity(4096);
        let mut deck = ActiveDeck::open(&wav, 48_000, 1.0, 0, 6_000, &codecs).expect("open 48k");
        assert!(
            deck.resampler.is_none(),
            "native 48k->48k at 1.0x should start with zero resampler"
        );

        let speeds = [1.0_f32, 1.15, 1.25, 1.5, 1.0, 0.75, 1.0];
        let mut rendered = Vec::with_capacity(speeds.len() * 6_000);
        let start = std::time::Instant::now();
        for &spd in &speeds {
            deck.set_playback_speed(48_000, spd);
            if (spd - 1.0).abs() <= 1e-4 {
                assert!(
                    deck.resampler.is_none(),
                    "returning to 1.0x on matched 48k->48k stream must release resampler"
                );
            } else {
                assert!(
                    deck.resampler.is_some(),
                    "non-unity speed {spd}x must activate StereoResampler"
                );
            }
            for _ in 0..6_000 {
                let (l, r) = deck
                    .next_stereo_frame(&mut raw_buf, 48_000, spd, false)
                    .expect("expected continuous stereo frame across speed switch");
                assert!(l.is_finite() && r.is_finite());
                rendered.push(l);
            }
        }
        let elapsed_ms = start.elapsed().as_millis();
        assert!(
            elapsed_ms < 500,
            "resampler throughput too slow ({elapsed_ms}ms for 42,000 stereo frames)"
        );

        // Verify zero silent dropout windows anywhere across all speed transitions (each 256-frame
        // window of a 0.50-amp 440 Hz sine wave must stay well above 0.20 RMS).
        for (w_idx, win) in rendered.as_chunks::<256>().0.iter().enumerate() {
            let rms = (win.iter().map(|s| s * s).sum::<f32>() / win.len() as f32).sqrt();
            assert!(
                rms > 0.22,
                "silent dropout detected at window {w_idx} (rms={rms:.4})"
            );
        }

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn export_audio_clip_wav_zero_frames_leaves_no_corrupt_file() {
        let dir =
            std::env::temp_dir().join(format!("ferric_clip_zero_test_{}", std::process::id()));
        let _ = std::fs::create_dir_all(&dir);
        let src = dir.join("src_half_sec.wav");
        let out = dir.join("out_zero.wav");
        write_test_wav(&src, 48_000, 0.5);

        let res = export_audio_clip_wav(&src, 5_000, 5_000, 48_000, 500, 0, false, &out);
        assert!(res.is_err(), "seeking past EOF must return error");
        assert!(
            !out.exists(),
            "zero-frame clip export must not leave behind a 44-byte corrupt WAV file"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn export_audio_clip_wav_short_and_long_envelopes_are_valid() {
        let dir = std::env::temp_dir().join(format!("ferric_clip_env_test_{}", std::process::id()));
        let _ = std::fs::create_dir_all(&dir);
        let src_short = dir.join("src_short.wav");
        let src_long = dir.join("src_long.wav");
        write_test_wav(&src_short, 48_000, 0.5); // 500 ms (< 1.26 s prebuffer)

        // Write a 2.0 s 48 kHz WAV (> 1.26 s prebuffer) to exercise streaming path
        {
            let frames = 96_000usize;
            let data_bytes = (frames * 4) as u32;
            let mut buf = Vec::with_capacity(44 + data_bytes as usize);
            buf.extend_from_slice(b"RIFF");
            buf.extend_from_slice(&(36 + data_bytes).to_le_bytes());
            buf.extend_from_slice(b"WAVEfmt ");
            buf.extend_from_slice(&16_u32.to_le_bytes());
            buf.extend_from_slice(&1_u16.to_le_bytes());
            buf.extend_from_slice(&2_u16.to_le_bytes());
            buf.extend_from_slice(&48_000_u32.to_le_bytes());
            buf.extend_from_slice(&(48_000_u32 * 4).to_le_bytes());
            buf.extend_from_slice(&4_u16.to_le_bytes());
            buf.extend_from_slice(&16_u16.to_le_bytes());
            buf.extend_from_slice(b"data");
            buf.extend_from_slice(&data_bytes.to_le_bytes());
            for i in 0..frames {
                let phase = 2.0 * std::f32::consts::PI * 440.0 * (i as f32) / 48_000.0;
                let s = (phase.sin() * 0.5 * 32_767.0).round() as i16;
                buf.extend_from_slice(&s.to_le_bytes());
                buf.extend_from_slice(&s.to_le_bytes());
            }
            std::fs::write(&src_long, buf).expect("write 2s test wav");
        }

        let out_short = dir.join("out_short.wav");
        let ms_short =
            export_audio_clip_wav(&src_short, 0, 15_000, 48_000, 500, 0, false, &out_short)
                .expect("export short clip");
        assert!(
            (480..=520).contains(&ms_short),
            "unexpected short ms={ms_short}"
        );
        let raw_short = std::fs::read(&out_short).expect("read short wav");
        assert_eq!(&raw_short[0..4], b"RIFF");
        assert_eq!(&raw_short[8..12], b"WAVE");
        let data_sz_short = u32::from_le_bytes(raw_short[40..44].try_into().unwrap()) as usize;
        assert_eq!(data_sz_short + 44, raw_short.len());
        // Midpoint of 500 ms clip must be unfaded (~0.5 amp -> RMS > 0.25)
        let mid_start = 44 + (data_sz_short / 2).saturating_sub(256 * 4);
        let mid_slice = &raw_short[mid_start..mid_start + 512 * 4];
        let mut sq = 0.0_f64;
        for ch in mid_slice.as_chunks::<4>().0 {
            let l = i16::from_le_bytes([ch[0], ch[1]]) as f64 / 32_767.0;
            sq += l * l;
        }
        let mid_rms = (sq / 512.0).sqrt();
        assert!(
            mid_rms > 0.25,
            "short clip mid RMS degraded by double-fade: {mid_rms:.4}"
        );

        let out_long = dir.join("out_long.wav");
        let ms_long =
            export_audio_clip_wav(&src_long, 0, 5_000, 48_000, 2_000, 0, false, &out_long)
                .expect("export long streaming clip");
        assert_eq!(ms_long, 2_000);
        let raw_long = std::fs::read(&out_long).expect("read long wav");
        let riff_sz_long = u32::from_le_bytes(raw_long[4..8].try_into().unwrap()) as usize;
        let data_sz_long = u32::from_le_bytes(raw_long[40..44].try_into().unwrap()) as usize;
        assert_eq!(riff_sz_long + 8, raw_long.len());
        assert_eq!(data_sz_long + 44, raw_long.len());
        // First sample must be faded to 0 and last sample near 0
        let first_l = i16::from_le_bytes([raw_long[44], raw_long[45]]);
        let last_l =
            i16::from_le_bytes([raw_long[raw_long.len() - 4], raw_long[raw_long.len() - 3]]);
        assert_eq!(first_l, 0);
        assert!(
            last_l.abs() < 400,
            "expected smooth fade-out tail, got {last_l}"
        );

        let _ = std::fs::remove_dir_all(&dir);
    }

    fn write_test_wav(path: &Path, sample_rate: u32, amp: f32) {
        let frames = (sample_rate / 2) as usize;
        let data_bytes = (frames * 4) as u32;
        let mut buf = Vec::with_capacity(44 + data_bytes as usize);
        buf.extend_from_slice(b"RIFF");
        buf.extend_from_slice(&(36 + data_bytes).to_le_bytes());
        buf.extend_from_slice(b"WAVEfmt ");
        buf.extend_from_slice(&16_u32.to_le_bytes());
        buf.extend_from_slice(&1_u16.to_le_bytes());
        buf.extend_from_slice(&2_u16.to_le_bytes());
        buf.extend_from_slice(&sample_rate.to_le_bytes());
        buf.extend_from_slice(&(sample_rate * 4).to_le_bytes());
        buf.extend_from_slice(&4_u16.to_le_bytes());
        buf.extend_from_slice(&16_u16.to_le_bytes());
        buf.extend_from_slice(b"data");
        buf.extend_from_slice(&data_bytes.to_le_bytes());
        for i in 0..frames {
            let phase = 2.0 * std::f32::consts::PI * 440.0 * (i as f32) / (sample_rate as f32);
            let sample = (phase.sin() * amp * 32767.0).round() as i16;
            buf.extend_from_slice(&sample.to_le_bytes());
            buf.extend_from_slice(&sample.to_le_bytes());
        }
        std::fs::write(path, buf).expect("write test wav");
    }
}
