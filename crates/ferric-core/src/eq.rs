use crate::{CoreError, CoreResult};
use serde::{Deserialize, Serialize};

pub const STANDARD_10_BAND_FREQS: [f32; 10] = [
    31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0,
];

/// Canonical cross-platform 10-band EQ preset order (shared by Rust core, Desktop, and Android).
pub const EQ_PRESET_NAMES: &[&str] = &[
    "Flat",
    "Harman Ref",
    "Bass Boost",
    "Bass Reducer",
    "Treble Boost",
    "Vocal Clarity",
    "Rock",
    "Pop",
    "R&B / Hip-Hop",
    "Electronic",
    "Jazz",
    "Classical",
    "Acoustic",
    "Loudness",
    "Late Night",
    "Warm Copper",
];

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum EqFilterKind {
    #[default]
    Peaking,
    LowShelf,
    HighShelf,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct EqBand {
    pub freq_hz: f32,
    pub gain_db: f32,
    pub q: f32,
    pub kind: EqFilterKind,
    pub enabled: bool,
}

impl Default for EqBand {
    fn default() -> Self {
        Self {
            freq_hz: 1_000.0,
            gain_db: 0.0,
            q: std::f32::consts::SQRT_2,
            kind: EqFilterKind::Peaking,
            enabled: true,
        }
    }
}

impl EqBand {
    pub fn sanitized(&self) -> Self {
        Self {
            freq_hz: if self.freq_hz.is_finite() {
                self.freq_hz.clamp(20.0, 20_000.0)
            } else {
                1_000.0
            },
            gain_db: if self.gain_db.is_finite() {
                self.gain_db.clamp(-18.0, 18.0)
            } else {
                0.0
            },
            q: if self.q.is_finite() {
                self.q.clamp(0.1, 18.0)
            } else {
                std::f32::consts::SQRT_2
            },
            kind: self.kind,
            enabled: self.enabled,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct EqConfig {
    pub enabled: bool,
    pub preamp_db: f32,
    pub bands: Vec<EqBand>,
    pub preset_name: String,
}

impl Default for EqConfig {
    fn default() -> Self {
        Self::preset("Flat")
    }
}

impl EqConfig {
    /// Human-readable psychoacoustic description of each built-in EQ preset.
    #[must_use]
    pub fn preset_description(name: &str) -> &'static str {
        match name.trim().to_ascii_lowercase().as_str() {
            "flat" => "Neutral reference (0 dB across all bands)",
            "harman ref" | "studio ref" | "harman" => {
                "Harman OE 2018 target · clean sub-bass shelf, anti-mud 250 Hz & smooth air"
            }
            "bass boost" | "deep bass" => {
                "Sub-bass & kick punch (31-62 Hz) with -1.6 dB anti-mud 250 Hz carve"
            }
            "bass reducer" => "Progressive low-end attenuation to tame boomy speakers or IEMs",
            "treble boost" => "Airy upper-octave tilt (4-16 kHz) without 2 kHz glare",
            "vocal clarity" | "vocal" => {
                "Rumble & mud cut, 1-4 kHz vocal intelligibility, -1 dB 8 kHz de-sibilance"
            }
            "rock" => "Punchy kick & bass, -1.8 dB 500 Hz boxiness scoop, guitar & cymbal bite",
            "pop" => "Tight modern low end, vocal-forward 1-4 kHz midrange & polished air",
            "r&b / hip-hop" | "hip-hop" | "r&b" => {
                "Deep 808 sub anchor (31-62 Hz), tight 250 Hz control & crisp hi-hat sheen"
            }
            "electronic" | "edm" | "dance" => {
                "Club sub-bass drop weight, clean mid scoop & shimmering synth highs"
            }
            "jazz" => "Warm upright bass & brass body, relaxed 2 kHz glare, silky brush detail",
            "classical" => "Hall sub-bass foundation, untouched orchestral mids & delicate air",
            "acoustic" => "Woody 125 Hz guitar body, intimate vocal mids & string pluck clarity",
            "loudness" => {
                "ISO 226 equal-loudness contour for low-volume listening (ear-safe 2-4 kHz dip)"
            }
            "late night" | "night" => {
                "Fatigue-free midnight balance · warm low-end body with softened 4-8 kHz highs"
            }
            "warm copper" => "Ferric signature analog warmth · plush low-mids & velvety top end",
            _ => "Custom cascaded 10-band RBJ biquad curve",
        }
    }

    pub fn preset(name: &str) -> Self {
        // Psychoacoustically calibrated 10-band curves (31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz).
        // Preamp is computed mathematically below from the TRUE cascaded biquad transfer function
        // peak (Oratory1990 / AutoEQ -0.2 dB headroom rule) so adjacent-band overlap never clips.
        let (canonical, gains): (&str, [f32; 10]) = match name.trim().to_ascii_lowercase().as_str()
        {
            "harman ref" | "studio ref" | "harman" => (
                "Harman Ref",
                [3.0, 2.2, 0.6, -1.0, -0.3, 0.0, 0.8, 0.4, 0.8, 1.4],
            ),
            "bass boost" | "deep bass" => (
                "Bass Boost",
                [4.2, 4.0, 1.6, -1.6, -0.8, 0.0, 0.4, 0.6, 0.4, 0.2],
            ),
            "bass reducer" => (
                "Bass Reducer",
                [-4.8, -3.8, -2.2, -1.0, 0.0, 0.3, 0.6, 0.8, 0.6, 0.4],
            ),
            "treble boost" => (
                "Treble Boost",
                [0.0, 0.0, 0.0, -0.4, -0.3, 0.0, 0.8, 2.0, 3.2, 3.8],
            ),
            "vocal clarity" | "vocal" => (
                "Vocal Clarity",
                [-2.5, -1.4, -0.4, -1.2, 0.4, 1.8, 2.6, 2.2, -1.0, 0.8],
            ),
            "rock" => (
                "Rock",
                [1.8, 2.6, 1.4, -0.8, -1.8, -0.4, 1.4, 2.4, 2.8, 2.0],
            ),
            "pop" => ("Pop", [1.2, 2.2, 1.0, -0.6, 0.2, 1.2, 1.8, 1.6, 1.4, 1.0]),
            "r&b / hip-hop" | "hip-hop" | "r&b" => (
                "R&B / Hip-Hop",
                [4.4, 3.8, 0.8, -1.2, -1.0, 0.2, 1.2, 1.4, 2.0, 2.4],
            ),
            "electronic" | "edm" | "dance" => (
                "Electronic",
                [3.8, 4.2, 1.8, -0.8, -1.6, -0.4, 0.8, 2.2, 3.2, 3.0],
            ),
            "jazz" => ("Jazz", [1.2, 1.6, 0.8, 0.8, 0.6, 0.0, -0.6, 0.8, 1.8, 1.6]),
            "classical" => (
                "Classical",
                [2.0, 1.4, 0.4, 0.0, 0.0, 0.0, 0.0, 0.6, 1.6, 2.2],
            ),
            "acoustic" => (
                "Acoustic",
                [0.0, 0.8, 1.6, 0.4, 0.2, 1.0, 1.6, 2.2, 1.2, 1.4],
            ),
            // ISO 226:2023 equal-loudness delta (60 vs 80 phon, scaled for musical headroom):
            // progressive sub/bass rise, warm 250 Hz transition, neutral 1 kHz, slight dip in the
            // 2-4 kHz ear-canal peak sensitivity zone, and gentle 8-16 kHz air lift.
            "loudness" => (
                "Loudness",
                [4.6, 3.8, 2.2, 0.8, 0.2, 0.0, -0.8, -1.2, 1.2, 2.6],
            ),
            "late night" | "night" => (
                "Late Night",
                [3.2, 2.8, 1.4, 0.4, 0.0, 0.6, 0.4, -1.4, -1.8, 0.4],
            ),
            "warm copper" => (
                "Warm Copper",
                [2.2, 2.0, 1.2, 0.4, 0.0, -0.4, -0.2, 0.4, 1.0, 1.4],
            ),
            _ => ("Flat", [0.0; 10]),
        };
        let bands = STANDARD_10_BAND_FREQS
            .iter()
            .enumerate()
            .map(|(idx, &freq)| EqBand {
                freq_hz: freq,
                gain_db: gains[idx],
                q: match idx {
                    0 | 9 => std::f32::consts::FRAC_1_SQRT_2,
                    _ => std::f32::consts::SQRT_2,
                },
                kind: match idx {
                    0 => EqFilterKind::LowShelf,
                    9 => EqFilterKind::HighShelf,
                    _ => EqFilterKind::Peaking,
                },
                enabled: true,
            })
            .collect();
        let mut cfg = Self {
            enabled: true,
            preamp_db: 0.0,
            bands,
            preset_name: canonical.to_string(),
        };
        cfg.preamp_db = cfg.recommended_preamp_db(48_000);
        cfg
    }

    /// Evaluate the peak positive gain (dB) of the cascaded biquad filters alone (preamp = 0 dB)
    /// across 20 Hz..20 kHz, including all active band center frequencies.
    #[must_use]
    pub fn peak_filters_db(&self, sample_rate: u32) -> f32 {
        let mut probe = self.clone();
        probe.enabled = true;
        probe.preamp_db = 0.0;
        let min_log = 20.0_f64.log10();
        let max_log = 20_000.0_f64.log10();
        let mut peak = 0.0_f32;
        const GRID_POINTS: usize = 160;
        for i in 0..GRID_POINTS {
            let frac = i as f64 / (GRID_POINTS - 1) as f64;
            let f = 10.0_f64.powf(min_log + frac * (max_log - min_log)) as f32;
            peak = peak.max(probe.response_db_at(f, sample_rate));
        }
        for b in probe.bands.iter().take(32) {
            if b.enabled && b.freq_hz.is_finite() {
                peak = peak.max(probe.response_db_at(b.freq_hz, sample_rate));
            }
        }
        peak
    }

    /// Evaluate the peak effective response (dB) INCLUDING the active `preamp_db` across 20 Hz..20 kHz.
    #[must_use]
    pub fn peak_response_db(&self, sample_rate: u32) -> f32 {
        if !self.enabled {
            return 0.0;
        }
        let preamp = if self.preamp_db.is_finite() {
            self.preamp_db.clamp(-18.0, 18.0)
        } else {
            0.0
        };
        let min_log = 20.0_f64.log10();
        let max_log = 20_000.0_f64.log10();
        let mut peak = f32::NEG_INFINITY;
        const GRID_POINTS: usize = 128;
        for i in 0..GRID_POINTS {
            let frac = i as f64 / (GRID_POINTS - 1) as f64;
            let f = 10.0_f64.powf(min_log + frac * (max_log - min_log)) as f32;
            peak = peak.max(self.response_db_at(f, sample_rate));
        }
        for b in self.bands.iter().take(32) {
            if b.enabled && b.freq_hz.is_finite() {
                peak = peak.max(self.response_db_at(b.freq_hz, sample_rate));
            }
        }
        if peak.is_finite() { peak } else { preamp }
    }

    /// Compute the Oratory1990 / AutoEQ headroom-safe negative preamp (`-(peak + 0.2 dB)` floored
    /// to 0.1 dB) so cascaded overlapping biquad skirts never exceed 0 dBFS.
    #[must_use]
    pub fn recommended_preamp_db(&self, sample_rate: u32) -> f32 {
        let peak = self.peak_filters_db(sample_rate);
        if peak <= 0.05 {
            0.0
        } else {
            let needed = -((peak + 0.2) * 10.0).ceil() / 10.0;
            needed.clamp(-18.0, 0.0)
        }
    }

    /// Sample the true cascaded RBJ magnitude response (dB) on a log frequency grid (20 Hz..20 kHz).
    #[must_use]
    pub fn sample_response_curve(&self, points: usize, sample_rate: u32) -> Vec<f32> {
        let n = points.max(2);
        let min_log = 20.0_f64.log10();
        let max_log = 20_000.0_f64.log10();
        (0..n)
            .map(|i| {
                let frac = i as f64 / (n - 1) as f64;
                let f = 10.0_f64.powf(min_log + frac * (max_log - min_log)) as f32;
                self.response_db_at(f, sample_rate)
            })
            .collect()
    }

    /// Sanitize all numeric fields (`NaN`/`Inf` firewall) and cap band count to prevent DSP blowups.
    pub fn sanitized(&self) -> Self {
        const MAX_EQ_BANDS: usize = 32;
        Self {
            enabled: self.enabled,
            preamp_db: if self.preamp_db.is_finite() {
                self.preamp_db.clamp(-18.0, 18.0)
            } else {
                0.0
            },
            bands: self
                .bands
                .iter()
                .take(MAX_EQ_BANDS)
                .map(EqBand::sanitized)
                .collect(),
            preset_name: self.preset_name.clone(),
        }
    }

    /// Parse standard Equalizer APO `.txt` configuration (AutoEq / Peace compatible).
    pub fn from_equalizer_apo(text: &str) -> CoreResult<Self> {
        const MAX_EQ_BANDS: usize = 32;
        let mut preamp_db = 0.0_f32;
        let mut bands = Vec::new();

        for raw_line in text.lines() {
            let line = raw_line.trim();
            if line.is_empty() || line.starts_with('#') {
                continue;
            }
            if let Some(rest) = line.strip_prefix("Preamp:") {
                let num = rest
                    .split_whitespace()
                    .next()
                    .ok_or_else(|| CoreError::InvalidEqApo(line.to_string()))?;
                let parsed_preamp = num
                    .parse::<f32>()
                    .map_err(|_| CoreError::InvalidEqApo(line.to_string()))?;
                if !parsed_preamp.is_finite() {
                    return Err(CoreError::InvalidEqApo(line.to_string()));
                }
                preamp_db = parsed_preamp.clamp(-18.0, 18.0);
                continue;
            }
            if let Some(rest) = line.strip_prefix("Filter") {
                if bands.len() >= MAX_EQ_BANDS {
                    break;
                }
                let Some((_, body)) = rest.split_once(':') else {
                    continue;
                };
                let tokens: Vec<&str> = body.split_whitespace().collect();
                if tokens.len() < 4 {
                    continue;
                }
                let enabled = tokens[0].eq_ignore_ascii_case("ON");
                let kind = match tokens[1].to_ascii_uppercase().as_str() {
                    "LSC" | "LS" => EqFilterKind::LowShelf,
                    "HSC" | "HS" => EqFilterKind::HighShelf,
                    _ => EqFilterKind::Peaking,
                };
                let mut freq_hz = 1000.0_f32;
                let mut gain_db = 0.0_f32;
                let mut q = 1.41_f32;
                let mut i = 2;
                while i + 1 < tokens.len() {
                    match tokens[i] {
                        "Fc" => {
                            if let Ok(v) = tokens[i + 1].parse::<f32>()
                                && v.is_finite()
                            {
                                freq_hz = v.clamp(20.0, 20_000.0);
                            }
                        }
                        "Gain" => {
                            if let Ok(v) = tokens[i + 1].parse::<f32>()
                                && v.is_finite()
                            {
                                gain_db = v.clamp(-18.0, 18.0);
                            }
                        }
                        "Q" => {
                            if let Ok(v) = tokens[i + 1].parse::<f32>()
                                && v.is_finite()
                            {
                                q = v.clamp(0.1, 18.0);
                            }
                        }
                        _ => {}
                    }
                    i += 1;
                }
                bands.push(EqBand {
                    freq_hz,
                    gain_db,
                    q,
                    kind,
                    enabled,
                });
            }
        }

        if bands.is_empty() {
            return Err(CoreError::InvalidEqApo(
                "no Filter entries found in APO text".to_string(),
            ));
        }

        Ok(Self {
            enabled: true,
            preamp_db,
            bands,
            preset_name: "Imported APO".to_string(),
        })
    }

    /// Export as standard Equalizer APO `.txt` format.
    pub fn to_equalizer_apo(&self) -> String {
        use std::fmt::Write as _;
        let mut out = String::with_capacity(64 + self.bands.len() * 52);
        let _ = writeln!(
            out,
            "# Ferric Parametric EQ ({})\nPreamp: {:.2} dB",
            self.preset_name, self.preamp_db
        );
        for (idx, b) in self.bands.iter().enumerate() {
            let state = if b.enabled { "ON" } else { "OFF" };
            let kind = match b.kind {
                EqFilterKind::Peaking => "PK",
                EqFilterKind::LowShelf => "LSC",
                EqFilterKind::HighShelf => "HSC",
            };
            let _ = writeln!(
                out,
                "Filter {}: {} {} Fc {:.0} Hz Gain {:.2} dB Q {:.2}",
                idx + 1,
                state,
                kind,
                b.freq_hz,
                b.gain_db,
                b.q
            );
        }
        out
    }

    /// Compute the cascaded RBJ biquad magnitude response in dB at `freq_hz`,
    /// including `preamp_db`, clamped to `-18.0..=18.0`.
    pub fn response_db_at(&self, freq_hz: f32, sample_rate: u32) -> f32 {
        if !self.enabled || !freq_hz.is_finite() {
            return 0.0;
        }
        let fs = f64::from(sample_rate.max(8_000));
        let nyquist = fs * 0.48;
        let f_eval = f64::from(freq_hz).clamp(10.0, fs * 0.499);
        let w = 2.0 * std::f64::consts::PI * f_eval / fs;
        let cos_w = w.cos();
        let sin_w = w.sin();
        let cos_2w = (2.0 * w).cos();
        let sin_2w = (2.0 * w).sin();

        let mut total_db = if self.preamp_db.is_finite() {
            f64::from(self.preamp_db.clamp(-18.0, 18.0))
        } else {
            0.0
        };

        for band in self.bands.iter().take(32) {
            if !band.enabled
                || !band.gain_db.is_finite()
                || !band.freq_hz.is_finite()
                || !band.q.is_finite()
                || band.gain_db.abs() < 1e-4
            {
                continue;
            }
            let fc = f64::from(band.freq_hz).clamp(20.0, nyquist);
            let q = f64::from(band.q).clamp(0.1, 18.0);
            let w0 = 2.0 * std::f64::consts::PI * fc / fs;
            let omega_s = w0.sin();
            let omega_c = w0.cos();
            let alpha = omega_s / (2.0 * q);
            let a = 10.0_f64.powf(f64::from(band.gain_db.clamp(-18.0, 18.0)) / 40.0);
            let two_sqrt_a_alpha = 2.0 * a.sqrt() * alpha;

            let (b0, b1, b2, a1, a2) = match band.kind {
                EqFilterKind::Peaking => {
                    let a0 = 1.0 + alpha / a;
                    (
                        (1.0 + alpha * a) / a0,
                        (-2.0 * omega_c) / a0,
                        (1.0 - alpha * a) / a0,
                        (-2.0 * omega_c) / a0,
                        (1.0 - alpha / a) / a0,
                    )
                }
                EqFilterKind::LowShelf => {
                    let a0 = (a + 1.0) + (a - 1.0) * omega_c + two_sqrt_a_alpha;
                    (
                        (a * ((a + 1.0) - (a - 1.0) * omega_c + two_sqrt_a_alpha)) / a0,
                        (2.0 * a * ((a - 1.0) - (a + 1.0) * omega_c)) / a0,
                        (a * ((a + 1.0) - (a - 1.0) * omega_c - two_sqrt_a_alpha)) / a0,
                        (-2.0 * ((a - 1.0) + (a + 1.0) * omega_c)) / a0,
                        ((a + 1.0) + (a - 1.0) * omega_c - two_sqrt_a_alpha) / a0,
                    )
                }
                EqFilterKind::HighShelf => {
                    let a0 = (a + 1.0) - (a - 1.0) * omega_c + two_sqrt_a_alpha;
                    (
                        (a * ((a + 1.0) + (a - 1.0) * omega_c + two_sqrt_a_alpha)) / a0,
                        (-2.0 * a * ((a - 1.0) + (a + 1.0) * omega_c)) / a0,
                        (a * ((a + 1.0) + (a - 1.0) * omega_c - two_sqrt_a_alpha)) / a0,
                        (2.0 * ((a - 1.0) - (a + 1.0) * omega_c)) / a0,
                        ((a + 1.0) - (a - 1.0) * omega_c - two_sqrt_a_alpha) / a0,
                    )
                }
            };

            let num_re = b0 + b1 * cos_w + b2 * cos_2w;
            let num_im = -(b1 * sin_w + b2 * sin_2w);
            let den_re = 1.0 + a1 * cos_w + a2 * cos_2w;
            let den_im = -(a1 * sin_w + a2 * sin_2w);
            let mag_sq = (num_re * num_re + num_im * num_im)
                / (den_re * den_re + den_im * den_im).max(1e-18);
            total_db += 10.0 * mag_sq.max(1e-18).log10();
        }

        (total_db as f32).clamp(-18.0, 18.0)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn equalizer_apo_roundtrips_cleanly() {
        let orig = EqConfig::preset("Warm Copper");
        let txt = orig.to_equalizer_apo();
        let parsed = EqConfig::from_equalizer_apo(&txt).expect("parse APO");
        assert_eq!(parsed.bands.len(), 10);
        assert!((parsed.preamp_db - orig.preamp_db).abs() < 0.01);
        assert!((parsed.bands[0].gain_db - 2.2).abs() < 0.01);
    }

    #[test]
    fn all_presets_are_headroom_safe_across_full_spectrum() {
        let min_log = 20.0_f64.log10();
        let max_log = 20_000.0_f64.log10();
        for &name in EQ_PRESET_NAMES {
            let cfg = EqConfig::preset(name);
            assert_eq!(cfg.preset_name, name);
            assert_eq!(cfg.bands.len(), 10);
            for i in 0..200 {
                let frac = i as f64 / 199.0;
                let freq = 10.0_f64.powf(min_log + frac * (max_log - min_log)) as f32;
                let resp = cfg.response_db_at(freq, 48_000);
                assert!(
                    resp <= 0.05,
                    "preset {name} exceeded 0 dBFS headroom at {freq:.1} Hz: {resp:+.2} dB (preamp {:.1} dB)",
                    cfg.preamp_db
                );
            }
        }
    }

    #[test]
    fn psychoacoustic_preset_shapes_and_aliases_match_spec() {
        let bass = EqConfig::preset("Deep Bass");
        assert_eq!(bass.preset_name, "Bass Boost");
        assert!(bass.bands[0].gain_db > 3.5 && bass.bands[1].gain_db > 3.5);
        assert!(
            bass.bands[3].gain_db < -1.0,
            "Bass Boost must carve 250 Hz mud"
        );

        let vocal = EqConfig::preset("Vocal");
        assert_eq!(vocal.preset_name, "Vocal Clarity");
        assert!(
            vocal.bands[0].gain_db < -1.5,
            "Vocal Clarity cuts sub-rumble"
        );
        assert!(
            vocal.bands[3].gain_db < 0.0,
            "Vocal Clarity cuts 250 Hz mud"
        );
        assert!(
            vocal.bands[6].gain_db > 2.0,
            "Vocal Clarity lifts 2 kHz presence"
        );
        assert!(
            vocal.bands[8].gain_db < 0.0,
            "Vocal Clarity tames 8 kHz sibilance"
        );

        let loud = EqConfig::preset("Loudness");
        assert!(loud.bands[0].gain_db > 4.0);
        assert!(
            loud.bands[7].gain_db < 0.0,
            "ISO 226 Loudness should gently dip 4 kHz ear-canal peak sensitivity"
        );
        assert!(loud.bands[9].gain_db > 2.0);

        let harman = EqConfig::preset("Studio Ref");
        assert_eq!(harman.preset_name, "Harman Ref");
    }

    #[test]
    fn response_db_at_flat_is_zero_and_boosted_bands_are_positive() {
        let flat = EqConfig::preset("Flat");
        for &freq in &STANDARD_10_BAND_FREQS {
            assert!(
                flat.response_db_at(freq, 48_000).abs() < 1e-4,
                "expected 0 dB at {freq} Hz"
            );
        }

        let mut boosted = EqConfig::preset("Flat");
        boosted.bands[5].gain_db = 6.0; // 1000 Hz peaking band
        let center_db = boosted.response_db_at(1_000.0, 48_000);
        assert!(
            center_db > 5.9 && center_db <= 6.1,
            "expected ~6 dB at 1 kHz, got {center_db}"
        );
    }
}
