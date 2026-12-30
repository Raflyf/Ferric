use makepad_widgets::*;

live_design! {
    use link::theme::*;
    use link::shaders::*;
    use link::widgets::*;

    pub DrawFerricSlider = {{DrawFerricSlider}} {}
    pub DrawFerricToggle = {{DrawFerricToggle}} {}
    pub DrawFerricWinBtn = {{DrawFerricWinBtn}} {}
    pub DrawFerricPlayBtn = {{DrawFerricPlayBtn}} {}
    pub DrawFerricRepeatBtn = {{DrawFerricRepeatBtn}} {}
    pub DrawFerricVolumeBtn = {{DrawFerricVolumeBtn}} {}
    pub DrawFerricEqGraph = {{DrawFerricEqGraph}} {}
    pub DrawFerricCoverArt = {{DrawFerricCoverArt}} {}
    pub DrawLyricsPill = {{DrawLyricsPill}} {}
    pub DrawLyricsText = {{DrawLyricsText}} {}
    pub DrawAmbientStage = {{DrawAmbientStage}} {}
    pub DrawSeasonalOverlay = {{DrawSeasonalOverlay}} {}
    pub DrawStreakFlame = {{DrawStreakFlame}} {}
    pub DrawRecapStage = {{DrawRecapStage}} {}
    pub DrawRecapChart = {{DrawRecapChart}} {}
    pub DrawColorPicker = {{DrawColorPicker}} {}
    pub DrawGlassStageAurora = {{DrawGlassStageAurora}} {
        texture bg_tex: texture2d
        accent_col: #E86A2C
        tint_col: #080A12
        zone0: #1A1F38
        zone1: #28172F
        zone2: #12243A
        zone3: #1E1832
        canvas_col: #000000
        // stage_flags: x=has_zones, y=adaptive_bg, z=stage_top_frac, w=light_mode
        stage_flags: vec4(0.0, 1.0, 0.048, 0.0)
        // bg_params0: x=has_bg_tex, y=bg_aspect, z=bg_dim, w=bg_blur
        bg_params0: vec4(0.0, 1.7777, 0.42, 0.0)
        // bg_params1: x=bg_scale, y=bg_offset_x, z=bg_offset_y, w=is_solid_mode
        bg_params1: vec4(1.0, 0.0, 0.0, 0.0)

        fn enrich_cover(self, c: vec3) -> vec3 {
            let luma = dot(c, vec3(0.299, 0.587, 0.114));
            let sat = clamp(mix(vec3(luma, luma, luma), c, 1.48), 0.0, 1.0);
            let peak = max(sat.x, max(sat.y, sat.z));
            let lift = clamp(0.62 / max(peak, 0.18), 0.72, 1.85);
            return clamp(sat * lift, 0.0, 1.0);
        }

        fn sample_photo(self, uv: vec2) -> vec3 {
            let c_uv = clamp(uv, vec2(0.002, 0.002), vec2(0.998, 0.998));
            return sample2d(self.bg_tex, c_uv).xyz;
        }

        fn pixel(self) -> vec4 {
            let has_zones = self.stage_flags.x;
            let adaptive_bg = self.stage_flags.y;
            let stage_top_frac = self.stage_flags.z;
            let light_mode = self.stage_flags.w;
            let has_bg_tex = self.bg_params0.x;
            let bg_aspect = self.bg_params0.y;
            let bg_dim = self.bg_params0.z;
            let bg_blur = self.bg_params0.w;
            let bg_scale = self.bg_params1.x;
            let bg_offset_x = self.bg_params1.y;
            let bg_offset_y = self.bg_params1.z;
            let is_solid_mode = self.bg_params1.w;

            let wuv = vec2(self.pos.x, mix(stage_top_frac, 1.0, self.pos.y));
            if (has_bg_tex > 0.5) {
                let win_h = max(self.rect_size.y / max(1.0 - stage_top_frac, 0.5), 1.0);
                let win_aspect = max(self.rect_size.x, 1.0) / win_h;
                let zoom = clamp(bg_scale, 0.5, 3.0);
                let mut cover_sx = 1.0;
                let mut cover_sy = 1.0;
                if (win_aspect > bg_aspect) {
                    cover_sy = bg_aspect / max(win_aspect, 0.01);
                } else {
                    cover_sx = win_aspect / max(bg_aspect, 0.01);
                }
                let sx = cover_sx / zoom;
                let sy = cover_sy / zoom;
                let max_pan_u = abs(0.5 - 0.5 * sx);
                let max_pan_v = abs(0.5 - 0.5 * sy);
                let tex_uv = (wuv - vec2(0.5, 0.5)) * vec2(sx, sy)
                    + vec2(0.5, 0.5)
                    - vec2(
                        clamp(bg_offset_x, -1.0, 1.0) * max_pan_u,
                        clamp(bg_offset_y, -1.0, 1.0) * max_pan_v
                    );
                let mut photo = self.sample_photo(tex_uv);
                if (tex_uv.x < 0.0 || tex_uv.x > 1.0 || tex_uv.y < 0.0 || tex_uv.y > 1.0) {
                    // Soft blurred ambient fill when zoomed out (<1.0x) so full photo stays visible with zero harsh black bars
                    let bg_uv = (wuv - vec2(0.5, 0.5)) * vec2(cover_sx, cover_sy) + vec2(0.5, 0.5);
                    let r_amb = 0.022;
                    let r_diag = r_amb * 0.7071;
                    photo = (self.sample_photo(bg_uv) * 0.24
                        + (self.sample_photo(bg_uv + vec2(r_amb, 0.0)) + self.sample_photo(bg_uv - vec2(r_amb, 0.0))) * 0.11
                        + (self.sample_photo(bg_uv + vec2(0.0, r_amb)) + self.sample_photo(bg_uv - vec2(0.0, r_amb))) * 0.11
                        + (self.sample_photo(bg_uv + vec2(r_diag, r_diag)) + self.sample_photo(bg_uv + vec2(-r_diag, r_diag))) * 0.08
                        + (self.sample_photo(bg_uv + vec2(r_diag, -r_diag)) + self.sample_photo(bg_uv + vec2(-r_diag, -r_diag))) * 0.08) * 0.72;
                } else if (bg_blur > 0.01) {
                    let r1 = bg_blur * 0.014;
                    let r2 = r1 * 0.7071;
                    photo = photo * 0.24
                        + (self.sample_photo(tex_uv + vec2(r1, 0.0)) + self.sample_photo(tex_uv - vec2(r1, 0.0))) * 0.11
                        + (self.sample_photo(tex_uv + vec2(0.0, r1)) + self.sample_photo(tex_uv - vec2(0.0, r1))) * 0.11
                        + (self.sample_photo(tex_uv + vec2(r2, r2)) + self.sample_photo(tex_uv + vec2(-r2, r2))) * 0.08
                        + (self.sample_photo(tex_uv + vec2(r2, -r2)) + self.sample_photo(tex_uv + vec2(-r2, -r2))) * 0.08;
                }
                let scrim = mix(vec3(0.016, 0.018, 0.026), vec3(0.955, 0.948, 0.938), light_mode);
                let dim_a = clamp(bg_dim, 0.0, 0.85);
                let rgb = clamp(mix(photo, scrim, dim_a), 0.0, 1.0);
                return vec4(rgb, 1.0);
            }

            if (is_solid_mode > 0.5) {
                return vec4(0.0, 0.0, 0.0, 0.0);
            }

            let acc = self.enrich_cover(self.accent_col.xyz);
            let idle1 = mix(vec3(0.29, 0.125, 0.075), acc * 0.55, 0.40);
            let idle2 = vec3(0.102, 0.125, 0.255);
            let idle3 = vec3(0.165, 0.092, 0.215);
            let c1 = mix(idle1, self.zone0.xyz, has_zones);
            let c2 = mix(idle2, self.zone1.xyz, has_zones);
            let c3 = mix(idle3, mix(self.zone2.xyz, self.zone3.xyz, 0.5), has_zones);

            let d1 = length((wuv - vec2(0.26, 0.18)) * vec2(0.96, 1.18));
            let d2 = length((wuv - vec2(0.80, 0.54)) * vec2(0.96, 1.14));
            let d3 = length((wuv - vec2(0.42, 0.86)) * vec2(0.96, 1.12));

            let a1 = exp(-d1 * d1 * 2.85) * 0.36 * adaptive_bg;
            let a2 = exp(-d2 * d2 * 2.65) * 0.30 * adaptive_bg;
            let a3 = exp(-d3 * d3 * 2.80) * 0.24 * adaptive_bg;

            let mut dark_rgb = vec3(0.018, 0.020, 0.030);
            dark_rgb = mix(dark_rgb, c1, clamp(a1, 0.0, 0.48));
            dark_rgb = mix(dark_rgb, c2, clamp(a2, 0.0, 0.42));
            dark_rgb = mix(dark_rgb, c3, clamp(a3, 0.0, 0.34));

            let mut light_rgb = vec3(0.952, 0.946, 0.936);
            light_rgb = mix(light_rgb, mix(vec3(1.0, 1.0, 1.0), c1, 0.45), clamp(a1 * 0.45, 0.0, 0.24));
            light_rgb = mix(light_rgb, mix(vec3(1.0, 1.0, 1.0), c2, 0.42), clamp(a2 * 0.42, 0.0, 0.20));

            let mut rgb = mix(dark_rgb, light_rgb, light_mode);
            let px_seed = dot(floor(self.pos * self.rect_size), vec2(12.9898, 78.233));
            let raw_h = sin(px_seed) * 43758.5453;
            let dither = (raw_h - floor(raw_h) - 0.5) * (1.5 / 255.0);
            rgb = clamp(rgb + vec3(dither, dither, dither), 0.0, 1.0);
            return vec4(rgb, 1.0);
        }
    }
    pub DrawBgPreview = {{DrawBgPreview}} {
        texture bg_tex: texture2d
        // params0: x=has_bg_tex, y=bg_aspect, z=bg_dim, w=bg_blur
        params0: vec4(0.0, 1.7777, 0.42, 0.0)
        // params1: x=bg_scale, y=bg_offset_x, z=bg_offset_y, w=light_mode
        params1: vec4(1.0, 0.0, 0.0, 0.0)
        border_col: #383D52

        fn sample_photo(self, uv: vec2) -> vec3 {
            let c_uv = clamp(uv, vec2(0.002, 0.002), vec2(0.998, 0.998));
            return sample2d(self.bg_tex, c_uv).xyz;
        }

        fn pixel(self) -> vec4 {
            let sz = max(self.rect_size, vec2(2.0, 2.0));
            let p = self.pos * sz;
            let sdf = Sdf2d::viewport(p);
            sdf.box(0.75, 0.75, sz.x - 1.5, sz.y - 1.5, 10.0);

            let has_tex = self.params0.x;
            let bg_aspect = self.params0.y;
            let bg_dim = self.params0.z;
            let bg_blur = self.params0.w;
            let zoom = clamp(self.params1.x, 0.5, 3.0);
            let off_x = clamp(self.params1.y, -1.0, 1.0);
            let off_y = clamp(self.params1.z, -1.0, 1.0);
            let light_mode = self.params1.w;

            let mut rgb = mix(vec3(0.06, 0.07, 0.10), vec3(0.90, 0.88, 0.84), light_mode);
            if (has_tex > 0.5) {
                let box_aspect = sz.x / max(sz.y, 1.0);
                let mut cover_sx = 1.0;
                let mut cover_sy = 1.0;
                if (box_aspect > bg_aspect) {
                    cover_sy = bg_aspect / max(box_aspect, 0.01);
                } else {
                    cover_sx = box_aspect / max(bg_aspect, 0.01);
                }
                let sx = cover_sx / zoom;
                let sy = cover_sy / zoom;
                let max_pan_u = abs(0.5 - 0.5 * sx);
                let max_pan_v = abs(0.5 - 0.5 * sy);
                let tex_uv = (self.pos - vec2(0.5, 0.5)) * vec2(sx, sy)
                    + vec2(0.5, 0.5)
                    - vec2(off_x * max_pan_u, off_y * max_pan_v);
                let mut photo = self.sample_photo(tex_uv);
                if (tex_uv.x < 0.0 || tex_uv.x > 1.0 || tex_uv.y < 0.0 || tex_uv.y > 1.0) {
                    let bg_uv = (self.pos - vec2(0.5, 0.5)) * vec2(cover_sx, cover_sy) + vec2(0.5, 0.5);
                    let r_amb = 0.025;
                    let r_d = r_amb * 0.7071;
                    photo = (self.sample_photo(bg_uv) * 0.24
                        + (self.sample_photo(bg_uv + vec2(r_amb, 0.0)) + self.sample_photo(bg_uv - vec2(r_amb, 0.0))) * 0.11
                        + (self.sample_photo(bg_uv + vec2(0.0, r_amb)) + self.sample_photo(bg_uv - vec2(0.0, r_amb))) * 0.11
                        + (self.sample_photo(bg_uv + vec2(r_d, r_d)) + self.sample_photo(bg_uv + vec2(-r_d, r_d))) * 0.08
                        + (self.sample_photo(bg_uv + vec2(r_d, -r_d)) + self.sample_photo(bg_uv + vec2(-r_d, -r_d))) * 0.08) * 0.72;
                } else if (bg_blur > 0.01) {
                    let r1 = bg_blur * 0.018;
                    let r2 = r1 * 0.7071;
                    photo = photo * 0.24
                        + (self.sample_photo(tex_uv + vec2(r1, 0.0)) + self.sample_photo(tex_uv - vec2(r1, 0.0))) * 0.11
                        + (self.sample_photo(tex_uv + vec2(0.0, r1)) + self.sample_photo(tex_uv - vec2(0.0, r1))) * 0.11
                        + (self.sample_photo(tex_uv + vec2(r2, r2)) + self.sample_photo(tex_uv + vec2(-r2, r2))) * 0.08
                        + (self.sample_photo(tex_uv + vec2(r2, -r2)) + self.sample_photo(tex_uv + vec2(-r2, -r2))) * 0.08;
                }
                let scrim = mix(vec3(0.016, 0.018, 0.026), vec3(0.955, 0.948, 0.938), light_mode);
                rgb = clamp(mix(photo, scrim, clamp(bg_dim, 0.0, 0.85)), 0.0, 1.0);
            }
            sdf.fill_keep(vec4(rgb, 1.0));
            sdf.stroke(vec4(1.0, 1.0, 1.0, mix(0.28, 0.18, light_mode)), 1.0);
            return sdf.result;
        }
    }
    pub FerricBgPreview = {{FerricBgPreview}} {
        width: 224,
        height: 126,
    }
    pub DrawGlassStageBlur = {{DrawGlassStageBlur}} {}
    pub DrawGlassStageBlit = {{DrawGlassStageBlit}} {}
    pub DrawLiquidGlass = {{DrawLiquidGlass}} {}
    pub FerricCustomBackdrop = {{FerricCustomBackdrop}} {
        width: Fill,
        height: Fill,
        draw_bg: {
            stage_flags: vec4(0.0, 1.0, 0.0, 0.0),
            bg_params1: vec4(1.0, 0.0, 0.0, 1.0),
        }
        draw_blur_h: {
            texture src_tex: texture2d
            tex_step: vec2(0.001, 0.0)
            fn tap(self, uv: vec2) -> vec4 {
                return sample2d_rt(self.src_tex, clamp(uv, vec2(0.002, 0.002), vec2(0.998, 0.998)));
            }
            fn pixel(self) -> vec4 {
                let s = self.tex_step;
                let uv = self.pos;
                let mut acc = self.tap(uv) * 0.1746;
                acc = acc + (self.tap(uv + s * 1.1) + self.tap(uv - s * 1.1)) * 0.1578;
                acc = acc + (self.tap(uv + s * 2.3) + self.tap(uv - s * 2.3)) * 0.1211;
                acc = acc + (self.tap(uv + s * 3.6) + self.tap(uv - s * 3.6)) * 0.0775;
                acc = acc + (self.tap(uv + s * 5.0) + self.tap(uv - s * 5.0)) * 0.0407;
                acc = acc + (self.tap(uv + s * 6.5) + self.tap(uv - s * 6.5)) * 0.0156;
                return acc;
            }
        }
        draw_blur_v: {
            texture src_tex: texture2d
            tex_step: vec2(0.0, 0.001)
            fn tap(self, uv: vec2) -> vec4 {
                return sample2d_rt(self.src_tex, clamp(uv, vec2(0.002, 0.002), vec2(0.998, 0.998)));
            }
            fn pixel(self) -> vec4 {
                let s = self.tex_step;
                let uv = self.pos;
                let mut acc = self.tap(uv) * 0.1746;
                acc = acc + (self.tap(uv + s * 1.1) + self.tap(uv - s * 1.1)) * 0.1578;
                acc = acc + (self.tap(uv + s * 2.3) + self.tap(uv - s * 2.3)) * 0.1211;
                acc = acc + (self.tap(uv + s * 3.6) + self.tap(uv - s * 3.6)) * 0.0775;
                acc = acc + (self.tap(uv + s * 5.0) + self.tap(uv - s * 5.0)) * 0.0407;
                acc = acc + (self.tap(uv + s * 6.5) + self.tap(uv - s * 6.5)) * 0.0156;
                return acc;
            }
        }
        draw_blit: {
            texture backdrop: texture2d
            fn pixel(self) -> vec4 {
                return sample2d_rt(self.backdrop, self.pos);
            }
        }
    }

    pub FerricRecapStage = {{FerricRecapStage}} {
        width: Fill,
        height: Fill,
        draw_bg: {
            texture cover_tex: texture2d
            bg_top: #07080F
            bg_bot: #1E3A8A
            pop_col: #4F46E5
            sec_col: #D97706
            ink_col: #FBBF24
            light_mode: 0.0
            slide_id: 0.0
            phase: 0.0
            audio_level: 0.2
            story_prog: 0.0
            confetti_t: 0.0
            wipe_t: 0.0
            has_cover: 0.0
            cover_aspect: 1.0
            cursor_x: 0.5
            cursor_y: 0.5
            cursor_active: 0.0
            hover_seg: -1.0

            fn h21(self, p: vec2) -> float {
                let q = fract(p * vec2(123.34, 456.21));
                let r = q + dot(q, q + 45.32);
                return fract(r.x * r.y);
            }

            fn sample_cover_blur(self, uv: vec2, aspect: float) -> vec3 {
                let mut cuv = uv;
                if (self.cover_aspect > aspect) {
                    let s = aspect / max(self.cover_aspect, 0.01);
                    cuv.x = (cuv.x - 0.5) * s + 0.5;
                } else {
                    let s = max(self.cover_aspect, 0.01) / max(aspect, 0.01);
                    cuv.y = (cuv.y - 0.5) * s + 0.5;
                }
                let o1 = 0.042;
                let o2 = 0.088;
                let mut acc = sample2d(self.cover_tex, clamp(cuv, vec2(0.01, 0.01), vec2(0.99, 0.99))).xyz * 0.24;
                acc += sample2d(self.cover_tex, clamp(cuv + vec2(o1, 0.0), vec2(0.01, 0.01), vec2(0.99, 0.99))).xyz * 0.11;
                acc += sample2d(self.cover_tex, clamp(cuv - vec2(o1, 0.0), vec2(0.01, 0.01), vec2(0.99, 0.99))).xyz * 0.11;
                acc += sample2d(self.cover_tex, clamp(cuv + vec2(0.0, o1), vec2(0.01, 0.01), vec2(0.99, 0.99))).xyz * 0.11;
                acc += sample2d(self.cover_tex, clamp(cuv - vec2(0.0, o1), vec2(0.01, 0.01), vec2(0.99, 0.99))).xyz * 0.11;
                acc += sample2d(self.cover_tex, clamp(cuv + vec2(o2, o2), vec2(0.01, 0.01), vec2(0.99, 0.99))).xyz * 0.08;
                acc += sample2d(self.cover_tex, clamp(cuv + vec2(-o2, o2), vec2(0.01, 0.01), vec2(0.99, 0.99))).xyz * 0.08;
                acc += sample2d(self.cover_tex, clamp(cuv + vec2(o2, -o2), vec2(0.01, 0.01), vec2(0.99, 0.99))).xyz * 0.08;
                acc += sample2d(self.cover_tex, clamp(cuv + vec2(-o2, -o2), vec2(0.01, 0.01), vec2(0.99, 0.99))).xyz * 0.08;
                return acc;
            }

            fn pixel(self) -> vec4 {
                let p_px = self.pos * self.rect_size;
                let uv = self.pos;
                let w = max(self.rect_size.x, 1.0);
                let h = max(self.rect_size.y, 1.0);
                let aspect = w / h;
                let t = self.phase * 0.56;
                let beat = clamp(self.audio_level, 0.0, 1.0);
                let s = self.slide_id * 0.92;

                // Two-stage expressive liquid silk domain warp (smooth flowing ribbon physics)
                let p = (uv - 0.5) * vec2(aspect, 1.0);
                let cur_p = (vec2(self.cursor_x, self.cursor_y) - 0.5) * vec2(aspect, 1.0);
                let cur_d = length(p - cur_p);
                let cur_pull = exp(-cur_d * cur_d * 4.5) * 0.11 * self.cursor_active;

                let q = vec2(
                    sin(p.y * 2.5 + t * 1.10 + s) * 0.28 + cos(p.x * 2.0 - t * 0.84) * 0.18,
                    cos(p.x * 2.4 - t * 0.92 + s) * 0.28 + sin(p.y * 2.1 + t * 0.76) * 0.18
                ) + (p - cur_p) * cur_pull;
                let r = vec2(
                    sin((p.y + q.y) * 3.2 - t * 0.80) * 0.16,
                    cos((p.x + q.x) * 3.0 + t * 0.72) * 0.16
                );
                let wp = p + q + r;

                // Four atmospheric studio light ribbons (vibrant, deep, living movement)
                let c0 = vec2(0.36 * aspect + sin(t * 0.74 + s) * 0.22, -0.22 + cos(t * 0.60) * 0.18);
                let c1 = vec2(-0.34 * aspect + cos(t * 0.66 - s) * 0.22, 0.26 + sin(t * 0.70) * 0.18);
                let c2 = vec2(0.08 + sin(t * 0.52 + 1.4) * 0.28, 0.02 + cos(t * 0.58) * 0.22);

                let d0 = length(wp - c0);
                let d1 = length(wp - c1);
                let d2 = length(wp - c2);

                let w0 = exp(-d0 * d0 * (1.85 - beat * 0.38));
                let w1 = exp(-d1 * d1 * 2.05);
                let w2 = exp(-d2 * d2 * 2.55);

                // Sculpted anisotropic satin silk folds + dual-harmonic caustic ribbons
                let fold_a = clamp(0.5 + 0.5 * sin(wp.x * 4.0 + wp.y * 3.0 - t * 1.45), 0.0, 1.0);
                let fa2 = fold_a * fold_a;
                let fold_b = clamp(0.5 + 0.5 * sin(wp.x * 2.6 - wp.y * 4.4 + t * 1.05 + s), 0.0, 1.0);
                let fb2 = fold_b * fold_b;
                let caustic = (fa2 * fa2 * fold_a * 0.68 + fb2 * fb2 * 0.32)
                    * (0.20 + beat * 0.15)
                    * smoothstep(1.45, 0.12, length(p));

                let mut col = self.bg_top.xyz;
                col += self.pop_col.xyz * (w0 * (0.72 + beat * 0.24));
                col += self.bg_bot.xyz * (w1 * 0.62);
                col += self.sec_col.xyz * (w2 * (0.44 + beat * 0.16));
                col += mix(self.pop_col.xyz, self.ink_col.xyz, uv.y * 0.6 + 0.2) * caustic;

                // Subtle slow-drifting studio bokeh aura for cinema depth
                let b0 = vec2(-0.28 * aspect + sin(t * 0.34 + s) * 0.14, -0.20 + cos(t * 0.28) * 0.12);
                let b1 = vec2(0.30 * aspect + cos(t * 0.30 - s) * 0.16, 0.18 + sin(t * 0.36) * 0.12);
                let bokeh0 = exp(-length(p - b0) * length(p - b0) * 6.5) * (0.11 + beat * 0.06);
                let bokeh1 = exp(-length(p - b1) * length(p - b1) * 7.2) * (0.09 + beat * 0.05);
                col += self.ink_col.xyz * bokeh0 + self.sec_col.xyz * bokeh1;

                // Real blurred album-art atmospheric wash grounded behind the silk
                if (self.has_cover > 0.5) {
                    let cover_blur = self.sample_cover_blur(uv, aspect);
                    let cover_luma = dot(cover_blur, vec3(0.299, 0.587, 0.114));
                    let cover_sat = mix(vec3(cover_luma, cover_luma, cover_luma), cover_blur, 1.32);
                    let cover_mask = smoothstep(1.36, 0.08, length(p - vec2(0.14 * aspect, 0.0)));
                    col = mix(col, cover_sat * 0.72 + self.bg_top.xyz * 0.20, 0.34 * cover_mask);
                }

                // Soft cursor-tracked studio spotlight catching the silk folds
                let spot = exp(-cur_d * cur_d * 5.2) * (0.14 + caustic * 0.35) * self.cursor_active;
                col += mix(self.ink_col.xyz, vec3(1.0, 1.0, 1.0), 0.45) * spot;

                // Chapter-transition diagonal luminous aurora veil sweep
                if (self.wipe_t > 0.005) {
                    let wt = clamp(self.wipe_t, 0.0, 1.0);
                    let sweep_pos = (1.0 - wt) * 1.9 - 0.45;
                    let diag = uv.x * 0.78 + uv.y * 0.22;
                    let band = exp(-(diag - sweep_pos) * (diag - sweep_pos) * 26.0) * wt;
                    col += mix(self.ink_col.xyz, vec3(1.0, 1.0, 1.0), 0.40) * (band * 0.34);
                }

                // Balanced cinema vignette preserving luminous mid-stage glow
                let vig = clamp(1.0 - dot(p, p) * 0.28, 0.58, 1.0);
                col *= vig;

                // Fine organic film grain (eliminates 8-bit banding)
                let grain = (self.h21(floor(p_px) + vec2(fract(self.phase * 0.09), 1.3)) - 0.5) * 0.022;
                col = clamp(col + vec3(grain, grain, grain), 0.0, 1.0);

                // Top 10-segment interactive story progress track (clickable & hover-illuminated)
                let bar_y0 = 12.0;
                let bar_h = 3.0;
                if (p_px.y >= bar_y0 - 2.0 && p_px.y <= bar_y0 + bar_h + 2.0 && p_px.x >= 28.0 && p_px.x <= w - 28.0) {
                    let bar_span = max(w - 56.0, 1.0);
                    let seg_f = ((p_px.x - 28.0) / bar_span) * 10.0;
                    let seg_i = floor(seg_f);
                    let seg_u = fract(seg_f);
                    let is_hov = step(abs(seg_i - self.hover_seg), 0.4);
                    let top_e = bar_y0 - is_hov * 1.0;
                    let bot_e = bar_y0 + bar_h + is_hov * 1.0;
                    if (p_px.y >= top_e && p_px.y <= bot_e && seg_u > 0.05 && seg_u < 0.95) {
                        let fill_u = (seg_u - 0.05) / 0.90;
                        if (seg_i < self.slide_id - 0.1) {
                            let c = mix(vec3(0.95, 0.97, 1.0), self.ink_col.xyz, is_hov * 0.6);
                            col = mix(col, c, 0.88 + is_hov * 0.12);
                        } else if (abs(seg_i - self.slide_id) < 0.5) {
                            let cur_fill = clamp(self.story_prog, 0.06, 1.0);
                            if (fill_u <= cur_fill) {
                                col = mix(col, self.ink_col.xyz, 0.96);
                            } else {
                                col = mix(col, vec3(1.0, 1.0, 1.0), 0.22 + is_hov * 0.20);
                            }
                        } else {
                            col = mix(col, vec3(1.0, 1.0, 1.0), 0.18 + is_hov * 0.34);
                        }
                    }
                }

                return vec4(clamp(col, 0.0, 1.0), 1.0);
            }
        }
    }

    pub FerricRecapChart = {{FerricRecapChart}} {
        width: Fill,
        height: 224,
        draw_bg: {
            mode: 0.0
            reveal: 1.0
            peak_idx: -1.0
            hover_idx: -1.0
            light_mode: 0.0
            phase: 0.0
            pop_col: #FBBF24
            sec_col: #818CF8
            ink_col: #F8FAFC
            v0: vec4(0.0, 0.0, 0.0, 0.0)
            v1: vec4(0.0, 0.0, 0.0, 0.0)
            v2: vec4(0.0, 0.0, 0.0, 0.0)
            v3: vec4(0.0, 0.0, 0.0, 0.0)
            v4: vec4(0.0, 0.0, 0.0, 0.0)
            v5: vec4(0.0, 0.0, 0.0, 0.0)

            fn sample_v(self, idx: float) -> float {
                if (idx < 0.5) { return self.v0.x; }
                if (idx < 1.5) { return self.v0.y; }
                if (idx < 2.5) { return self.v0.z; }
                if (idx < 3.5) { return self.v0.w; }
                if (idx < 4.5) { return self.v1.x; }
                if (idx < 5.5) { return self.v1.y; }
                if (idx < 6.5) { return self.v1.z; }
                if (idx < 7.5) { return self.v1.w; }
                if (idx < 8.5) { return self.v2.x; }
                if (idx < 9.5) { return self.v2.y; }
                if (idx < 10.5) { return self.v2.z; }
                if (idx < 11.5) { return self.v2.w; }
                if (idx < 12.5) { return self.v3.x; }
                if (idx < 13.5) { return self.v3.y; }
                if (idx < 14.5) { return self.v3.z; }
                if (idx < 15.5) { return self.v3.w; }
                if (idx < 16.5) { return self.v4.x; }
                if (idx < 17.5) { return self.v4.y; }
                if (idx < 18.5) { return self.v4.z; }
                if (idx < 19.5) { return self.v4.w; }
                if (idx < 20.5) { return self.v5.x; }
                if (idx < 21.5) { return self.v5.y; }
                if (idx < 22.5) { return self.v5.z; }
                return self.v5.w;
            }

            fn lane_color(self, idx: float) -> vec3 {
                if (idx < 0.5) { return self.pop_col.xyz; }
                if (idx < 1.5) { return self.sec_col.xyz; }
                if (idx < 2.5) { return vec3(0.565, 0.643, 0.988); }
                if (idx < 3.5) { return vec3(0.984, 0.525, 0.620); }
                return vec3(0.320, 0.855, 0.680);
            }

            fn pixel(self) -> vec4 {
                if (self.mode < 0.5) {
                    return vec4(0.0, 0.0, 0.0, 0.0);
                }
                let p = self.pos * self.rect_size;
                let w = max(self.rect_size.x, 1.0);
                let h = max(self.rect_size.y, 1.0);
                let rev = clamp(self.reveal, 0.02, 1.0);
                let mut res = vec4(0.0, 0.0, 0.0, 0.0);
                // Modes 1 & 2 get a whisper-subtle frosted backing; Modes 3 (Polar Clock) & 4 (Spectrum Capsule) float borderless on the silk!
                if (self.mode < 2.5) {
                    let sdf = Sdf2d::viewport(p);
                    let card_r = min(10.0, min(w - 1.0, h - 1.0) * 0.24);
                    sdf.box(0.5, 0.5, w - 1.0, h - 1.0, card_r);
                    let top_sheen = (1.0 - self.pos.y) * 0.035;
                    sdf.fill_keep(vec4(0.035, 0.045, 0.080, 0.24) + vec4(1.0, 1.0, 1.0, 1.0) * top_sheen);
                    let rim_a = mix(0.16, 0.05, self.pos.y);
                    sdf.stroke(vec4(1.0, 1.0, 1.0, rim_a), 1.0);
                    res = sdf.result;
                }

                let pad_x = 18.0;
                let pad_y = 16.0;
                let iw = max(w - pad_x * 2.0, 1.0);
                let ih = max(h - pad_y * 2.0, 1.0);
                let lx = (p.x - pad_x) / iw;
                let ly = (p.y - pad_y) / ih;
                if (self.mode < 2.5 && (lx < 0.0 || lx > 1.0 || ly < 0.0 || ly > 1.0)) {
                    return res;
                }

                if (self.mode < 1.5) {
                    // Mode 1: 12-Month Interactive Rounded Pill Bars (zero-play months render as clean subtle flat ticks!)
                    let idx = floor(lx * 12.0);
                    let cell_w = iw / 12.0;
                    let bar_x = pad_x + idx * cell_w + cell_w * 0.20;
                    let bar_w = max(cell_w * 0.60, 6.0);
                    let is_peak = step(abs(idx - self.peak_idx), 0.4);
                    let is_hov = step(abs(idx - self.hover_idx), 0.4);
                    let st_raw = clamp((rev * 1.45) - idx * 0.04, 0.0, 1.0);
                    let st_inv = 1.0 - st_raw;
                    let st_ease = 1.0 - st_inv * st_inv * st_inv;
                    let raw_val = self.sample_v(idx);

                    // Subtle baseline rule
                    let base_line = smoothstep(1.2, 0.2, abs(p.y - (pad_y + ih)));
                    res = vec4(mix(res.xyz, vec3(1.0, 1.0, 1.0), base_line * 0.14), max(res.w, 0.35));

                    if (raw_val < 0.015) {
                        // Zero-play month: crisp flat 3px baseline indicator (true premultiplied-over!)
                        let tick_h = 3.0;
                        let tick_y = pad_y + ih - tick_h;
                        let tsdf = Sdf2d::viewport(p);
                        tsdf.box(bar_x, tick_y, bar_w, tick_h, min(bar_w, tick_h) * 0.24);
                        let tick_a = 0.28 + is_hov * 0.42;
                        tsdf.fill(vec4(1.0, 1.0, 1.0, tick_a));
                        if (tsdf.result.w > 0.005) {
                            res = vec4(
                                res.xyz * (1.0 - tsdf.result.w) + tsdf.result.xyz,
                                clamp(res.w + tsdf.result.w * (1.0 - res.w), 0.0, 1.0)
                            );
                        }
                    } else {
                        let val = clamp(raw_val, 0.08, 1.0) * st_ease;
                        let bar_h = max(val * ih, 8.0);
                        let bar_y = pad_y + ih - bar_h;
                        let bsdf = Sdf2d::viewport(p);
                        let bar_r = min(min(bar_w, bar_h) * 0.24, 3.6);
                        bsdf.box(bar_x, bar_y, bar_w, bar_h, bar_r);
                        let grad_t = clamp((p.y - bar_y) / max(bar_h, 1.0), 0.0, 1.0);
                        let base_bar_c = mix(self.sec_col.xyz, vec3(0.55, 0.62, 0.80), grad_t * 0.55);
                        let hi_bar_c = mix(vec3(1.0, 1.0, 1.0), self.pop_col.xyz, 0.62 + grad_t * 0.38);
                        let emph = max(is_peak, is_hov);
                        let col_b = mix(base_bar_c, hi_bar_c, emph);
                        let alpha_b = mix(0.62, 0.98, emph);
                        bsdf.fill(vec4(col_b, alpha_b));
                        if (bsdf.result.w > 0.01) {
                            res = vec4(mix(res.xyz, bsdf.result.xyz, bsdf.result.w), max(res.w, bsdf.result.w));
                        }
                        if (emph > 0.5) {
                            let cx_b = bar_x + bar_w * 0.5;
                            let cy_b = bar_y + bar_h * 0.35;
                            let hd = length((p - vec2(cx_b, cy_b)) / vec2(max(bar_w, 12.0), max(bar_h * 0.6, 20.0)));
                            let halo = exp(-hd * hd * 1.8) * (0.16 + is_hov * 0.14);
                            res = vec4(clamp(res.xyz + self.pop_col.xyz * halo, 0.0, 1.0), max(res.w, halo));
                        }
                    }
                } else if (self.mode < 2.5) {
                    // Mode 2: 5-Lane Rounded Studio Artist Evolution Race Bars
                    let idx = floor(ly * 5.0);
                    let lane_h = ih / 5.0;
                    let bar_y = pad_y + idx * lane_h + lane_h * 0.22;
                    let bar_h = max(lane_h * 0.56, 10.0);
                    let is_hov = step(abs(idx - self.hover_idx), 0.4);
                    let is_lead = step(idx, 0.5);
                    let val = clamp(self.sample_v(idx), 0.06, 1.0) * rev;
                    let bar_w = max(val * iw, bar_h);

                    let tsdf = Sdf2d::viewport(p);
                    tsdf.box(pad_x, bar_y, iw, bar_h, min(iw, bar_h) * 0.245);
                    tsdf.fill(vec4(1.0, 1.0, 1.0, 0.06 + is_hov * 0.06));
                    if (tsdf.result.w > 0.01) {
                        res = vec4(mix(res.xyz, tsdf.result.xyz, tsdf.result.w), max(res.w, tsdf.result.w));
                    }

                    let bsdf = Sdf2d::viewport(p);
                    bsdf.box(pad_x, bar_y, bar_w, bar_h, min(bar_w, bar_h) * 0.245);
                    let lc = self.lane_color(idx);
                    let gx = clamp((p.x - pad_x) / max(bar_w, 1.0), 0.0, 1.0);
                    let bar_rgb = mix(lc * 0.72, mix(lc, vec3(1.0, 1.0, 1.0), 0.22 + is_hov * 0.18), gx);
                    bsdf.fill_keep(vec4(bar_rgb, 0.94));
                    if (is_lead > 0.5 || is_hov > 0.5) {
                        bsdf.stroke(vec4(1.0, 1.0, 1.0, 0.34), 1.0);
                    }
                    if (bsdf.result.w > 0.01) {
                        res = vec4(mix(res.xyz, bsdf.result.xyz, bsdf.result.w), max(res.w, bsdf.result.w));
                    }
                } else if (self.mode < 3.5) {
                    // Mode 3: Floating Borderless 24-Hour Polar Sound Wave Clock (strict premultiplied alpha, zero square edge!)
                    let center = vec2(w * 0.5, h * 0.5);
                    let half_min = min(w, h) * 0.5;
                    let rad_max = min(w, h) * 0.405;
                    let inner_r = rad_max * 0.34;
                    let mid_r = (inner_r + rad_max) * 0.5;
                    let rel = p - center;
                    let dist = length(rel);

                    let edge_fade = 1.0 - smoothstep(rad_max * 0.76, half_min * 0.94, dist);
                    let well = exp(-(dist * dist) / max(rad_max * rad_max * 0.72, 1.0)) * 0.28 * edge_fade;
                    let mut out_rgb = vec3(0.02, 0.03, 0.06) * well;
                    let mut out_a = well;

                    let ring_in = 1.0 - smoothstep(0.3, 1.4, abs(dist - inner_r));
                    let ring_mid = 1.0 - smoothstep(0.3, 1.2, abs(dist - mid_r));
                    let ring_out = 1.0 - smoothstep(0.3, 1.5, abs(dist - rad_max));
                    let ring_a = clamp(ring_in * 0.30 + ring_mid * 0.11 + ring_out * 0.20, 0.0, 1.0);
                    out_rgb = out_rgb * (1.0 - ring_a) + vec3(1.0, 1.0, 1.0) * ring_a;
                    out_a = out_a + ring_a * (1.0 - out_a);

                    let mut deg = atan(rel.y, rel.x + 0.0001) * 57.29578 + 90.0;
                    if (deg < 0.0) { deg += 360.0; }
                    let hf = deg / 15.0;
                    let h0_raw = floor(hf);
                    let h0 = h0_raw - floor(h0_raw / 24.0) * 24.0;
                    let h1_raw = h0 + 1.0;
                    let h1 = h1_raw - floor(h1_raw / 24.0) * 24.0;
                    let ft = fract(hf);
                    let sm = ft * ft * (3.0 - 2.0 * ft);
                    let rev_inv = 1.0 - rev;
                    let rev_ease = 1.0 - rev_inv * rev_inv * rev_inv;
                    let val = mix(self.sample_v(h0), self.sample_v(h1), sm) * rev_ease;
                    let wave_r = inner_r + 4.0 + (rad_max - inner_r - 6.0) * clamp(val, 0.06, 1.0);

                    // 24 radial perimeter tick marks (cardinals brighter)
                    let tick_ang = abs(fract(hf + 0.5) - 0.5);
                    let h_round_raw = floor(hf + 0.5);
                    let h_round = h_round_raw - floor(h_round_raw / 24.0) * 24.0;
                    let is_cardinal = step(abs(h_round - floor(h_round / 6.0) * 6.0), 0.1);
                    if (dist >= rad_max - 4.0 - is_cardinal * 3.0 && dist <= rad_max + 2.0 && tick_ang < 0.055) {
                        let ta = 0.20 + is_cardinal * 0.42;
                        out_rgb = out_rgb * (1.0 - ta) + vec3(1.0, 1.0, 1.0) * ta;
                        out_a = out_a + ta * (1.0 - out_a);
                    }

                    if (dist >= inner_r && dist <= wave_r) {
                        let fill_t = clamp((dist - inner_r) / max(wave_r - inner_r, 1.0), 0.0, 1.0);
                        let fc = mix(self.sec_col.xyz, self.pop_col.xyz, fill_t * 0.65);
                        let fa = 0.28 + fill_t * 0.26;
                        out_rgb = out_rgb * (1.0 - fa) + fc * fa;
                        out_a = out_a + fa * (1.0 - out_a);
                    }
                    let stroke = 1.0 - smoothstep(0.6, 2.5, abs(dist - wave_r));
                    let sa = stroke * 0.94;
                    out_rgb = out_rgb * (1.0 - sa) + self.sec_col.xyz * sa;
                    out_a = out_a + sa * (1.0 - out_a);
                    let glow_ring = exp(-abs(dist - wave_r) * 0.24) * 0.22 * edge_fade;
                    out_rgb = out_rgb + self.pop_col.xyz * glow_ring;
                    out_a = max(out_a, glow_ring);

                    // Active pointer beacon (hovered hour if active, else breathing peak hour)
                    let mut target_h = self.peak_idx;
                    if (self.hover_idx >= 0.0) {
                        target_h = self.hover_idx;
                    }
                    let pk_ang = (target_h * 15.0 - 90.0) * 0.01745329;
                    let pk_dir = vec2(cos(pk_ang), sin(pk_ang));
                    let pk_r = inner_r + 4.0 + (rad_max - inner_r - 6.0) * clamp(self.sample_v(target_h) * rev_ease, 0.06, 1.0);
                    let pk_pt = center + pk_dir * pk_r;

                    let proj = dot(rel, pk_dir);
                    if (proj >= inner_r && proj <= pk_r) {
                        let perp = length(rel - pk_dir * proj);
                        let beam = (1.0 - smoothstep(0.4, 2.2, perp)) * 0.72;
                        out_rgb = out_rgb * (1.0 - beam) + self.pop_col.xyz * beam;
                        out_a = out_a + beam * (1.0 - out_a);
                    }
                    let pulse = 1.0 + 0.16 * sin(self.phase * 4.2);
                    let pk_d = length(p - pk_pt);
                    let pk_dot = 1.0 - smoothstep(2.2, 5.4 * pulse, pk_d);
                    let pk_core = 1.0 - smoothstep(0.8, 2.6, pk_d);
                    let pk_halo = exp(-pk_d * pk_d * 0.016) * 0.48 * edge_fade;
                    out_rgb = out_rgb * (1.0 - pk_dot) + self.pop_col.xyz * pk_dot;
                    out_a = out_a + pk_dot * (1.0 - out_a);
                    out_rgb = out_rgb + self.pop_col.xyz * pk_halo + vec3(1.0, 1.0, 1.0) * (pk_core * 0.75);
                    out_a = max(out_a, max(pk_halo, pk_core));

                    res = vec4(clamp(out_rgb, 0.0, 1.0), clamp(out_a, 0.0, 1.0));
                } else {
                    // Mode 4: Floating Sculpted Taste Balance Dual-Spectrum Capsule (zero outer box)
                    let bar_h = 20.0;
                    let bar_y = (h - bar_h) * 0.5;
                    let cap_x = 10.0;
                    let cap_w = max(w - 20.0, 1.0);
                    let rev_inv = 1.0 - rev;
                    let rev_ease = 1.0 - rev_inv * rev_inv * rev_inv;
                    let split = mix(0.5, clamp(self.v0.x, 0.10, 0.90), rev_ease);
                    let split_x = cap_x + split * cap_w;

                    let csdf = Sdf2d::viewport(p);
                    csdf.box(cap_x, bar_y, cap_w, bar_h, min(cap_w, bar_h) * 0.245);
                    let left_c = mix(self.pop_col.xyz * 0.78, self.pop_col.xyz, clamp((p.x - cap_x) / max(split * cap_w, 1.0), 0.0, 1.0));
                    let right_c = mix(self.sec_col.xyz, self.sec_col.xyz * 0.75, clamp((p.x - split_x) / max((1.0 - split) * cap_w, 1.0), 0.0, 1.0));
                    let bar_c = mix(left_c, right_c, smoothstep(split_x - 2.0, split_x + 2.0, p.x));
                    let top_gl = (1.0 - clamp((p.y - bar_y) / bar_h, 0.0, 1.0)) * 0.20;
                    csdf.fill_keep(vec4(clamp(bar_c + vec3(top_gl, top_gl, top_gl), 0.0, 1.0), 0.96));
                    csdf.stroke(vec4(1.0, 1.0, 1.0, 0.26), 1.0);
                    if (csdf.result.w > 0.01) {
                        res = csdf.result;
                    }

                    // Glowing luminous seam bead
                    let bd = length(p - vec2(split_x, h * 0.5));
                    let bead = smoothstep(8.0, 4.0, bd);
                    let bh = exp(-bd * bd * 0.009) * 0.45;
                    res = vec4(
                        clamp(mix(res.xyz, vec3(1.0, 1.0, 1.0), bead) + self.pop_col.xyz * bh, 0.0, 1.0),
                        clamp(max(res.w, max(bead, bh)), 0.0, 1.0)
                    );
                }
                return res;
            }
        }
    }

    pub FerricSeasonalOverlay = {{FerricSeasonalOverlay}} {
        width: Fill,
        height: Fill,
        draw_bg: {
            accent: #E86A2C
            effect_id: 0.0
            intensity: 0.65
            phase: 0.0
            light_mode: 0.0
            ledge0: vec4(0.0, 0.0, 0.0, 0.0)
            ledge1: vec4(0.0, 0.0, 0.0, 0.0)
            ledge2: vec4(0.0, 0.0, 0.0, 0.0)
            ledge3: vec4(0.0, 0.0, 0.0, 0.0)
            accum: 0.35
            brush_x: -1000.0
            brush_y: -1000.0
            brush_amt: 0.0

            fn h21(self, p: vec2) -> float {
                let q = fract(p * vec2(123.34, 456.21));
                let r = q + dot(q, q + 45.32);
                return fract(r.x * r.y);
            }

            fn seg_dist(self, p: vec2, a: vec2, b: vec2) -> float {
                let pa = p - a;
                let ba = b - a;
                let h = clamp(dot(pa, ba) / max(dot(ba, ba), 0.000001), 0.0, 1.0);
                return length(pa - ba * h);
            }

            fn snowflake_crystal(self, p: vec2, rad: float, kind: float, detail: float) -> vec2 {
                let r = length(p);
                if (r > rad * 1.24) {
                    return vec2(0.0, 0.0);
                }
                let halo = exp(-(r * r) / max(rad * rad * 0.34, 0.00001)) * 0.28;
                if (detail < 0.5) {
                    let puff = (1.0 - smoothstep(rad * 0.08, rad, r)) * 0.72 + halo * 0.45;
                    return vec2(clamp(puff, 0.0, 1.0), puff * 0.45);
                }
                // 6-fold polar sector folding (portable HLSL/GLSL without mod())
                let sector = 1.04719755;
                let theta = atan(p.y, p.x + 0.000001) + 3.14159265;
                let folded = abs(theta - sector * floor(theta / sector) - sector * 0.5);
                let q = vec2(cos(folded), sin(folded)) * r;

                let mut crystal = 0.0;
                let mut core_bright = 0.0;

                if (kind < 0.40) {
                    // Type A: Ornate Fern Dendrite (6 main spines + 3 tiers of 60-deg branches + hex hub)
                    let arm_w = rad * 0.068;
                    let sub_w = rad * 0.046;
                    let d_arm = self.seg_dist(q, vec2(0.0, 0.0), vec2(rad * 0.96, 0.0));
                    let b1_s = vec2(rad * 0.38, 0.0);
                    let d_b1 = self.seg_dist(q, b1_s, b1_s + vec2(0.5, 0.8660254) * (rad * 0.30));
                    let b2_s = vec2(rad * 0.66, 0.0);
                    let d_b2 = self.seg_dist(q, b2_s, b2_s + vec2(0.5, 0.8660254) * (rad * 0.22));
                    let b3_s = vec2(rad * 0.85, 0.0);
                    let d_b3 = self.seg_dist(q, b3_s, b3_s + vec2(0.5, 0.8660254) * (rad * 0.11));
                    let d_hex = self.seg_dist(q, vec2(rad * 0.22, 0.0), vec2(rad * 0.1650, rad * 0.0953));
                    let m_arm = 1.0 - smoothstep(arm_w * 0.20, arm_w, d_arm);
                    let m_br = 1.0 - smoothstep(sub_w * 0.20, sub_w, min(min(d_b1, d_b2), min(d_b3, d_hex)));
                    let m_hub = 1.0 - smoothstep(rad * 0.04, rad * 0.13, r);
                    crystal = clamp(max(max(m_arm, m_br * 0.94), m_hub), 0.0, 1.0);
                    core_bright = clamp(max(m_arm * 0.95, m_hub), 0.0, 1.0);
                } else if (kind < 0.72) {
                    // Type B: Faceted Hexagonal Stellar Plate (ice prism core + diamond spearhead rays)
                    let hex_r = q.x * 0.8660254 + q.y * 0.5;
                    let plate_r = rad * 0.32;
                    let plate_fill = (1.0 - smoothstep(plate_r * 0.72, plate_r, hex_r)) * 0.52;
                    let plate_rim = 1.0 - smoothstep(rad * 0.015, rad * 0.055, abs(hex_r - plate_r));
                    let d_arm = self.seg_dist(q, vec2(plate_r * 0.7, 0.0), vec2(rad * 0.96, 0.0));
                    let m_arm = 1.0 - smoothstep(rad * 0.016, rad * 0.060, d_arm);
                    // Diamond crystal spearhead along outer ray
                    let sp_x = abs(q.x - rad * 0.72) / max(rad * 0.24, 0.0001);
                    let sp_y = q.y / max(rad * 0.13, 0.0001);
                    let spear = 1.0 - smoothstep(0.45, 1.0, sp_x + sp_y);
                    let b1_s = vec2(rad * 0.48, 0.0);
                    let d_b1 = self.seg_dist(q, b1_s, b1_s + vec2(0.5, 0.8660254) * (rad * 0.18));
                    let m_b1 = 1.0 - smoothstep(rad * 0.014, rad * 0.044, d_b1);
                    crystal = clamp(max(max(plate_fill, plate_rim), max(max(m_arm, spear * 0.92), m_b1 * 0.88)), 0.0, 1.0);
                    core_bright = clamp(max(plate_rim, max(m_arm, spear)), 0.0, 1.0);
                } else {
                    // Type C: Delicate 6-Point Starburst Crystal with forked tips
                    let arm_w = rad * 0.064;
                    let d_arm = self.seg_dist(q, vec2(0.0, 0.0), vec2(rad * 0.94, 0.0));
                    let b1_s = vec2(rad * 0.54, 0.0);
                    let d_b1 = self.seg_dist(q, b1_s, b1_s + vec2(0.5, 0.8660254) * (rad * 0.24));
                    let d_inner = self.seg_dist(q, vec2(rad * 0.30, 0.0), vec2(rad * 0.21, rad * 0.121));
                    let m_arm = 1.0 - smoothstep(arm_w * 0.18, arm_w, d_arm);
                    let m_br = 1.0 - smoothstep(rad * 0.014, rad * 0.046, min(d_b1, d_inner));
                    let m_core = 1.0 - smoothstep(rad * 0.03, rad * 0.15, r);
                    crystal = clamp(max(max(m_arm, m_br * 0.92), m_core), 0.0, 1.0);
                    core_bright = clamp(max(m_arm, m_core), 0.0, 1.0);
                }

                let out_a = clamp(crystal + halo * (1.0 - crystal * 0.45), 0.0, 1.0);
                return vec2(out_a, core_bright);
            }

            fn snow_layer(self, uv: vec2, t: float, scale: float, fall_spd: float, seed: float, detail: float, sparsity: float) -> vec2 {
                let aspect = self.rect_size.x / max(self.rect_size.y, 1.0);
                let wind = sin(t * 0.22) * 0.20;
                let mut gp = vec2(uv.x * aspect, uv.y) * scale;
                gp.y -= t * fall_spd;
                gp.x += wind + sin(t * 0.30 + seed * 3.1 + gp.y * 0.18) * 0.22;
                let id = floor(gp) + vec2(seed * 17.0, seed * 31.0);
                let f = fract(gp) - 0.5;
                let rnd = self.h21(id);
                let rnd2 = self.h21(id + vec2(19.1, 7.3));
                let rnd3 = self.h21(id + vec2(37.4, 13.9));
                if (rnd < sparsity) {
                    return vec2(0.0, 0.0);
                }
                let off = vec2(
                    (rnd - 0.5) * 0.30 + sin(t * (0.55 + rnd2 * 0.45) + rnd * 6.28) * 0.065,
                    (rnd2 - 0.5) * 0.30
                );
                let local = f - off;
                let mut spin_dir = -1.0;
                if (rnd2 > 0.5) {
                    spin_dir = 1.0;
                }
                let ang = t * (0.24 + rnd * 0.42) * spin_dir + rnd2 * 6.28;
                let ca = cos(ang);
                let sa = sin(ang);
                let rp = vec2(local.x * ca - local.y * sa, local.x * sa + local.y * ca);
                let mut rad = 0.036 + rnd2 * 0.032;
                if (detail > 0.5) {
                    rad = 0.082 + rnd2 * 0.056;
                }
                let tilt = 0.82 + 0.18 * abs(cos(t * 0.55 + rnd3 * 6.28));
                let tilted = vec2(rp.x, rp.y / max(tilt, 0.5));
                let c_val = self.snowflake_crystal(tilted, rad, rnd3, detail);
                let shimmer = 0.80 + 0.20 * sin(t * 1.5 + rnd * 12.0);
                let glint_s = max(0.0, sin(t * 2.2 + rnd3 * 25.0));
                let glint = glint_s * glint_s * glint_s * glint_s * 0.30;
                return vec2(c_val.x * shimmer, clamp(c_val.y + glint * c_val.x, 0.0, 1.0));
            }

            fn petal_layer(self, uv: vec2, t: float, scale: float, fall_spd: float, seed: float, is_maple: float, sparsity: float) -> vec4 {
                let aspect = self.rect_size.x / max(self.rect_size.y, 1.0);
                let wind = sin(t * 0.24 + seed) * 0.18;
                let mut gp = vec2(uv.x * aspect, uv.y) * scale;
                gp.y -= t * fall_spd;
                gp.x -= t * fall_spd * 0.36 - wind;
                gp.x += sin(t * 0.42 + seed * 2.0 + gp.y * 0.22) * 0.28;
                let id = floor(gp) + vec2(seed * 23.0, seed * 41.0);
                let f = fract(gp) - 0.5;
                let rnd = self.h21(id);
                let rnd2 = self.h21(id + vec2(11.7, 29.4));
                if (rnd < sparsity) {
                    return vec4(0.0, rnd2, 0.0, 0.0);
                }
                let off = vec2(
                    (rnd - 0.5) * 0.30 + sin(t * 0.72 + rnd2 * 6.28) * 0.075,
                    (rnd2 - 0.5) * 0.30
                );
                let local = f - off;
                let mut ang = t * (0.48 + rnd * 0.90) + rnd2 * 6.28;
                if (is_maple > 0.5) {
                    // Pendulum rocking glide like a real falling maple leaf
                    ang = rnd2 * 6.28 + sin(t * 0.95 + rnd * 9.0) * 0.58 + t * 0.14;
                }
                let ca = cos(ang);
                let sa = sin(ang);
                let rp = vec2(local.x * ca - local.y * sa, local.x * sa + local.y * ca);
                let tumble = 0.40 + 0.60 * abs(cos(t * 0.95 + rnd * 9.0));
                if (is_maple > 0.5) {
                    let qp = vec2(rp.x / max(tumble, 0.40), rp.y);
                    let r = length(qp);
                    let sz = 0.090 + rnd2 * 0.052;
                    if (r > sz * 1.25) {
                        return vec4(0.0, rnd2, 0.0, 0.0);
                    }
                    let theta = atan(qp.y, qp.x + 0.00001);
                    let lobe_c = max(0.0001, 0.5 + 0.5 * cos(5.0 * (theta + 1.5708)));
                    let crown = 1.0 + 0.16 * (1.0 - smoothstep(-sz * 0.55, 0.0, qp.y));
                    let lobes = (0.44 + 0.56 * pow(lobe_c, 0.95)) * crown;
                    let serrate = 1.0 + 0.08 * sin(25.0 * theta);
                    let leaf_mask = (1.0 - smoothstep(sz * lobes * serrate * 0.66, sz * lobes * serrate, r))
                        * (1.0 - smoothstep(sz * 0.16, sz * 0.54, qp.y));
                    let stem_d = self.seg_dist(qp, vec2(0.0, sz * 0.22), vec2(sz * 0.13, sz * 0.80));
                    let stem_mask = 1.0 - smoothstep(sz * 0.014, sz * 0.044, stem_d);
                    // 5-ray botanical leaf venation highlight/crease
                    let v0 = self.seg_dist(qp, vec2(0.0, sz * 0.22), vec2(0.0, -sz * 0.74));
                    let v1 = self.seg_dist(qp, vec2(0.0, sz * 0.20), vec2(sz * 0.66, -sz * 0.12));
                    let v2 = self.seg_dist(qp, vec2(0.0, sz * 0.20), vec2(-sz * 0.66, -sz * 0.12));
                    let vein = (1.0 - smoothstep(sz * 0.008, sz * 0.036, min(v0, min(v1, v2)))) * leaf_mask;
                    let mask = clamp(max(leaf_mask, stem_mask * 0.88), 0.0, 1.0);
                    let grad = clamp(r / max(sz, 0.001), 0.0, 1.0);
                    return vec4(mask, rnd2, grad, clamp(vein + stem_mask * 0.6, 0.0, 1.0));
                }
                // Authentic notched Japanese sakura petal (heart-teardrop + top V-cleft + center crease)
                let qp = vec2(rp.x * (1.20 / max(tumble, 0.38)), rp.y);
                let sz = 0.078 + rnd2 * 0.046;
                if (length(qp) > sz * 1.25) {
                    return vec4(0.0, rnd2, 0.0, 0.0);
                }
                let taper = 0.66 + 0.44 * (1.0 - smoothstep(-sz * 0.60, sz * 0.90, qp.y));
                let el = length(vec2(qp.x / max(taper, 0.35), qp.y * 0.80));
                let body = 1.0 - smoothstep(sz * 0.54, sz, el);
                let cleft = (1.0 - smoothstep(sz * 0.04, sz * 0.38, abs(qp.x)))
                    * (1.0 - smoothstep(-sz * 0.86, -sz * 0.42, qp.y));
                let mask = clamp(body - cleft * 0.96, 0.0, 1.0);
                let grad = clamp((sz - qp.y) / max(sz * 2.0, 0.001), 0.0, 1.0);
                let crease = (1.0 - smoothstep(0.0, sz * 0.08, abs(qp.x))) * smoothstep(-sz * 0.48, sz * 0.55, qp.y);
                let sheen = tumble * 0.55 - crease * 0.32;
                return vec4(mask, rnd2, grad, clamp(sheen, 0.0, 1.0));
            }

            fn pixel(self) -> vec4 {
                let eff = self.effect_id;
                if (eff < 0.5) {
                    return vec4(0.0, 0.0, 0.0, 0.0);
                }
                let uv = self.pos;
                let t = self.phase;
                let aspect = self.rect_size.x / max(self.rect_size.y, 1.0);
                let mut col = vec3(0.0, 0.0, 0.0);
                let mut alpha = 0.0;

                if (eff < 1.5) {
                    // 1: Snowfall (calm, airy 3-layer crystalline snowflakes — never crowds the UI)
                    let s1 = self.snow_layer(uv, t, 3.6, 0.28, 1.0, 1.0, 0.80);
                    let s2 = self.snow_layer(uv, t, 6.2, 0.20, 2.0, 1.0, 0.82);
                    let s3 = self.snow_layer(uv, t, 10.5, 0.13, 5.0, 0.0, 0.86);
                    let a1 = s1.x * 0.68;
                    let a2 = s2.x * 0.44;
                    let a3 = s3.x * 0.20;
                    alpha = clamp(a1 + a2 + a3, 0.0, 0.85);
                    let core_mix = clamp((s1.y * a1 + s2.y * a2 + s3.y * a3) / max(a1 + a2 + a3, 0.001), 0.0, 1.0);
                    let dark_snow = mix(vec3(0.70, 0.88, 1.0), vec3(1.0, 1.0, 1.0), core_mix);
                    let light_snow = mix(vec3(0.36, 0.52, 0.74), vec3(0.18, 0.30, 0.50), core_mix);
                    col = mix(dark_snow, light_snow, self.light_mode);
                } else if (eff < 2.5) {
                    // 2: Sakura Petals (2 airy layers of notched cherry blossom petals)
                    let p1 = self.petal_layer(uv, t, 3.4, 0.24, 4.0, 0.0, 0.80);
                    let p2 = self.petal_layer(uv, t, 5.8, 0.16, 7.0, 0.0, 0.84);
                    let base_a = mix(vec3(1.0, 0.46, 0.68), vec3(0.74, 0.20, 0.40), self.light_mode);
                    let mid_a = mix(vec3(1.0, 0.78, 0.88), vec3(0.88, 0.44, 0.62), self.light_mode);
                    let tip_a = mix(vec3(1.0, 0.95, 0.98), vec3(0.96, 0.66, 0.78), self.light_mode);
                    let c1 = mix(mix(base_a, mid_a, p1.z), tip_a, clamp(p1.z * 0.7 + p1.w * 0.35, 0.0, 1.0));
                    let c2 = mix(mix(base_a, mid_a, p2.z), tip_a, clamp(p2.z * 0.65 + p2.w * 0.30, 0.0, 1.0));
                    let a1 = p1.x * 0.66;
                    let a2 = p2.x * 0.38;
                    alpha = clamp(a1 + a2, 0.0, 0.82);
                    col = (c1 * a1 + c2 * a2) / max(a1 + a2, 0.001);
                } else if (eff < 3.5) {
                    // 3: Autumn Maple Leaves (2 airy layers of 5-lobed serrated momiji with stem & veins)
                    let m1 = self.petal_layer(uv, t, 3.2, 0.21, 9.0, 1.0, 0.82);
                    let m2 = self.petal_layer(uv, t, 5.4, 0.14, 13.0, 1.0, 0.86);
                    let gold = vec3(1.0, 0.82, 0.32);
                    let amber = vec3(0.93, 0.44, 0.16);
                    let crimson = vec3(0.75, 0.16, 0.14);
                    let vein_col = vec3(0.46, 0.14, 0.08);
                    let a1 = m1.x * 0.66;
                    let a2 = m2.x * 0.38;
                    alpha = clamp(a1 + a2, 0.0, 0.82);
                    let col1 = mix(mix(gold, mix(amber, crimson, m1.y), clamp(m1.z * 1.15, 0.0, 1.0)), vein_col, m1.w * 0.42);
                    let col2 = mix(mix(amber, crimson, clamp(m2.z * 0.9 + m2.y * 0.25, 0.0, 1.0)), vein_col, m2.w * 0.35);
                    col = (col1 * a1 + col2 * a2) / max(a1 + a2, 0.001);
                } else if (eff < 4.5) {
                    // 4: Shooting Stars (rich multi-temperature constellation sky + 3 staggered chromatic meteors)
                    let mut star_a = 0.0;
                    let mut star_col = vec3(0.0, 0.0, 0.0);
                    if (uv.y < 0.84) {
                        for sl in 0..2 {
                            let fsl = float(sl);
                            let sg = vec2(uv.x * aspect, uv.y) * (8.5 + fsl * 6.5);
                            let sid = floor(sg) + vec2(fsl * 37.0, fsl * 19.0);
                            let sf = fract(sg) - 0.5;
                            let sr = self.h21(sid);
                            let sr2 = self.h21(sid + vec2(3.7, 19.3));
                            if (sr > 0.85 + fsl * 0.03) {
                                let sp = sf - vec2((sr - 0.92) * 2.6, (sr2 - 0.5) * 0.44);
                                let sd = length(sp);
                                let tw_b = max(0.0001, 0.5 + 0.5 * sin(t * (1.1 + sr * 2.4) + sr2 * 28.0));
                                let tw = 0.28 + 0.72 * (tw_b * tw_b);
                                let core = exp(-sd * sd * (240.0 + fsl * 140.0));
                                let cross_x = exp(-abs(sp.y) * 68.0) * exp(-abs(sp.x) * 11.0);
                                let cross_y = exp(-abs(sp.x) * 68.0) * exp(-abs(sp.y) * 11.0);
                                let sky_fade = 1.0 - smoothstep(0.42, 0.84, uv.y);
                                let sa = clamp(core + (cross_x + cross_y) * (0.62 - fsl * 0.22), 0.0, 1.0)
                                    * tw
                                    * (0.52 - fsl * 0.16)
                                    * sky_fade;
                                let st_cool = vec3(0.72, 0.89, 1.0);
                                let st_warm = vec3(1.0, 0.90, 0.72);
                                let st_tint = mix(st_cool, st_warm, sr2);
                                star_a += sa;
                                star_col += mix(st_tint, vec3(1.0, 1.0, 1.0), core) * sa;
                            }
                        }
                    }
                    let mut meteor = 0.0;
                    let mut meteor_col = vec3(0.0, 0.0, 0.0);
                    for i in 0..3 {
                        let fi = float(i);
                        let speed_m = 0.13 + fi * 0.032;
                        let cycle = fract(t * speed_m + fi * 0.34);
                        let period_id = floor(t * speed_m + fi * 0.34);
                        let active_m = smoothstep(0.0, 0.04, cycle) * (1.0 - smoothstep(0.16, 0.40, cycle));
                        let start = vec2(
                            0.22 + self.h21(vec2(fi * 3.1, period_id)) * 0.74,
                            0.03 + fi * 0.12 + self.h21(vec2(period_id, fi * 7.3)) * 0.08
                        );
                        let dir = normalize(vec2(-0.82, 0.57));
                        let head = start + dir * (cycle * 1.16);
                        let rel = vec2((uv.x - head.x) * aspect, uv.y - head.y);
                        let proj = dot(rel, -dir);
                        let perp = length(rel + dir * proj);
                        let tail_len = 0.28 + fi * 0.045;
                        let tail = smoothstep(0.0, 0.012, proj) * (1.0 - smoothstep(0.0, tail_len, proj));
                        let h_core = exp(-length(rel) * length(rel) * 1850.0);
                        let h_flare = (exp(-abs(rel.x) * 210.0) * exp(-abs(rel.y) * 22.0)
                            + exp(-abs(rel.y) * 210.0) * exp(-abs(rel.x) * 22.0)) * 0.75;
                        let inner_s = exp(-perp * perp * 18000.0) * tail * 0.90;
                        let outer_s = exp(-perp * perp * 2200.0) * tail * 0.34;
                        let spark_n = self.h21(floor(vec2(proj * 95.0, perp * 140.0) + period_id * 11.0));
                        let dust = smoothstep(0.86, 0.98, spark_n) * exp(-perp * perp * 3600.0) * tail * 0.44;
                        let m_val = (h_core + h_flare + inner_s + outer_s + dust) * active_m;
                        let tail_c = mix(vec3(0.48, 0.82, 1.0), self.accent.xyz, 0.22);
                        let m_tint = mix(tail_c, vec3(1.0, 0.99, 0.95), clamp((h_core + h_flare + inner_s) * 1.25, 0.0, 1.0));
                        meteor += m_val;
                        meteor_col += m_tint * m_val;
                    }
                    let total_w = star_a + meteor * 0.86;
                    alpha = clamp(total_w, 0.0, 0.90);
                    let dark_c = (star_col + meteor_col * 0.86) / max(total_w, 0.001);
                    col = mix(dark_c, vec3(0.32, 0.34, 0.68), self.light_mode);
                } else if (eff < 5.5) {
                    // 5: Fireflies (3 luminous golden-amber & emerald-lime bioluminescent depth planes)
                    let mut fa = 0.0;
                    let mut fc = vec3(0.0, 0.0, 0.0);
                    for i in 0..3 {
                        let fi = float(i);
                        let scale = 2.8 + fi * 1.85;
                        let gp = vec2(uv.x * aspect, uv.y) * scale;
                        let id = floor(gp) + vec2(fi * 31.0, fi * 17.0);
                        let f = fract(gp) - 0.5;
                        let r1 = self.h21(id);
                        let r2 = self.h21(id + vec2(5.1, 13.7));
                        if (r1 > 0.72 + fi * 0.03) {
                            let wx = 0.26 + r2 * 0.24;
                            let wy = 0.22 + r1 * 0.22;
                            let pos = vec2(sin(t * wx + r1 * 6.28) * 0.30, cos(t * wy + r2 * 6.28) * 0.28);
                            let prev_pos = vec2(sin((t - 0.16) * wx + r1 * 6.28) * 0.30, cos((t - 0.16) * wy + r2 * 6.28) * 0.28);
                            let d = length(f - pos);
                            let d_wake = self.seg_dist(f, pos, prev_pos);
                            let sp = max(0.0, sin(t * (0.76 + r2 * 0.92) + r1 * 18.0));
                            let pulse = 0.08 + 0.92 * sp * sp * sp;
                            let halo = exp(-d * d * 36.0) * 0.46;
                            let core = exp(-d * d * 460.0) * 0.92;
                            let wake = exp(-d_wake * d_wake * 190.0) * 0.20;
                            let w = (halo + core + wake) * pulse * (0.78 - fi * 0.18);
                            let warm_h = vec3(1.0, 0.74, 0.20);
                            let lime_h = vec3(0.68, 0.95, 0.34);
                            let outer_h = mix(warm_h, lime_h, step(0.64, r2));
                            let ff_c = mix(outer_h, vec3(1.0, 0.99, 0.92), clamp(core * 1.4, 0.0, 1.0));
                            fa += w;
                            fc += ff_c * w;
                        }
                    }
                    alpha = clamp(fa, 0.0, 0.86);
                    col = mix(fc / max(fa, 0.001), vec3(0.84, 0.54, 0.08), self.light_mode);
                } else if (eff < 6.5) {
                    // 6: Glassy Rain (3 parallax silver-glass rain planes + concentric surface water ripples)
                    let mut ra = 0.0;
                    let mut rc = vec3(0.0, 0.0, 0.0);
                    for i in 0..3 {
                        let fi = float(i);
                        let sc = 8.0 + fi * 5.2;
                        let slant = 0.17 + fi * 0.025;
                        let rp = vec2((uv.x * aspect + uv.y * slant) * sc, uv.y * (sc * 0.21) - t * (3.7 - fi * 0.75));
                        let id = floor(rp) + vec2(fi * 13.0, fi * 29.0);
                        let f = fract(rp);
                        let rnd = self.h21(id);
                        let rnd2 = self.h21(id + vec2(7.3, 19.1));
                        if (rnd > 0.74 + fi * 0.03) {
                            let cx_drop = 0.18 + rnd * 0.64;
                            let taper_w = 0.008 + 0.017 * f.y;
                            let streak_x = 1.0 - smoothstep(0.0, taper_w, abs(f.x - cx_drop));
                            let streak_y = smoothstep(0.10, 0.88, f.y) * (1.0 - smoothstep(0.91, 0.995, f.y));
                            let tip_glint = (1.0 - smoothstep(0.0, 0.022, length(vec2((f.x - cx_drop) * 1.3, (f.y - 0.91) * 0.45)))) * 0.55;
                            let w_drop = (streak_x * streak_y + tip_glint * streak_x) * (0.34 - fi * 0.085);
                            let drop_c = mix(vec3(0.76, 0.89, 1.0), vec3(0.98, 0.99, 1.0), tip_glint + rnd2 * 0.25);
                            ra += w_drop;
                            rc += drop_c * w_drop;
                        }
                    }
                    // Realistic concentric double-ring water ripples near the bottom horizon
                    if (uv.y > 0.83) {
                        for r_i in 0..5 {
                            let fr = float(r_i);
                            let life = fract(t * (0.62 + fr * 0.07) + fr * 0.23);
                            let pid = floor(t * (0.62 + fr * 0.07) + fr * 0.23);
                            let rx = 0.06 + self.h21(vec2(fr * 9.3, pid)) * 0.88;
                            let ry = 0.875 + self.h21(vec2(pid, fr * 5.7)) * 0.105;
                            let dp = vec2((uv.x - rx) * aspect, (uv.y - ry) * 4.2);
                            let dist = length(dp);
                            let rad1 = 0.006 + life * 0.044;
                            let rad2 = max(0.002, rad1 * 0.58 - 0.004);
                            let ring1 = 1.0 - smoothstep(0.0005, 0.0028, abs(dist - rad1));
                            let ring2 = (1.0 - smoothstep(0.0005, 0.0024, abs(dist - rad2))) * smoothstep(0.16, 0.34, life) * 0.55;
                            let impact = exp(-dist * dist * 9500.0) * (1.0 - smoothstep(0.0, 0.18, life)) * 0.65;
                            let fade = (1.0 - life) * (1.0 - life) * (1.0 - life * 0.3);
                            let rw = (ring1 + ring2 + impact) * fade * 0.34;
                            ra += rw;
                            rc += vec3(0.88, 0.95, 1.0) * rw;
                        }
                    }
                    alpha = clamp(ra, 0.0, 0.68);
                    let dark_rain = rc / max(ra, 0.001);
                    col = mix(dark_rain, vec3(0.24, 0.37, 0.58), self.light_mode);
                } else {
                    // 7: Soft Optical Lens Bokeh (3 dreamy layers: circular + 7-blade aperture + rim shimmer)
                    let mut ba = 0.0;
                    let mut bc = vec3(0.0, 0.0, 0.0);
                    for i in 0..3 {
                        let fi = float(i);
                        let sc = 1.9 + fi * 1.25;
                        let mut gp = vec2(uv.x * aspect, uv.y) * sc;
                        gp.y -= t * (0.048 + fi * 0.022);
                        gp.x += sin(t * 0.11 + fi * 2.1) * 0.20;
                        let id = floor(gp) + vec2(fi * 43.0, fi * 19.0);
                        let f = fract(gp) - 0.5;
                        let r1 = self.h21(id);
                        let r2 = self.h21(id + vec2(8.3, 4.9));
                        if (r1 > 0.72 + fi * 0.03) {
                            let lp = f - vec2((r1 - 0.5) * 0.22, (r2 - 0.5) * 0.22);
                            let mut d = length(lp);
                            if (r2 > 0.50) {
                                let sec7 = 0.8975979;
                                let th7 = atan(lp.y, lp.x + 0.000001) + 3.14159265 + r1 * 6.28;
                                let f7 = abs(th7 - sec7 * floor(th7 / sec7) - sec7 * 0.5);
                                d = d * cos(f7) / 0.9009689;
                            }
                            let rad = 0.15 + r2 * 0.15;
                            let breath = 0.80 + 0.20 * sin(t * 0.55 + r1 * 12.0);
                            let disc = (1.0 - smoothstep(rad * 0.44, rad, d)) * (0.12 - fi * 0.025);
                            let dr = (d - rad * 0.84) / max(rad * 0.09, 0.001);
                            let rim = exp(-(dr * dr)) * (0.14 - fi * 0.028);
                            let w = (disc + rim) * (1.0 - smoothstep(rad * 0.92, rad * 1.06, d)) * breath;
                            ba += w;
                            let warm_c = mix(self.accent.xyz, vec3(1.0, 0.92, 0.78), r2);
                            let cool_c = vec3(0.74, 0.90, 1.0);
                            let tint = mix(warm_c, cool_c, step(0.68, r1) * 0.62);
                            bc += tint * w;
                        }
                    }
                    alpha = clamp(ba, 0.0, 0.56);
                    col = bc / max(ba, 0.001);
                }

                // Gently soften the central reading area so library tracks/lyrics stay crisp & unobstructed
                let edge_bias = 0.54 + 0.46 * smoothstep(0.16, 0.56, length(uv - vec2(0.5, 0.5)));
                let mut fa = clamp(alpha * self.intensity * 0.62 * edge_bias, 0.0, 0.52);
                let mut out_rgb = clamp(col, 0.0, 1.0) * fa;

                // Interactive seasonal accumulation clinging along top edges of Desktop UI bars/pills
                let px = uv * self.rect_size;
                let l0 = self.eval_ledge(px, self.ledge0, eff, t, 1.7);
                let l1 = self.eval_ledge(px, self.ledge1, eff, t, 4.3);
                let l2 = self.eval_ledge(px, self.ledge2, eff, t, 7.1);
                let l3 = self.eval_ledge(px, self.ledge3, eff, t, 9.7);
                if (l0.w > 0.002) {
                    out_rgb = l0.xyz + out_rgb * (1.0 - l0.w);
                    fa = clamp(l0.w + fa * (1.0 - l0.w), 0.0, 1.0);
                }
                if (l1.w > 0.002) {
                    out_rgb = l1.xyz + out_rgb * (1.0 - l1.w);
                    fa = clamp(l1.w + fa * (1.0 - l1.w), 0.0, 1.0);
                }
                if (l2.w > 0.002) {
                    out_rgb = l2.xyz + out_rgb * (1.0 - l2.w);
                    fa = clamp(l2.w + fa * (1.0 - l2.w), 0.0, 1.0);
                }
                if (l3.w > 0.002) {
                    out_rgb = l3.xyz + out_rgb * (1.0 - l3.w);
                    fa = clamp(l3.w + fa * (1.0 - l3.w), 0.0, 1.0);
                }
                return vec4(out_rgb, fa);
            }

            fn eval_ledge(self, px: vec2, ledge: vec4, eff: float, t: float, seed: float) -> vec4 {
                let width = ledge.y - ledge.x;
                if (width < 24.0 || ledge.z < 1.0) {
                    return vec4(0.0, 0.0, 0.0, 0.0);
                }
                let x_in = px.x - ledge.x;
                if (x_in < -4.0 || x_in > width + 4.0) {
                    return vec4(0.0, 0.0, 0.0, 0.0);
                }
                // Follow the rounded top corner arc so accumulated snow/petals sit flush on curved rims
                let r = min(ledge.w, width * 0.45);
                let dx_corner = max(max(r - x_in, x_in - (width - r)), 0.0);
                let mut corner_drop = 0.0;
                if (r > 0.5) {
                    let cd = min(dx_corner, r);
                    corner_drop = r - sqrt(max(r * r - cd * cd, 0.0));
                }
                // Distance above the true curved top rim (dy > 0 is above the rim); seat +1.2px
                // onto the card rim so snow/petals rest flush with zero floating gap.
                let dy = (ledge.z + corner_drop + 1.2) - px.y;
                if (dy < -5.0 || dy > 22.0) {
                    return vec4(0.0, 0.0, 0.0, 0.0);
                }
                let inset = r * 0.96;
                let corner = max(r * 0.85, 12.0);
                let end_taper = smoothstep(inset, inset + corner, x_in)
                    * smoothstep(inset, inset + corner, width - x_in);
                let end_alpha = smoothstep(0.0, 0.26, end_taper);
                if (end_taper <= 0.005) {
                    return vec4(0.0, 0.0, 0.0, 0.0);
                }
                // Interactive mouse-brush dip: cursor gently parts snow/petals/leaves along the ledge
                let b_dx = px.x - self.brush_x;
                let b_dy = (ledge.z + corner_drop) - self.brush_y;
                let brush_dip = exp(-(b_dx * b_dx) / 2200.0) * exp(-(b_dy * b_dy) / 1800.0) * self.brush_amt;
                let lvl = clamp(self.accum * (1.0 - brush_dip * 0.94), 0.0, 1.45);
                let inten = clamp(self.intensity, 0.20, 1.0);

                if (eff < 1.5) {
                    // 1: Snowfall — sculpted, softly feathered snow cap hugging the curved top rim
                    let drift_shape = 3.2
                        + 1.35 * sin(x_in * 0.032 + seed)
                        + 0.78 * sin(x_in * 0.085 - seed * 2.1)
                        + 0.40 * sin(x_in * 0.19 + seed * 3.7);
                    let h_px = drift_shape * end_taper * lvl * (0.68 + 0.32 * inten);
                    let drape = (1.6 + 0.9 * (0.5 + 0.5 * sin(x_in * 0.068 + seed * 1.4))) * end_taper * min(lvl, 1.2);
                    // Subtle contact ambient occlusion tucked underneath the draping frost lip
                    let ao = smoothstep(-drape - 2.0, -drape * 0.35, dy)
                        * (1.0 - smoothstep(-drape * 0.3, 0.2, dy))
                        * end_alpha
                        * smoothstep(0.16, 0.75, lvl)
                        * mix(0.18, 0.11, self.light_mode);
                    let top_edge = 1.0 - smoothstep(h_px - 0.85, h_px + 1.15, dy);
                    let bot_edge = smoothstep(-drape - 0.7, 0.45, dy);
                    let mask = top_edge * bot_edge * end_alpha;
                    if (mask <= 0.004 && ao <= 0.004) {
                        return vec4(0.0, 0.0, 0.0, 0.0);
                    }
                    let crest = clamp((dy + drape) / max(h_px + drape, 0.9), 0.0, 1.0);
                    let spark_n = self.h21(vec2(floor(x_in * 0.22), floor(seed * 10.0)));
                    let spark_w = max(0.0, sin(t * 2.4 + spark_n * 18.0));
                    let glint = spark_w * spark_w * spark_w * spark_w * smoothstep(0.62, 1.0, crest) * step(0.80, spark_n);
                    let dark_c = mix(vec3(0.58, 0.76, 0.95), vec3(0.99, 0.995, 1.0), smoothstep(0.08, 0.72, crest));
                    let light_c = mix(vec3(0.54, 0.70, 0.88), vec3(0.98, 0.99, 1.0), smoothstep(0.08, 0.68, crest));
                    let snow_rgb = clamp(mix(dark_c, light_c, self.light_mode) + vec3(0.12, 0.14, 0.18) * glint, 0.0, 1.0);
                    let ao_rgb = mix(vec3(0.04, 0.07, 0.14), vec3(0.22, 0.30, 0.44), self.light_mode);
                    let lip_fade = smoothstep(-drape - 0.5, 0.6, dy);
                    let body_a = clamp(mask * (0.20 + 0.72 * lip_fade) * (0.82 * inten + 0.14), 0.0, 0.92);
                    let total_a = clamp(max(body_a, ao), 0.0, 0.92);
                    let out_c = mix(ao_rgb, snow_rgb, clamp(body_a / max(total_a, 0.001), 0.0, 1.0));
                    return vec4(out_c * total_a, total_a);
                } else if (eff < 2.5) {
                    // 2: Sakura — 2-tier progressively thickening bed of cherry blossom petals along the rim
                    let mut p_a = 0.0;
                    let mut p_c = vec3(0.0, 0.0, 0.0);
                    for layer in 0..2 {
                        let fl = float(layer);
                        let layer_lvl = clamp((lvl - fl * 0.42) / 1.15, 0.0, 1.35);
                        if (layer_lvl > 0.06) {
                            let step_w = 15.0 + fl * 3.0;
                            let cell_x = (x_in + fl * 7.5) / step_w;
                            let cid = floor(cell_x);
                            let fx = fract(cell_x) - 0.5;
                            let r1 = self.h21(vec2(cid, seed * 7.1 + fl * 19.3));
                            let r2 = self.h21(vec2(cid + 13.7, seed * 3.3 + fl * 11.7));
                            let density_gate = clamp(0.42 - lvl * 0.16, 0.10, 0.42);
                            if (r1 >= density_gate) {
                                let px_c = (fx - (r2 - 0.5) * 0.30) * step_w;
                                let py_c = dy - (1.8 + fl * 3.6 + r1 * 3.6) * end_taper * min(layer_lvl, 1.25);
                                let ang = (r2 - 0.5) * 1.05 + sin(t * 1.4 + cid + fl) * 0.06;
                                let ca = cos(ang);
                                let sa = sin(ang);
                                let lp = vec2(px_c * ca - py_c * sa, px_c * sa + py_c * ca);
                                let el = length(vec2(lp.x * 0.16, lp.y * 0.42));
                                let notch = (1.0 - smoothstep(0.05, 0.45, abs(lp.x * 0.20))) * smoothstep(0.25, 0.75, lp.y * 0.36);
                                let m = clamp((1.0 - smoothstep(0.48, 1.0, el)) - notch * 0.55, 0.0, 1.0)
                                    * end_taper
                                    * smoothstep(-1.6, 0.5, dy);
                                if (m > 0.01) {
                                    let base_c = mix(vec3(1.0, 0.52, 0.73), vec3(0.80, 0.24, 0.46), self.light_mode);
                                    let tip_c = mix(vec3(1.0, 0.92, 0.96), vec3(0.96, 0.62, 0.77), self.light_mode);
                                    let col_l = mix(base_c, tip_c, r2 * 0.75 + fl * 0.25);
                                    let a_l = clamp(m * (0.78 + 0.18 * inten) * min(layer_lvl * 1.4, 1.0), 0.0, 0.95);
                                    p_c = col_l * a_l + p_c * (1.0 - a_l);
                                    p_a = clamp(a_l + p_a * (1.0 - a_l), 0.0, 0.96);
                                }
                            }
                        }
                    }
                    return vec4(p_c, p_a);
                } else if (eff < 3.5) {
                    // 3: Autumn Maple — 2-tier progressively piling golden/amber/crimson maple leaf drift
                    let mut m_a = 0.0;
                    let mut m_c = vec3(0.0, 0.0, 0.0);
                    for layer in 0..2 {
                        let fl = float(layer);
                        let layer_lvl = clamp((lvl - fl * 0.42) / 1.15, 0.0, 1.35);
                        if (layer_lvl > 0.06) {
                            let step_w = 19.0 + fl * 4.0;
                            let cell_x = (x_in + fl * 9.5) / step_w;
                            let cid = floor(cell_x);
                            let fx = fract(cell_x) - 0.5;
                            let r1 = self.h21(vec2(cid, seed * 11.3 + fl * 17.1));
                            let r2 = self.h21(vec2(cid + 7.9, seed * 5.7 + fl * 13.3));
                            let density_gate = clamp(0.46 - lvl * 0.18, 0.12, 0.46);
                            if (r1 >= density_gate) {
                                let px_c = (fx - (r2 - 0.5) * 0.26) * step_w;
                                let py_c = dy - (2.2 + fl * 4.2 + r1 * 3.8) * end_taper * min(layer_lvl, 1.25);
                                let ang = (r2 - 0.5) * 1.15;
                                let ca = cos(ang);
                                let sa = sin(ang);
                                let lp = vec2(px_c * ca - py_c * sa, (px_c * sa + py_c * ca) * 1.45);
                                let r = length(lp);
                                let th = atan(lp.y, lp.x + 0.0001);
                                let lobes = 5.6 + 2.8 * (0.5 + 0.5 * cos(5.0 * th));
                                let mask = (1.0 - smoothstep(lobes * 0.52, lobes, r)) * end_taper * smoothstep(-1.6, 0.5, dy);
                                if (mask > 0.01) {
                                    let gold = vec3(1.0, 0.80, 0.30);
                                    let amber = vec3(0.94, 0.45, 0.16);
                                    let crim = vec3(0.78, 0.18, 0.16);
                                    let col_l = mix(gold, mix(amber, crim, r1), r2);
                                    let a_l = clamp(mask * (0.80 + 0.16 * inten) * min(layer_lvl * 1.4, 1.0), 0.0, 0.95);
                                    m_c = col_l * a_l + m_c * (1.0 - a_l);
                                    m_a = clamp(a_l + m_a * (1.0 - a_l), 0.0, 0.96);
                                }
                            }
                        }
                    }
                    return vec4(m_c, m_a);
                } else if (eff < 4.5) {
                    // 4: Shooting Stars — luminous stardust frost ribbon & perched twinkling micro-stars
                    let grow = clamp(lvl * 0.85, 0.35, 1.45);
                    let sheen = exp(-(dy * dy) / (2.8 * grow)) * end_taper * 0.42 * min(grow, 1.15);
                    let cell_x = x_in / 30.0;
                    let cid = floor(cell_x);
                    let fx = (fract(cell_x) - 0.5) * 30.0;
                    let r1 = self.h21(vec2(cid, seed * 19.1));
                    let mut star = 0.0;
                    if (r1 > 0.48) {
                        let tw_b = max(0.0001, 0.5 + 0.5 * sin(t * (1.8 + r1 * 2.0) + cid * 3.7));
                        let tw = tw_b * tw_b;
                        let sd = length(vec2(fx, dy - (1.2 + r1 * 2.4 * min(grow, 1.2))));
                        let sp = exp(-sd * sd * 0.28)
                            + exp(-abs(dy - (1.2 + r1 * 2.4)) * 1.35) * exp(-abs(fx) * 0.16) * 0.72
                            + exp(-abs(fx) * 1.35) * exp(-abs(dy - (1.2 + r1 * 2.4)) * 0.18) * 0.55;
                        star = clamp(sp, 0.0, 1.0) * tw * end_taper * 0.88;
                    }
                    let a = clamp((sheen + star) * (0.72 + 0.28 * inten), 0.0, 0.92);
                    let rgb = mix(vec3(0.80, 0.92, 1.0), vec3(0.40, 0.38, 0.74), self.light_mode);
                    return vec4(rgb * a, a);
                } else if (eff < 5.5) {
                    // 5: Fireflies — warm ambient moss glow + perched bioluminescent fireflies along rim
                    let grow = clamp(lvl * 0.85, 0.35, 1.40);
                    let base_glow = exp(-(dy * dy) / 5.2) * end_taper * 0.20 * min(grow, 1.15);
                    let cell_x = x_in / 58.0;
                    let cid = floor(cell_x);
                    let fx = (fract(cell_x) - 0.5) * 58.0;
                    let r1 = self.h21(vec2(cid, seed * 23.7));
                    let mut glow = base_glow;
                    let mut core_w = 0.0;
                    if (r1 >= 0.44) {
                        let px_c = fx - sin(t * 0.45 + cid * 4.1) * 10.0;
                        let py_c = dy - (3.2 + 2.8 * sin(t * 0.9 + cid * 2.3));
                        let d = length(vec2(px_c, py_c));
                        let sp = max(0.0, sin(t * (1.0 + r1 * 1.1) + cid * 5.2));
                        let pulse = 0.18 + 0.82 * (sp * sp * sp);
                        glow += (exp(-(d * d) / 42.0) * 0.52 + exp(-(d * d) / 4.8) * 0.92) * pulse * end_taper;
                        core_w = exp(-(d * d) / 6.5) * pulse;
                    }
                    let rgb = mix(vec3(1.0, 0.74, 0.18), vec3(1.0, 0.99, 0.90), clamp(core_w, 0.0, 1.0));
                    let a = clamp(glow * (0.75 + 0.25 * inten), 0.0, 0.94);
                    return vec4(rgb * a, a);
                } else if (eff < 6.5) {
                    // 6: Realistic Rain on Glass — razor-thin wet meniscus shimmer + optical refractive dew drops + fine mist splashes
                    let grow = clamp(lvl, 0.20, 1.45);
                    // Subtle optical wet meniscus hugging the glass edge (low opacity + moving specular sheen)
                    let shimmer = 0.65 + 0.35 * sin(x_in * 0.045 - t * 1.3 + seed * 3.1);
                    let wet_film = exp(-(dy * dy) / 1.45) * end_taper * 0.22 * shimmer * min(grow, 1.15);
                    let under_ao = smoothstep(-2.4, -0.3, dy) * smoothstep(0.4, -0.5, dy) * end_taper * 0.14 * min(grow, 1.0);

                    // Sparse transparent water droplets: dark refractive base + clear interior + bright Fresnel crescent
                    let cell_x = x_in / 34.0;
                    let cid = floor(cell_x);
                    let fx = (fract(cell_x) - 0.5) * 34.0;
                    let r1 = self.h21(vec2(cid, seed * 17.3));
                    let r2 = self.h21(vec2(cid + 9.1, seed * 7.7));
                    let mut drop_a = 0.0;
                    let mut drop_rgb = vec3(0.0, 0.0, 0.0);
                    if (r1 > 0.52 && grow > 0.18) {
                        let cx_off = (r2 - 0.5) * 10.0;
                        let br = (1.6 + (r1 - 0.52) * 3.2) * clamp(grow * 0.82, 0.55, 1.20);
                        let dx_b = (fx - cx_off) * 0.68;
                        let dy_b = dy - br * 0.32;
                        let d_b = length(vec2(dx_b, dy_b));
                        let inside = smoothstep(br, br * 0.58, d_b) * smoothstep(-0.6, 0.25, dy);
                        let fresnel_rim = smoothstep(br * 0.42, br * 0.92, d_b) * inside;
                        let spec_pt = smoothstep(br * 0.40, 0.0, length(vec2(dx_b + br * 0.34, dy_b - br * 0.34))) * inside;
                        let caust_bot = smoothstep(br * 0.95, br * 0.15, length(vec2(dx_b, dy + 0.55))) * smoothstep(0.4, -1.2, dy);
                        let clear_body = inside * 0.11;
                        let rim_a = fresnel_rim * 0.34 + spec_pt * 0.72;
                        let dark_c = mix(vec3(0.06, 0.12, 0.20), vec3(0.18, 0.28, 0.44), self.light_mode);
                        let light_c = mix(vec3(0.84, 0.94, 1.0), vec3(0.98, 0.99, 1.0), clamp(spec_pt * 1.4, 0.0, 1.0));
                        drop_a = clamp(clear_body + rim_a + caust_bot * 0.18, 0.0, 0.78);
                        drop_rgb = mix(dark_c, light_c, clamp((clear_body + rim_a) / max(drop_a, 0.001), 0.0, 1.0));
                    }

                    // Delicate micro-mist splash crowns springing off raindrop impacts
                    let s_cell = x_in / 64.0;
                    let sid = floor(s_cell);
                    let sx = (fract(s_cell) - 0.5) * 64.0;
                    let sr = self.h21(vec2(sid, seed * 29.3));
                    let life = fract(t * (1.15 + sr * 0.55) + sr * 7.3);
                    let mut splash = 0.0;
                    if (sr > 0.54 && life < 0.38) {
                        let u_s = life / 0.38;
                        let arch_y = (u_s * (1.0 - u_s)) * 26.0;
                        let spread = u_s * 11.5;
                        let d1 = length(vec2(sx - spread, dy - arch_y));
                        let d2 = length(vec2(sx + spread, dy - arch_y));
                        let d3 = length(vec2(sx * 0.45, dy - arch_y * 1.15));
                        let fade_s = (1.0 - u_s) * (1.0 - u_s);
                        splash = (smoothstep(1.35, 0.25, d1) + smoothstep(1.35, 0.25, d2) + smoothstep(1.1, 0.2, d3) * 0.6) * fade_s * 0.48;
                    }

                    let film_rgb = mix(vec3(0.82, 0.93, 1.0), vec3(0.32, 0.48, 0.70), self.light_mode);
                    let ao_rgb = mix(vec3(0.04, 0.08, 0.16), vec3(0.20, 0.30, 0.46), self.light_mode);
                    let mut out_a = clamp((wet_film + splash) * end_taper * (0.72 + 0.28 * inten), 0.0, 0.68);
                    let mut out_c = film_rgb * out_a;
                    if (under_ao > 0.002) {
                        out_c = out_c + ao_rgb * under_ao * (1.0 - out_a);
                        out_a = clamp(out_a + under_ao * (1.0 - out_a), 0.0, 0.72);
                    }
                    if (drop_a > 0.002) {
                        let da = drop_a * end_taper * (0.72 + 0.28 * inten);
                        out_c = drop_rgb * da + out_c * (1.0 - da);
                        out_a = clamp(da + out_a * (1.0 - da), 0.0, 0.80);
                    }
                    return vec4(out_c, out_a);
                } else {
                    // 7: Soft Bokeh — luminous warm optical rim-glow + perched mini bokeh pearls
                    let grow = clamp(lvl * 0.85, 0.35, 1.40);
                    let glow = exp(-(dy * dy) / 7.5) * end_taper * 0.34 * min(grow, 1.2);
                    let cell_x = x_in / 52.0;
                    let cid = floor(cell_x);
                    let fx = (fract(cell_x) - 0.5) * 52.0;
                    let r1 = self.h21(vec2(cid, seed * 31.1));
                    let mut orb = 0.0;
                    if (r1 > 0.38) {
                        let rad = (3.5 + r1 * 3.8) * min(grow, 1.25);
                        let d_o = length(vec2(fx, dy - rad * 0.55));
                        let breath = 0.72 + 0.28 * sin(t * 0.9 + cid * 2.1);
                        orb = (smoothstep(rad, rad * 0.45, d_o) * 0.35 + exp(-abs(d_o - rad * 0.82) * 1.4) * 0.32) * breath * end_taper;
                    }
                    let a = clamp((glow + orb) * (0.72 + 0.28 * inten), 0.0, 0.78);
                    let rgb = mix(self.accent.xyz, vec3(1.0, 0.95, 0.86), 0.50);
                    return vec4(rgb * a, a);
                }
            }
        }
    }

    pub FerricAmbientStage = {{FerricAmbientStage}} {
        width: Fill,
        height: Fill,
        draw_bg: {
            accent: #E86A2C
            zone0: #000000
            zone1: #000000
            zone2: #000000
            zone3: #000000
            has_zones: 0.0
            phase: 0.0
            mouse_x: 0.5
            mouse_y: 0.5
            hover_amt: 0.0
            acrylic_on: 0.0
            opacity: 1.0

            fn enrich_tone(self, c: vec3) -> vec3 {
                // Convert raw cover color into a lush, jewel-toned liquid aurora pigment (zero muddy gray/brown)
                let luma = dot(c, vec3(0.299, 0.587, 0.114));
                let boosted = clamp(mix(vec3(luma, luma, luma), c, 1.68), 0.0, 1.0);
                let peak = max(boosted.x, max(boosted.y, boosted.z));
                let lift = clamp(0.68 / max(peak, 0.18), 0.85, 2.1);
                return clamp(boosted * lift, 0.0, 1.0);
            }

            fn pixel(self) -> vec4 {
                let uv = self.pos;
                let t = self.phase;

                // Subtle organic liquid domain warp so color gradients flow like silk aurora
                let warp = vec2(
                    sin(uv.y * 3.1 + t * 0.22) * 0.055 + cos(uv.x * 2.4 - t * 0.17) * 0.035,
                    cos(uv.x * 2.8 + t * 0.19) * 0.055 + sin(uv.y * 2.2 + t * 0.15) * 0.035
                );
                let wuv = uv + warp;

                // 4 harmonious liquid palette pigments precomputed once on CPU (0 texture fetches/pixel!)
                let acc_pigment = self.enrich_tone(self.accent.xyz);
                let mut c0 = acc_pigment;
                let mut c1 = clamp(acc_pigment * 0.76 + vec3(0.05, 0.05, 0.07), 0.0, 1.0);
                let mut c2 = clamp(acc_pigment * 0.60 + vec3(0.04, 0.05, 0.07), 0.0, 1.0);
                let mut c3 = clamp(acc_pigment * 0.86 + vec3(0.04, 0.04, 0.05), 0.0, 1.0);

                if (self.has_zones > 0.5) {
                    c0 = mix(self.zone0.xyz, acc_pigment, 0.22);
                    c1 = mix(self.zone1.xyz, acc_pigment * 0.84, 0.18);
                    c2 = mix(self.zone2.xyz, acc_pigment * 0.74, 0.20);
                    c3 = mix(self.zone3.xyz, acc_pigment * 0.88, 0.18);
                }

                // 4 orbiting Gaussian liquid-mesh color orbs (studio concert-hall atmosphere)
                let p0 = vec2(0.22 + sin(t * 0.17) * 0.10, 0.30 + cos(t * 0.13) * 0.12);
                let p1 = vec2(0.74 + cos(t * 0.14) * 0.12, 0.24 + sin(t * 0.18) * 0.11);
                let p2 = vec2(0.28 + cos(t * 0.16) * 0.11, 0.78 + sin(t * 0.15) * 0.10);
                let p3 = vec2(0.78 + sin(t * 0.12) * 0.10, 0.74 + cos(t * 0.16) * 0.12);

                let d0 = length((wuv - p0) * vec2(1.05, 1.25));
                let d1 = length((wuv - p1) * vec2(0.95, 1.20));
                let d2 = length((wuv - p2) * vec2(1.05, 1.15));
                let d3 = length((wuv - p3) * vec2(0.95, 1.25));

                let w0 = exp(-d0 * d0 * 2.15) + 0.06;
                let w1 = exp(-d1 * d1 * 2.05) + 0.05;
                let w2 = exp(-d2 * d2 * 2.10) + 0.05;
                let w3 = exp(-d3 * d3 * 2.25) + 0.05;
                let w_sum = w0 + w1 + w2 + w3;
                let mesh = (c0 * w0 + c1 * w1 + c2 * w2 + c3 * w3) / w_sum;

                // Deep chromatic velvet base + rich luminous aurora ribbons (keeps lyrics side high-contrast!)
                let deep_base = mix(vec3(0.024, 0.026, 0.036), acc_pigment * 0.13, 0.72);
                let stage_energy = mix(0.46, 0.29, smoothstep(0.26, 0.68, uv.x));
                let mut col = mix(deep_base, mesh * 0.88, stage_energy);

                // Luminous behind-artwork bloom halo for depth separation
                let d_art = length((uv - vec2(0.22, 0.45)) * vec2(1.35, 1.15));
                let art_glow = exp(-d_art * d_art * 3.4) * 0.24;
                col += mix(c0, acc_pigment, 0.55) * art_glow;

                // Soft diagonal silk light sheen sweeping lazily across stage
                let ribbon = sin((uv.x * 2.2 + uv.y * 1.5) - t * 0.18) * 0.5 + 0.5;
                col += mix(c1, c3, uv.y) * (ribbon * ribbon * 0.065 * mix(1.0, 0.55, smoothstep(0.32, 0.78, uv.x)));

                // Subtle interactive mouse-tracked ambient spotlight
                let dm = length((uv - vec2(self.mouse_x, self.mouse_y)) * vec2(1.35, 1.0));
                let spot = exp(-dm * dm * 6.0) * 0.075 * self.hover_amt;
                let spot_col = mix(vec3(1.0, 0.98, 0.96), acc_pigment, 0.48);
                col += spot_col * spot;

                // Gentle cinema edge vignette (preserves lush corner color without going muddy)
                let dv = length((uv - vec2(0.46, 0.48)) * vec2(1.02, 1.15));
                let vig = clamp(1.0 - dv * dv * 0.34, 0.58, 1.0);
                col *= vig;

                // Micro-dither (1/255) using portable floor() to eliminate 8-bit gradient banding on HLSL/GLSL
                let px_seed = dot(floor(self.pos * self.rect_size), vec2(12.9898, 78.233));
                let raw_h = sin(px_seed) * 43758.5453;
                let dither = (raw_h - floor(raw_h) - 0.5) * (1.5 / 255.0);
                col += vec3(dither, dither, dither);

                let a = clamp(self.opacity, 0.0, 1.0);
                let rgb = clamp(col, 0.0, 1.0);
                return vec4(rgb * a, a);
            }
        }
    }

    pub FerricLyricsView = {{FerricLyricsView}} {
        width: Fill,
        height: Fill,
        compact: false,
        draw_pill: {
            accent: #E86A2C
            alpha: 0.0
            hover_mode: 0.0
            mouse_x: 0.5
            light_mode: 0.0
            fn pixel(self) -> vec4 {
                let sdf = Sdf2d::viewport(self.pos * self.rect_size);
                let ink = mix(vec3(1.0, 1.0, 1.0), vec3(0.05, 0.06, 0.10), self.light_mode);
                if self.hover_mode > 0.5 {
                    // Frosted interactive hover glass container with subtle pointer sheen
                    let w = max(self.rect_size.x - 1.0, 2.0);
                    let h = max(self.rect_size.y - 1.0, 2.0);
                    let hr = min(13.0, min(w, h) * 0.24);
                    sdf.box(0.5, 0.5, w, h, hr);
                    let dx = self.pos.x - self.mouse_x;
                    let sheen = exp(-dx * dx * 7.5) * 0.048;
                    let fill_a = (0.072 + sheen + 0.03 * self.light_mode) * self.alpha;
                    sdf.fill_keep(vec4(ink, fill_a));
                    sdf.stroke(vec4(ink, (0.115 + 0.06 * self.light_mode) * self.alpha), 1.0);
                    return sdf.result;
                }
                let r = min(8.0, min(self.rect_size.x, self.rect_size.y) * 0.24);
                sdf.box(0.0, 0.0, self.rect_size.x, self.rect_size.y, r);
                let fill_col = vec4(self.accent.xyz, 0.13 * self.alpha);
                sdf.fill_keep(fill_col);
                sdf.stroke(vec4(self.accent.xyz, 0.24 * self.alpha), 1.0);
                let bar_h = max(self.rect_size.y - 12.0, 4.0);
                sdf.box(4.0, 6.0, 3.0, bar_h, 0.72);
                sdf.fill(vec4(self.accent.xyz, 0.92 * self.alpha));
                return sdf.result;
            }
        }
        draw_line: {
            color: #FFFFFF,
            blur_amt: 0.0,
            glow_amt: 0.0,
            accent_col: #E86A2C,
            text_style: <THEME_FONT_DISPLAY> {
                font_size: 19.5,
                line_spacing: 1.22
            }
            fn pixel(self) -> vec4 {
                let dxt = length(dFdx(self.t));
                let dyt = length(dFdy(self.t));
                if (self.texture_index == 0) {
                    let base_scale = max((dxt + dyt) * self.grayscale_atlas_size.x * 0.5, 0.001);
                    let blur = clamp(self.blur_amt, 0.0, 1.0);
                    let span = max(self.t_max - self.t_min, vec2(0.0001, 0.0001));
                    let uv_norm = (self.t.xy - self.t_min) / span;
                    let edge_d = min(min(uv_norm.x, 1.0 - uv_norm.x), min(uv_norm.y, 1.0 - uv_norm.y));
                    let quad_fade = smoothstep(0.0, 0.18, edge_d);
                    let s_sharp = self.sdf(base_scale, self.t.xy);
                    // Pure continuous optical SDF softening strictly attenuated before glyph quad bounds (zero boxy squares!)
                    let mut s = s_sharp;
                    if (blur > 0.01) {
                        let soft_scale = base_scale * (1.0 + blur * 1.95);
                        let s_soft = self.sdf(soft_scale, self.t.xy) * quad_fade;
                        s = mix(s_sharp, s_soft * (1.0 - blur * 0.22), blur);
                    }
                    let c = self.get_color();
                    return s * vec4(c.rgb * c.a, c.a);
                } else {
                    let c = sample2d(self.color_texture, self.t);
                    return vec4(c.rgb * c.a, c.a);
                }
            }
        }
        draw_active: {
            color: #FFFFFF,
            blur_amt: 0.0,
            glow_amt: 0.0,
            accent_col: #E86A2C,
            text_style: <THEME_FONT_DISPLAY> {
                font_size: 20.5,
                line_spacing: 1.20
            }
            fn pixel(self) -> vec4 {
                let dxt = length(dFdx(self.t));
                let dyt = length(dFdy(self.t));
                if (self.texture_index == 0) {
                    let base_scale = max((dxt + dyt) * self.grayscale_atlas_size.x * 0.5, 0.001);
                    let span = max(self.t_max - self.t_min, vec2(0.0001, 0.0001));
                    let uv_norm = (self.t.xy - self.t_min) / span;
                    let edge_d = min(min(uv_norm.x, 1.0 - uv_norm.x), min(uv_norm.y, 1.0 - uv_norm.y));
                    let quad_fade = smoothstep(0.0, 0.18, edge_d);
                    let mut s = self.sdf(base_scale, self.t.xy);
                    let mut c = self.get_color();
                    if (self.glow_amt > 0.01) {
                        let halo = clamp(((sample2d(self.grayscale_texture, self.t.xy).x - (1.0 - self.cutoff)) * self.radius / (base_scale * 2.1) + 0.5), 0.0, 1.0);
                        let halo_a = halo * 0.22 * self.glow_amt * quad_fade;
                        if (halo_a > s) {
                            let aura_rgb = mix(vec3(1.0, 1.0, 1.0), self.accent_col.xyz, 0.42);
                            let mix_t = clamp((halo_a - s) / max(halo_a, 0.001), 0.0, 1.0);
                            c = vec4(mix(c.rgb, aura_rgb, mix_t), c.a);
                            s = halo_a;
                        }
                    }
                    return s * vec4(c.rgb * c.a, c.a);
                } else {
                    let c = sample2d(self.color_texture, self.t);
                    return vec4(c.rgb * c.a, c.a);
                }
            }
        }
        draw_ts: {
            color: #FFFFFF88,
            text_style: <THEME_FONT_MEDIUM> {
                font_size: 8.5,
                line_spacing: 1.0
            }
        }
    }

    pub FerricStreakFlame = {{FerricStreakFlame}} {
        width: 24,
        height: 24,
        draw_bg: {
            anim_t: 0.0
            tier: 1.0
            burst: 0.0
            shockwave: 0.0
            intro: 1.0

            fn smin(self, a: float, b: float, k: float) -> float {
                let h = clamp(0.5 + 0.5 * (b - a) / max(k, 0.0001), 0.0, 1.0);
                return mix(b, a, h) - k * h * (1.0 - h);
            }

            fn smax(self, a: float, b: float, k: float) -> float {
                return -self.smin(-a, -b, k);
            }

            fn sd_flame_lick(
                self,
                p: vec2,
                base_x: float,
                base_y: float,
                height: float,
                max_r: float,
                lean: float,
                s_curl: float,
                ripple_amp: float,
                t: float,
                phase: float
            ) -> float {
                let h_safe = max(height, 0.05);
                let u = clamp((p.y - base_y) / h_safe, 0.0, 1.0);
                let u_s = clamp(u, 0.0001, 0.9999);
                // Upward-racing living flame waves along spine and silhouette edges
                let wave_spine = ripple_amp
                    * sin(u * 7.8 - t * 6.0 + phase)
                    * pow(u_s, 1.15);
                let wave_edge = ripple_amp * 0.78
                    * sin(u * 10.8 - t * 7.0 + phase * 1.7 + p.x * 3.0)
                    * sin(u * 3.14159265);
                let spine_x = base_x
                    + lean * pow(u_s, 1.45)
                    + s_curl * sin(u * 3.45) * u
                    + wave_spine;
                let w_env = max(
                    max_r * sin(pow(u_s, 0.56) * 3.14159265) * (1.0 - 0.14 * u) + wave_edge,
                    0.004
                );
                let d_spine = (lean * 1.45 * pow(max(u, 0.01), 0.45)
                    + s_curl * (sin(u * 3.45) + u * 3.45 * cos(u * 3.45)))
                    / h_safe;
                let slope_corr = 1.0 / sqrt(1.0 + 0.32 * d_spine * d_spine);
                let d_side = (abs(p.x - spine_x) - w_env) * slope_corr;
                let d_below = length(vec2(p.x - base_x, p.y - base_y)) - 0.01;
                let mut d = mix(d_side, d_below, step(p.y, base_y));
                let d_bottom = length(vec2(p.x - base_x, p.y - (base_y + max_r * 0.80))) - max_r * 0.94;
                d = self.smin(d, d_bottom, 0.065);
                d = self.smax(d, (p.y - (base_y + h_safe)) * 0.92, 0.020);
                d = self.smax(d, base_y - max_r * 0.14 - p.y, 0.030);
                return d;
            }

            fn gleam_star(self, p: vec2, cx: float, cy: float, sr: float) -> float {
                let dx = abs(p.x - cx);
                let dy = abs(p.y - cy);
                let s_safe = max(sr, 0.006);
                let r_eu = sqrt(dx * dx + dy * dy);
                let ny = dy / (s_safe * 0.095);
                let nx = dx / (s_safe * 0.095);
                let nc = r_eu / (s_safe * 0.24);
                let ray_h = exp(-(ny * ny)) * (1.0 - smoothstep(0.0, s_safe, dx));
                let ray_v = exp(-(nx * nx)) * (1.0 - smoothstep(0.0, s_safe, dy));
                let core_gl = exp(-(nc * nc));
                return clamp(max(max(ray_h, ray_v) * 0.84, core_gl), 0.0, 1.0);
            }

            fn pixel(self) -> vec4 {
                let min_d = max(min(self.rect_size.x, self.rect_size.y), 1.0);
                let is_mini = step(self.rect_size.x, 42.0);
                let p_raw = (self.pos - 0.5) * 2.0 * (self.rect_size / min_d);
                let edge_fade = 1.0 - smoothstep(0.76, 0.99, max(abs(p_raw.x), abs(p_raw.y)));
                if (edge_fade <= 0.001) {
                    return vec4(0.0, 0.0, 0.0, 0.0);
                }

                let t = self.anim_t;
                let tr = self.tier;
                let b = clamp(self.burst, 0.0, 1.0);
                let sw = clamp(self.shockwave, 0.0, 1.0);
                let lit = step(0.5, tr);
                let t_live = t * lit;

                // Spring-overshoot ignition bloom on modal open
                let it = clamp(self.intro, 0.0, 1.0);
                let inv_it = 1.0 - it;
                let spring_s = mix(0.28, 1.0, 1.0 - inv_it * inv_it * inv_it)
                    + sin(it * 3.14159265) * 0.14 * inv_it;
                let scale_f = mix(1.0, 0.82, is_mini);
                let p = vec2(p_raw.x, -p_raw.y) * (scale_f / max(spring_s, 0.25));
                let aa = (2.0 * scale_f) / min_d;

                let sw1 = sin(t_live * 3.0) * lit;
                let sw2 = sin(t_live * 5.0 + 0.9) * lit;
                let sw3 = cos(t_live * 4.0 + 1.7) * lit;
                let pulse = (0.5 + 0.5 * sin(t_live * 3.5)) * lit;
                let rip = lit;

                // 6-tier Full-HD roaring palettes (synchronized 1:1 with Android AGSL)
                let mut core_c = vec3(0.88, 0.91, 0.96);
                let mut mt_c   = vec3(0.72, 0.76, 0.82);
                let mut mb_c   = vec3(0.48, 0.52, 0.59);
                let mut ot_c   = vec3(0.42, 0.46, 0.54);
                let mut ob_c   = vec3(0.22, 0.25, 0.32);
                let mut glow_c = vec3(0.40, 0.44, 0.54);

                if (tr >= 0.5 && tr < 1.5) {
                    // Tier 1 (1-9d): Ember Spark
                    core_c = vec3(1.00, 0.99, 0.88);
                    mt_c   = vec3(1.00, 0.86, 0.24);
                    mb_c   = vec3(1.00, 0.44, 0.08);
                    ot_c   = vec3(1.00, 0.30, 0.06);
                    ob_c   = vec3(0.76, 0.09, 0.04);
                    glow_c = vec3(1.00, 0.46, 0.10);
                } else if (tr >= 1.5 && tr < 2.5) {
                    // Tier 2 (10-49d): Solar Blaze
                    core_c = vec3(1.00, 1.00, 0.94);
                    mt_c   = vec3(1.00, 0.92, 0.34);
                    mb_c   = vec3(1.00, 0.34, 0.08);
                    ot_c   = vec3(1.00, 0.16, 0.14);
                    ob_c   = vec3(0.66, 0.03, 0.16);
                    glow_c = vec3(1.00, 0.28, 0.12);
                } else if (tr >= 2.5 && tr < 3.5) {
                    // Tier 3 (50-99d): Cobalt Plasma
                    core_c = vec3(0.95, 1.00, 1.00);
                    mt_c   = vec3(0.54, 0.97, 1.00);
                    mb_c   = vec3(0.12, 0.60, 1.00);
                    ot_c   = vec3(0.10, 0.44, 1.00);
                    ob_c   = vec3(0.05, 0.14, 0.74);
                    glow_c = vec3(0.18, 0.70, 1.00);
                } else if (tr >= 3.5 && tr < 4.5) {
                    // Tier 4 (100-499d): Amethyst Nova
                    core_c = vec3(1.00, 0.97, 1.00);
                    mt_c   = vec3(0.96, 0.68, 1.00);
                    mb_c   = vec3(0.78, 0.26, 0.98);
                    ot_c   = vec3(0.62, 0.14, 0.96);
                    ob_c   = vec3(0.28, 0.05, 0.68);
                    glow_c = vec3(0.76, 0.34, 1.00);
                } else if (tr >= 4.5 && tr < 5.5) {
                    // Tier 5 (500-999d): Aurora Sovereign
                    core_c = vec3(0.94, 1.00, 0.98);
                    mt_c   = vec3(0.54, 1.00, 0.84);
                    mb_c   = vec3(0.08, 0.82, 0.56);
                    ot_c   = vec3(0.04, 0.66, 0.48);
                    ob_c   = vec3(0.01, 0.28, 0.30);
                    glow_c = vec3(0.10, 0.86, 0.62);
                } else if (tr >= 5.5) {
                    // Tier 6 (1000d+): Eternal Prism
                    let sh1 = 0.5 + 0.5 * sin(t_live * 2.0 + p.y * 2.4 + p.x * 1.2);
                    let sh2 = 0.5 + 0.5 * sin(t_live * 2.0 - p.x * 2.2 + 2.094);
                    core_c = vec3(1.00, 1.00, 1.00);
                    mt_c   = mix(vec3(0.68, 0.97, 1.00), vec3(0.98, 0.82, 1.00), sh1 * 0.45);
                    mb_c   = mix(vec3(1.00, 0.84, 0.38), vec3(0.46, 0.92, 1.00), sh2 * 0.45);
                    ot_c   = mix(vec3(0.96, 0.36, 0.76), vec3(0.66, 0.40, 1.00), sh1 * 0.45);
                    ob_c   = mix(vec3(0.44, 0.20, 0.96), vec3(0.92, 0.22, 0.60), sh2 * 0.45);
                    glow_c = mix(vec3(0.48, 0.82, 1.00), vec3(1.00, 0.44, 0.80), sh2);
                }

                // === FULL-HD ROARING DYNAMIC MULTI-LICK FLAME SILHOUETTE ===
                let h_b = 1.0 + 0.055 * pulse + 0.11 * b;
                let d_main = self.sd_flame_lick(
                    p, 0.02, -0.58, 1.32 * h_b, 0.40,
                    0.04 + 0.075 * sw1, 0.16 + 0.048 * sw2, 0.042 * rip, t_live, 0.0
                );
                let d_left = self.sd_flame_lick(
                    p, -0.10, -0.54, 0.82 * h_b, 0.24,
                    -0.24 - 0.052 * sw2, -0.10 + 0.025 * sw3, 0.036 * rip, t_live, 1.6
                );
                let mut d_outer = self.smin(d_main, d_left, 0.095);

                if (tr >= 1.5) {
                    let d_right = self.sd_flame_lick(
                        p, 0.14, -0.52, 0.80 * h_b, 0.22,
                        0.26 + 0.052 * sw1, 0.10 - 0.025 * sw3, 0.034 * rip, t_live, 2.9
                    );
                    d_outer = self.smin(d_outer, d_right, 0.090);
                }
                if (tr >= 2.5) {
                    let d_spear = self.sd_flame_lick(
                        p, -0.08, -0.32, 0.84 * h_b, 0.15,
                        -0.28 - 0.045 * sw1, -0.06 + 0.02 * sw2, 0.030 * rip, t_live, 4.1
                    );
                    d_outer = self.smin(d_outer, d_spear, 0.085);
                }
                if (tr >= 4.5) {
                    let d_wing = self.sd_flame_lick(
                        p, 0.10, -0.28, 0.86 * h_b, 0.14,
                        0.30 + 0.045 * sw2, 0.08 - 0.02 * sw1, 0.030 * rip, t_live, 5.2
                    );
                    d_outer = self.smin(d_outer, d_wing, 0.085);
                }

                // Vivid 2-tongue sculpted inner mid-flame dancing independently
                let d_mid_m = self.sd_flame_lick(
                    p, 0.00, -0.55, 0.96 * h_b, 0.28,
                    0.02 + 0.055 * sw2, 0.08 + 0.03 * sw3, 0.032 * rip, t_live, 0.7
                );
                let d_mid_l = self.sd_flame_lick(
                    p, -0.06, -0.52, 0.56 * h_b, 0.16,
                    -0.15 - 0.032 * sw1, -0.05, 0.024 * rip, t_live, 2.2
                );
                let d_mid = self.smin(d_mid_m, d_mid_l, 0.075);

                // Blazing incandescent inner heart
                let d_core = self.sd_flame_lick(
                    p, 0.00, -0.54, 0.62 * h_b, 0.17,
                    0.01 + 0.040 * sw3, 0.03 + 0.02 * sw1, 0.022 * rip, t_live, 1.3
                );

                // Razor-sharp Full-HD antialiased vector contours (zero blurry fog)
                let m_outer = clamp(0.5 - d_outer / aa, 0.0, 1.0) * edge_fade;
                let m_mid = clamp(0.5 - d_mid / (aa * 2.1), 0.0, 1.0) * m_outer;
                let m_core = clamp(0.5 - d_core / (aa * 1.9), 0.0, 1.0) * m_outer;

                // 3D depth shading + directional rim catchlight (v * v only, never pow(signed, 2.0)!)
                let gy = clamp((p.y + 0.62) / 1.32, 0.0, 1.0);
                let bevel = smoothstep(0.0, 0.20, -d_outer);
                let rv = (d_outer + 0.022) / 0.030;
                let rim_band = exp(-(rv * rv));
                let rim_dir = clamp(0.60 - p.x * 0.45 + p.y * 0.35, 0.0, 1.0);
                let rim = rim_band * rim_dir;

                let outer_col = mix(ob_c, ot_c, gy) * (0.84 + 0.22 * bevel)
                    + mix(mt_c, core_c, 0.45) * rim * 0.48;

                let gy_m = clamp((p.y + 0.58) / 0.96, 0.0, 1.0);
                let mid_bevel = smoothstep(0.0, 0.15, -d_mid);
                let mid_col = mix(mb_c, mt_c, gy_m) * (0.90 + 0.15 * mid_bevel);

                let gy_c = clamp((p.y + 0.56) / 0.62, 0.0, 1.0);
                let core_col = mix(mix(mt_c, core_c, 0.72), core_c, gy_c);

                let mut col = mix(outer_col, mid_col, m_mid * 0.94);
                col = mix(col, core_col, m_core * 0.96);

                // Gliding specular highlight sheen (strict v * v, safe in DX11 HLSL)
                let sx_n = (p.x + 0.11) / 0.14;
                let sy_n = (p.y + 0.14 - sin(t_live * 2.0) * 0.05) / 0.30;
                let spec = exp(-(sx_n * sx_n + sy_n * sy_n) * 2.6) * (0.22 + 0.14 * b) * m_outer;
                col = clamp(col + core_c * spec, 0.0, 1.0);

                // Soft radial bloom aura behind flame
                let halo_d = length(vec2(p.x * 1.04, (p.y + 0.06) * 0.94));
                let halo = exp(-(halo_d * halo_d) * (3.8 - 0.7 * b)) * (0.46 * lit + 0.08 + 0.34 * b) * edge_fade;
                let mut add_rgb = glow_c * halo * (1.0 - m_outer * 0.65);

                // Crisp gleaming starlight flares + rising micro-embers (hero size only)
                if (lit > 0.5 && is_mini < 0.5) {
                    let tw1 = 0.74 + 0.26 * sin(t_live * 3.0);
                    let tw2 = 0.74 + 0.26 * sin(t_live * 3.5 + 1.9);
                    let tw3 = 0.74 + 0.26 * sin(t_live * 2.5 + 3.8);
                    let mut sp = self.gleam_star(p, -0.48, 0.42 + 0.04 * sin(t_live * 2.0), 0.14 * tw1);
                    sp = max(sp, self.gleam_star(p, 0.44, 0.52 + 0.04 * cos(t_live * 2.0), 0.12 * tw2));
                    sp = max(sp, self.gleam_star(p, 0.50, -0.06 + 0.03 * sin(t_live * 2.5), 0.095 * tw3));
                    if (tr >= 3.5) {
                        let tw4 = 0.74 + 0.26 * sin(t_live * 4.0 + 4.7);
                        let tw5 = 0.74 + 0.26 * sin(t_live * 3.0 + 0.8);
                        sp = max(sp, self.gleam_star(p, -0.56, -0.08 + 0.03 * cos(t_live * 1.5), 0.11 * tw4));
                        sp = max(sp, self.gleam_star(p, 0.04, 0.82 + 0.03 * sin(t_live * 2.0), 0.13 * tw5));
                    }
                    add_rgb = add_rgb + mix(mt_c, core_c, 0.75) * sp * (0.95 + 0.25 * b) * edge_fade;

                    // 3 rising glowing micro-sparks lifting off the roaring tips
                    for k in 0..3 {
                        let fk = float(k);
                        let raw_p = t_live * 0.4774648 + fk * 0.3333;
                        let life = raw_p - floor(raw_p);
                        let sp_x = sin(fk * 2.5 + t_live * 1.5) * (0.24 + 0.14 * life) + 0.04 * sw1;
                        let sp_y = 0.08 + life * 0.78;
                        let sp_d = length(p - vec2(sp_x, sp_y));
                        let sp_r = 0.024 * (1.0 - life * 0.60);
                        let rn = sp_d / max(sp_r, 0.005);
                        let sp_vis = sin(life * 3.14159265) * exp(-(rn * rn) * 1.8);
                        add_rgb = add_rgb + mix(mt_c, core_c, 0.55) * sp_vis * 0.85 * edge_fade;
                    }
                }

                // Cinematic TikTok shockwave ring + erupting radial starburst on modal ignition / tap
                if (sw > 0.005 && sw < 0.995) {
                    let dist = length(p_raw);
                    let sw_ease = 1.0 - pow(max(1.0 - sw, 0.0001), 2.2);
                    let ring_r1 = 0.14 + 0.72 * sw_ease;
                    let ring_r2 = 0.08 + 0.58 * sw_ease;
                    let fade_sw = (1.0 - sw) * (1.0 - sw * 0.35);
                    let dr1 = (dist - ring_r1) * 28.0;
                    let dr2 = (dist - ring_r2) * 20.0;
                    let r1 = exp(-(dr1 * dr1)) * fade_sw;
                    let r2 = exp(-(dr2 * dr2)) * fade_sw * 0.55;
                    add_rgb = add_rgb + core_c * r1 * 1.15 + mt_c * r2 * 0.85;
                    for j in 0..14 {
                        let fj = float(j);
                        let ang = fj * 0.44879895 + sw * 0.32;
                        let m3 = fj - floor(fj / 3.0) * 3.0;
                        let m2 = fj - floor(fj * 0.5) * 2.0;
                        let sp_r = 0.12 + (0.58 + m3 * 0.09) * sw_ease;
                        let sp_p = vec2(cos(ang) * sp_r, sin(ang) * sp_r + sw * 0.10);
                        let sd = length(vec2(p_raw.x, -p_raw.y) - sp_p);
                        let sa = exp(-sd * sd * 360.0) * fade_sw;
                        add_rgb = add_rgb + mix(mt_c, core_c, m2) * sa * 1.2;
                    }
                }

                // True valid premultiplied alpha (rgb <= a): razor-sharp Full-HD flame + luminous glow halo
                let intro_a = clamp(it * 1.35, 0.0, 1.0);
                let add_f = add_rgb * edge_fade;
                let max_add = max(add_f.x, max(add_f.y, add_f.z));
                let out_a = clamp(max(m_outer, max_add * 0.92) * intro_a, 0.0, 1.0);
                let pm_rgb = min((col * m_outer + add_f) * intro_a, vec3(out_a, out_a, out_a));
                return vec4(clamp(pm_rgb, 0.0, 1.0), out_a);
            }
        }
    }

    pub FerricCoverArt = {{FerricCoverArt}} {
        width: 48,
        height: 48,
        draw_bg: {
            texture image: texture2d
            accent: #E86A2C
            uniform fallback_col: #1C1D24
            uniform border_col: #2A2C38

            fn pixel(self) -> vec4 {
                let p = self.pos * self.rect_size;
                let sdf = Sdf2d::viewport(p);
                let c = self.rect_size * 0.5;
                let min_dim = min(self.rect_size.x, self.rect_size.y);

                if (self.circle > 0.5) {
                    sdf.circle(c.x, c.y, min_dim * 0.5 - 0.5);
                } else {
                    let r = min(self.radius * 0.5, min_dim * 0.22);
                    sdf.box(0.5, 0.5, self.rect_size.x - 1.0, self.rect_size.y - 1.0, r);
                }

                let mut rgb = self.fallback_col.xyz;
                if (self.has_image > 0.5) {
                    let box_aspect = self.rect_size.x / max(self.rect_size.y, 1.0);
                    let mut uv = self.pos;
                    // Smooth interactive zoom + cursor-tracked micro-parallax on cover hover
                    if (self.hover > 0.005) {
                        if (self.hero > 0.5) {
                            let zoom_s = mix(1.0, 0.962, self.hover);
                            let par = (vec2(self.hover_x, self.hover_y) - 0.5) * (0.022 * self.hover);
                            uv = (uv - 0.5) * zoom_s + 0.5 - par;
                        } else {
                            let zoom_s = mix(1.0, 0.968, self.hover);
                            uv = (uv - 0.5) * zoom_s + 0.5;
                        }
                    }
                    if (self.img_aspect > box_aspect) {
                        let scale = box_aspect / max(self.img_aspect, 0.01);
                        uv.x = (uv.x - 0.5) * scale + 0.5;
                    } else {
                        let scale = max(self.img_aspect, 0.01) / max(box_aspect, 0.01);
                        uv.y = (uv.y - 0.5) * scale + 0.5;
                    }
                    let sampled = sample2d(self.image, clamp(uv, vec2(0.002, 0.002), vec2(0.998, 0.998)));
                    rgb = sampled.xyz;
                } else {
                    // Subtle obsidian placeholder with gentle sheen while cover loads
                    let sheen = clamp(1.0 - (self.pos.x * 0.55 + self.pos.y * 0.75), 0.0, 1.0);
                    rgb = self.fallback_col.xyz + self.accent.xyz * (0.06 + 0.07 * sheen);
                }

                if (self.hover > 0.01) {
                    if (self.hero > 0.5) {
                        let dg = length(self.pos - vec2(self.hover_x, self.hover_y));
                        let glare = exp(-dg * dg * 4.5) * 0.14 * self.hover;
                        rgb = mix(rgb, vec3(1.0, 1.0, 1.0), glare);
                    } else {
                        rgb = mix(rgb, vec3(1.0, 1.0, 1.0), 0.06 * self.hover);
                    }
                }

                let is_large = smoothstep(64.0, 96.0, min_dim);
                if (self.playing > 0.5) {
                    rgb = mix(rgb, vec3(0.035, 0.040, 0.060), mix(0.42, 0.0, is_large));
                }

                sdf.fill_keep(vec4(clamp(rgb, 0.0, 1.0), 1.0));
                let mut rim_col = mix(self.border_col, vec4(self.accent.xyz, 0.75), self.playing);
                if (self.hero > 0.5) {
                    rim_col = mix(vec4(1.0, 1.0, 1.0, 0.12), vec4(1.0, 1.0, 1.0, 0.30), self.hover);
                }
                sdf.stroke(rim_col, 1.0);

                let mut out_col = sdf.result;
                if (self.playing > 0.5 && out_col.w > 0.004) {
                    let mut eq_rgb = out_col.xyz / max(out_col.w, 0.001);
                    let pad = clamp(min_dim * 0.075, 7.0, 12.0);
                    let pill_w = clamp(min_dim * 0.28, 28.0, 38.0);
                    let pill_h = clamp(min_dim * 0.20, 20.0, 26.0);
                    let pill_r = pill_h * 0.5;
                    let eq_c = mix(
                        c,
                        vec2(
                            self.rect_size.x - pad - pill_w * 0.5,
                            self.rect_size.y - pad - pill_h * 0.5
                        ),
                        is_large
                    );
                    if (is_large > 0.01) {
                        let q = vec2(
                            abs(p.x - eq_c.x) - (pill_w * 0.5 - pill_r),
                            abs(p.y - eq_c.y) - (pill_h * 0.5 - pill_r)
                        );
                        let q_pos = vec2(max(q.x, 0.0), max(q.y, 0.0));
                        let d_pill = length(q_pos) + min(max(q.x, q.y), 0.0) - pill_r;
                        // Subtle drop shadow + compact frosted pill tucked in bottom-right corner
                        let sh = exp(-max(d_pill, 0.0) * 0.22) * 0.28 * is_large;
                        eq_rgb = mix(eq_rgb, vec3(0.02, 0.025, 0.04), sh);

                        let pill_mask = (1.0 - smoothstep(-0.75, 0.85, d_pill)) * is_large;
                        if (pill_mask > 0.002) {
                            let glass_base = mix(eq_rgb * 0.42, vec3(0.055, 0.064, 0.092), 0.72);
                            let top_t = clamp(1.0 - (p.y - (eq_c.y - pill_r)) / max(pill_h, 1.0), 0.0, 1.0);
                            let sheen = top_t * top_t * 0.14;
                            eq_rgb = mix(eq_rgb, clamp(glass_base + vec3(sheen, sheen, sheen), 0.0, 1.0), pill_mask * 0.82);
                        }
                        let pill_rim = (1.0 - smoothstep(0.15, 1.15, abs(d_pill))) * is_large;
                        if (pill_rim > 0.002) {
                            eq_rgb = mix(eq_rgb, vec3(1.0, 1.0, 1.0), pill_rim * 0.22);
                        }
                    }

                    // 4 slim analytical-capsule studio equalizer bars (exact semicircle caps, zero pointy tips)
                    let eq_span = mix(min_dim * 0.56, pill_h * 0.72, is_large);
                    let bw = clamp(eq_span * 0.14, 1.9, 3.2);
                    let gap = clamp(eq_span * 0.13, 1.6, 2.8);
                    let cap_r = bw * 0.5;
                    let step = bw + gap;
                    let max_h = mix(eq_span * 0.92, pill_h * 0.62, is_large);
                    let min_h = max(bw * 1.10, max_h * 0.22);
                    let base_y = eq_c.y + max_h * 0.50;
                    let t = self.eq_time;
                    let energy = clamp(0.45 + 0.55 * self.level, 0.34, 1.0);

                    let w0 = pow(clamp(0.5 + 0.5 * (0.64 * sin(t * 5.6 + 0.3) + 0.36 * sin(t * 9.1 + 1.7)), 0.0, 1.0), 1.12);
                    let w1 = pow(clamp(0.5 + 0.5 * (0.58 * sin(t * 7.2 + 2.1) + 0.42 * sin(t * 11.4 + 0.5)), 0.0, 1.0), 1.10);
                    let w2 = pow(clamp(0.5 + 0.5 * (0.60 * sin(t * 6.4 + 4.1) + 0.40 * sin(t * 10.3 + 2.9)), 0.0, 1.0), 1.10);
                    let w3 = pow(clamp(0.5 + 0.5 * (0.62 * sin(t * 5.9 + 5.4) + 0.38 * sin(t * 9.8 + 1.1)), 0.0, 1.0), 1.14);

                    let h0 = max(min_h, max_h * (0.24 + 0.62 * w0 * energy));
                    let h1 = max(min_h, max_h * (0.34 + 0.66 * w1 * energy));
                    let h2 = max(min_h, max_h * (0.30 + 0.66 * w2 * energy));
                    let h3 = max(min_h, max_h * (0.22 + 0.58 * w3 * energy));

                    let x0 = eq_c.x - 1.5 * step;
                    let x1 = eq_c.x - 0.5 * step;
                    let x2 = eq_c.x + 0.5 * step;
                    let x3 = eq_c.x + 1.5 * step;

                    let y_bot = base_y - cap_r;
                    let d0 = length(vec2(p.x - x0, p.y - clamp(p.y, base_y - h0 + cap_r, y_bot))) - cap_r;
                    let d1 = length(vec2(p.x - x1, p.y - clamp(p.y, base_y - h1 + cap_r, y_bot))) - cap_r;
                    let d2 = length(vec2(p.x - x2, p.y - clamp(p.y, base_y - h2 + cap_r, y_bot))) - cap_r;
                    let d3 = length(vec2(p.x - x3, p.y - clamp(p.y, base_y - h3 + cap_r, y_bot))) - cap_r;
                    let d_min = min(min(d0, d1), min(d2, d3));

                    let glow = exp(-max(d_min, 0.0) * 0.52) * mix(0.16, 0.10, is_large);
                    let glow_col = mix(vec3(1.0, 1.0, 1.0), self.accent.xyz, 0.45);
                    eq_rgb = clamp(eq_rgb + glow_col * glow, 0.0, 1.0);

                    let bar_mask = 1.0 - smoothstep(-0.55, 0.65, d_min);
                    if (bar_mask > 0.002) {
                        let grad_t = clamp((base_y - p.y) / max(max_h, 1.0), 0.0, 1.0);
                        let base_tint = mix(vec3(0.92, 0.95, 1.0), self.accent.xyz, 0.30);
                        let bar_col = mix(base_tint, vec3(1.0, 1.0, 1.0), smoothstep(0.0, 0.70, grad_t));
                        eq_rgb = mix(eq_rgb, bar_col, bar_mask);
                    }

                    out_col = vec4(eq_rgb * out_col.w, out_col.w);
                }

                let a = clamp(self.opacity, 0.0, 1.0);
                return out_col * a;
            }
        }
    }

    pub FerricPlayBtn = {{FerricPlayBtn}} {
        width: 36,
        height: 36,
        draw_bg: {
            uniform accent_col: #F4F4F7
            uniform accent_hover: #FFFFFF
            uniform accent_down: #D8DAE4
            uniform aura_col: #FFFFFF
            uniform glyph_col: #0E0F13

            fn pixel(self) -> vec4 {
                let p = self.pos * self.rect_size;
                let sdf = Sdf2d::viewport(p);
                let c = self.rect_size * 0.5;
                let base_r = min(c.x, c.y) - 2.0;

                let h = self.hover * self.hover * (3.0 - 2.0 * self.hover);
                let d = self.down * self.down * (3.0 - 2.0 * self.down);
                let p_t = clamp(self.playing, 0.0, 1.0);

                // Subtle calm outer glow strictly on hover (zero ballooning pop on click)
                let aura_a = 0.11 * h;
                if (aura_a > 0.005) {
                    sdf.circle(c.x, c.y, base_r + 1.4 * h);
                    sdf.fill(vec4(self.aura_col.xyz, aura_a));
                }

                // Calm monotonic scale: gentle lift on hover, subtle press settle on down
                let r = base_r + 0.55 * h - 0.65 * d;
                sdf.circle(c.x, c.y, r);
                sdf.fill(mix(mix(self.accent_col, self.accent_hover, h), self.accent_down, d));

                let gs = 1.0 + 0.025 * h - 0.035 * d;
                if (p_t >= 0.5) {
                    let s_in = clamp((p_t - 0.5) * 2.0, 0.0, 1.0);
                    let ease = 1.0 - pow(1.0 - s_in, 3.0);
                    let bw = mix(2.2, 3.3, ease) * gs;
                    let bh = mix(8.6, 11.6, ease) * gs;
                    let sep = mix(1.1, 1.5, ease) * gs;
                    let lx = c.x - sep - bw;
                    let rx = c.x + sep;
                    let ty = c.y - bh * 0.5;
                    let bar_r = min(0.8, bw * 0.24);
                    sdf.box(lx, ty, bw, bh, bar_r);
                    sdf.box(rx, ty, bw, bh, bar_r);
                    sdf.fill(vec4(self.glyph_col.xyz, self.glyph_col.w * clamp(0.25 + 0.75 * ease, 0.0, 1.0)));
                } else {
                    let s_out = clamp(1.0 - p_t * 2.0, 0.0, 1.0);
                    let ease = 1.0 - pow(1.0 - s_out, 3.0);
                    let tri_s = mix(0.68, 1.0, ease) * gs;
                    sdf.move_to(c.x - 3.6 * tri_s, c.y - 6.0 * tri_s);
                    sdf.line_to(c.x + 6.0 * tri_s, c.y);
                    sdf.line_to(c.x - 3.6 * tri_s, c.y + 6.0 * tri_s);
                    sdf.close_path();
                    sdf.fill(vec4(self.glyph_col.xyz, self.glyph_col.w * clamp(0.25 + 0.75 * ease, 0.0, 1.0)));
                }
                return sdf.result;
            }
        }
    }

    pub FerricRepeatBtn = {{FerricRepeatBtn}} {
        width: 28,
        height: 28,
        draw_bg: {
            texture backdrop: texture2d
            fg_col: #9A9CA8
            fg_hover: #F4F4F7

            fn lg_sample_bg(self, uv: vec2) -> vec3 {
                let c_uv = clamp(uv, vec2(0.002, 0.002), vec2(0.998, 0.998));
                let s = sample2d_rt(self.backdrop, c_uv);
                return s.xyz / max(s.w, 0.001);
            }

            fn pixel(self) -> vec4 {
                let p = self.pos * self.rect_size;
                let c = self.rect_size * 0.5;
                let u = min(self.rect_size.x, self.rect_size.y) / 28.0;

                // Button pill (optical Liquid Glass refraction when acrylic_on > 1.4)
                let sdf_bg = Sdf2d::viewport(p);
                let is_lg = smoothstep(1.4, 1.6, self.acrylic_on);
                let is_acr = clamp(self.acrylic_on, 0.0, 1.0) * (1.0 - is_lg);
                let is_act = step(0.5, self.mode);
                let pt = clamp(self.pulse, 0.0, 1.0);
                let mut bg_r = vec4(0.0, 0.0, 0.0, 0.0);
                if (self.acrylic_on > 1.4) {
                    let sz = max(self.rect_size, vec2(2.0, 2.0));
                    let hs = sz * 0.5;
                    let cc = p - hs;
                    let rad = min(hs.x, hs.y);
                    let d = rad - length(cc);
                    let mask = smoothstep(-0.85, 0.85, d);
                    if (mask > 0.001) {
                        let ref_rad = max(rad, 8.0);
                        let u_dom = cc / (ref_rad * 1.35);
                        let dome_px = -(u_dom / (1.0 + 0.42 * dot(u_dom, u_dom))) * min(ref_rad * 0.28, 12.0);
                        let edge_t = clamp(1.0 - d / max(rad * 0.55, 4.0), 0.0, 1.0);
                        let dir = normalize(cc + vec2(0.0001, 0.0));
                        let ref_px = dome_px - dir * (edge_t * edge_t * 14.0);
                        let tint = mix(
                            mix(vec3(0.055, 0.068, 0.098), vec3(0.96, 0.96, 0.98), self.light_mode),
                            mix(vec3(0.11, 0.14, 0.20), vec3(0.98, 0.98, 1.0), self.light_mode),
                            is_act
                        );
                        let ta = mix(0.14 + 0.14 * self.hover, 0.36 + 0.10 * self.hover, self.light_mode) + 0.10 * is_act;
                        let mut col = tint;
                        if (self.has_backdrop > 0.5 && self.stage_size.x > 1.0 && self.stage_size.y > 1.0) {
                            let inv_stage = vec2(1.0 / self.stage_size.x, 1.0 / self.stage_size.y);
                            let uv0 = (self.rect_pos + p - self.stage_pos) * inv_stage;
                            let raw = self.lg_sample_bg(uv0 + ref_px * inv_stage);
                            let luma = dot(raw, vec3(0.299, 0.587, 0.114));
                            let vib = clamp(mix(vec3(luma, luma, luma), raw, 1.18), 0.0, 1.0);
                            let bright_guard = smoothstep(0.46, 0.84, luma) * 0.26 * (1.0 - self.light_mode);
                            col = mix(vib, tint, clamp(ta + bright_guard, 0.0, 0.72));
                        }
                        let ts = 1.0 - smoothstep(0.0, 0.24, self.pos.y);
                        let top_sheen = ts * ts * mix(0.11, 0.18, self.light_mode);
                        let rim_band = 1.0 - smoothstep(0.0, 1.45, d);
                        let diag = abs(dot(dir, vec2(0.7071068, 0.7071068)));
                        let rim_a = rim_band * clamp(0.20 + 0.58 * diag * diag * diag + 0.18 * (self.hover + is_act), 0.0, 0.96);
                        col = clamp(col + vec3(1.0, 1.0, 1.0) * (top_sheen + edge_t * 0.10 + rim_a), 0.0, 1.0);
                        let a = mask * mix(clamp(ta + 0.22, 0.34, 0.88), 1.0, self.has_backdrop);
                        bg_r = mix(vec4(col * a, a), vec4(col * a * 0.84, a), self.down * 0.25);
                    }
                } else {
                    let inset = 1.0 + self.down * 0.25;
                    let bw = self.rect_size.x - inset * 2.0;
                    let bh = self.rect_size.y - inset * 2.0;
                    let br = mix(6.0 * u, min(bw, bh) * 0.245, is_lg);
                    sdf_bg.box(inset, inset, bw, bh, br);
                    let ink = mix(vec3(1.0, 1.0, 1.0), vec3(0.05, 0.06, 0.10), self.light_mode);
                    let hov = mix(mix(#212432, vec4(0.05, 0.06, 0.10, 0.09), self.light_mode), vec4(ink, 0.13), is_acr);
                    let act = mix(mix(#321E14, vec4(0.05, 0.06, 0.10, 0.14), self.light_mode), vec4(ink, 0.18), is_acr);
                    let bg = mix(mix(vec4(0.0, 0.0, 0.0, 0.0), hov, self.hover), act, is_act);
                    let mut soft_glow = 0.0;
                    if (pt > 0.001 && pt < 0.999) {
                        soft_glow = (1.0 - pt) * (1.0 - pt) * 0.10;
                    }
                    sdf_bg.fill_keep(mix(bg, vec4(ink, 0.18), self.down * 0.20 + soft_glow));
                    let rim = vec4(ink, 0.12 * self.hover + 0.16 * is_act);
                    sdf_bg.stroke(rim, 1.0);
                    bg_r = sdf_bg.result;
                }

                // Smooth monotonic 180-deg cubic ease-out rotation on mode switch (constant scale, zero bounce)
                let scale = 1.0 - 0.03 * self.down;
                let mut ang = 0.0;
                if (pt > 0.001 && pt < 0.999) {
                    let ease = 1.0 - pow(1.0 - pt, 3.0);
                    ang = (1.0 - ease) * 3.14159265;
                }
                let d = (p - c) / max(scale, 0.45);
                let ca = cos(ang);
                let sa = sin(ang);
                let rp = vec2(d.x * ca - d.y * sa, d.x * sa + d.y * ca) + c;
                let sdf_ic = Sdf2d::viewport(rp);
                let col = mix(self.fg_col, self.fg_hover, self.hover);
                let sw = 1.65 * u;

                // Top loop arrow (left vertical stub -> top horizontal -> right arrowhead)
                sdf_ic.move_to(c.x - 6.0 * u, c.y - 1.3 * u);
                sdf_ic.line_to(c.x - 6.0 * u, c.y - 5.2 * u);
                sdf_ic.line_to(c.x + 4.8 * u, c.y - 5.2 * u);
                sdf_ic.stroke(col, sw);

                sdf_ic.move_to(c.x + 3.5 * u, c.y - 7.8 * u);
                sdf_ic.line_to(c.x + 7.2 * u, c.y - 5.2 * u);
                sdf_ic.line_to(c.x + 3.5 * u, c.y - 2.6 * u);
                sdf_ic.close_path();
                sdf_ic.fill(col);

                // Bottom loop arrow (right vertical stub -> bottom horizontal -> left arrowhead, clockwise winding)
                sdf_ic.move_to(c.x + 6.0 * u, c.y + 1.3 * u);
                sdf_ic.line_to(c.x + 6.0 * u, c.y + 5.2 * u);
                sdf_ic.line_to(c.x - 4.8 * u, c.y + 5.2 * u);
                sdf_ic.stroke(col, sw);

                sdf_ic.move_to(c.x - 3.5 * u, c.y + 7.8 * u);
                sdf_ic.line_to(c.x - 7.2 * u, c.y + 5.2 * u);
                sdf_ic.line_to(c.x - 3.5 * u, c.y + 2.6 * u);
                sdf_ic.close_path();
                sdf_ic.fill(col);

                // Repeat-One crisp solid centered '1' badge when mode == 2.0
                if (self.mode > 1.5) {
                    sdf_ic.box(c.x - 0.9 * u, c.y - 2.75 * u, 1.95 * u, 5.2 * u, 0.35 * u);
                    sdf_ic.fill(col);
                    sdf_ic.move_to(c.x - 2.4 * u, c.y - 1.2 * u);
                    sdf_ic.line_to(c.x + 0.1 * u, c.y - 2.45 * u);
                    sdf_ic.stroke(col, 1.6 * u);
                    sdf_ic.box(c.x - 2.15 * u, c.y + 1.45 * u, 4.4 * u, 1.45 * u, 0.35 * u);
                    sdf_ic.fill(col);
                }

                let ic_r = sdf_ic.result;
                return ic_r + bg_r * (1.0 - ic_r.w);
            }
        }
    }

    pub FerricVolumeBtn = {{FerricVolumeBtn}} {
        width: 28,
        height: 28,
        draw_bg: {
            texture backdrop: texture2d
            fg_col: #9A9CA8
            fg_hover: #F4F4F7

            fn lg_sample_bg(self, uv: vec2) -> vec3 {
                let c_uv = clamp(uv, vec2(0.002, 0.002), vec2(0.998, 0.998));
                let s = sample2d_rt(self.backdrop, c_uv);
                return s.xyz / max(s.w, 0.001);
            }

            fn pixel(self) -> vec4 {
                let p = self.pos * self.rect_size;
                let c = self.rect_size * 0.5;
                let u = min(self.rect_size.x, self.rect_size.y) / 28.0;

                // Button pill (optical Liquid Glass refraction when acrylic_on > 1.4)
                let sdf_bg = Sdf2d::viewport(p);
                let is_lg = smoothstep(1.4, 1.6, self.acrylic_on);
                let is_acr = clamp(self.acrylic_on, 0.0, 1.0) * (1.0 - is_lg);
                let is_muted = 1.0 - step(0.5, self.level_mode);
                let pt = clamp(self.pulse, 0.0, 1.0);
                let mut bg_r = vec4(0.0, 0.0, 0.0, 0.0);
                if (self.acrylic_on > 1.4) {
                    let sz = max(self.rect_size, vec2(2.0, 2.0));
                    let hs = sz * 0.5;
                    let cc = p - hs;
                    let rad = min(hs.x, hs.y);
                    let d = rad - length(cc);
                    let mask = smoothstep(-0.85, 0.85, d);
                    if (mask > 0.001) {
                        let ref_rad = max(rad, 8.0);
                        let u_dom = cc / (ref_rad * 1.35);
                        let dome_px = -(u_dom / (1.0 + 0.42 * dot(u_dom, u_dom))) * min(ref_rad * 0.28, 12.0);
                        let edge_t = clamp(1.0 - d / max(rad * 0.55, 4.0), 0.0, 1.0);
                        let dir = normalize(cc + vec2(0.0001, 0.0));
                        let ref_px = dome_px - dir * (edge_t * edge_t * 14.0);
                        let tint = mix(
                            mix(vec3(0.055, 0.068, 0.098), vec3(0.96, 0.96, 0.98), self.light_mode),
                            mix(vec3(0.11, 0.14, 0.20), vec3(0.98, 0.98, 1.0), self.light_mode),
                            is_muted
                        );
                        let ta = mix(0.14 + 0.14 * self.hover, 0.36 + 0.10 * self.hover, self.light_mode) + 0.10 * is_muted;
                        let mut col = tint;
                        if (self.has_backdrop > 0.5 && self.stage_size.x > 1.0 && self.stage_size.y > 1.0) {
                            let inv_stage = vec2(1.0 / self.stage_size.x, 1.0 / self.stage_size.y);
                            let uv0 = (self.rect_pos + p - self.stage_pos) * inv_stage;
                            let raw = self.lg_sample_bg(uv0 + ref_px * inv_stage);
                            let luma = dot(raw, vec3(0.299, 0.587, 0.114));
                            let vib = clamp(mix(vec3(luma, luma, luma), raw, 1.18), 0.0, 1.0);
                            let bright_guard = smoothstep(0.46, 0.84, luma) * 0.26 * (1.0 - self.light_mode);
                            col = mix(vib, tint, clamp(ta + bright_guard, 0.0, 0.72));
                        }
                        let ts = 1.0 - smoothstep(0.0, 0.24, self.pos.y);
                        let top_sheen = ts * ts * mix(0.11, 0.18, self.light_mode);
                        let rim_band = 1.0 - smoothstep(0.0, 1.45, d);
                        let diag = abs(dot(dir, vec2(0.7071068, 0.7071068)));
                        let rim_a = rim_band * clamp(0.20 + 0.58 * diag * diag * diag + 0.18 * (self.hover + is_muted), 0.0, 0.96);
                        col = clamp(col + vec3(1.0, 1.0, 1.0) * (top_sheen + edge_t * 0.10 + rim_a), 0.0, 1.0);
                        let a = mask * mix(clamp(ta + 0.22, 0.34, 0.88), 1.0, self.has_backdrop);
                        bg_r = mix(vec4(col * a, a), vec4(col * a * 0.84, a), self.down * 0.25);
                    }
                } else {
                    let inset = 1.0 + self.down * 0.25;
                    let bw = self.rect_size.x - inset * 2.0;
                    let bh = self.rect_size.y - inset * 2.0;
                    let br = mix(6.0 * u, min(bw, bh) * 0.245, is_lg);
                    sdf_bg.box(inset, inset, bw, bh, br);
                    let ink = mix(vec3(1.0, 1.0, 1.0), vec3(0.05, 0.06, 0.10), self.light_mode);
                    let hov = mix(mix(#212432, vec4(0.05, 0.06, 0.10, 0.09), self.light_mode), vec4(ink, 0.13), is_acr);
                    let act = mix(mix(#321E14, vec4(0.05, 0.06, 0.10, 0.14), self.light_mode), vec4(ink, 0.18), is_acr);
                    let bg = mix(mix(vec4(0.0, 0.0, 0.0, 0.0), hov, self.hover), act, is_muted);
                    let mut soft_glow = 0.0;
                    if (pt > 0.001 && pt < 0.999) {
                        soft_glow = (1.0 - pt) * (1.0 - pt) * 0.10;
                    }
                    sdf_bg.fill_keep(mix(bg, vec4(ink, 0.18), self.down * 0.20 + soft_glow));
                    let rim = vec4(ink, 0.12 * self.hover + 0.16 * is_muted);
                    sdf_bg.stroke(rim, 1.0);
                    bg_r = sdf_bg.result;
                }

                let scale = 1.0 - 0.03 * self.down;
                let ang = 0.0;
                let d = (p - c) / max(scale, 0.45);
                let ca = cos(ang);
                let sa = sin(ang);
                let rp = vec2(d.x * ca - d.y * sa, d.x * sa + d.y * ca) + c;
                let sdf_ic = Sdf2d::viewport(rp);
                let col = mix(self.fg_col, self.fg_hover, self.hover);

                // Speaker housing + flared cone (seamless box + 3-vertex triangle)
                sdf_ic.box(c.x - 7.0 * u, c.y - 2.6 * u, 3.6 * u, 5.2 * u, 0.75 * u);
                sdf_ic.fill(col);
                sdf_ic.move_to(c.x - 6.0 * u, c.y);
                sdf_ic.line_to(c.x - 0.3 * u, c.y - 5.9 * u);
                sdf_ic.line_to(c.x - 0.3 * u, c.y + 5.9 * u);
                sdf_ic.close_path();
                sdf_ic.fill(col);

                if (self.level_mode < 0.5) {
                    // Muted: crisp bold 'X' beside speaker cone
                    sdf_ic.move_to(c.x + 2.0 * u, c.y - 2.6 * u);
                    sdf_ic.line_to(c.x + 6.9 * u, c.y + 2.6 * u);
                    sdf_ic.move_to(c.x + 6.9 * u, c.y - 2.6 * u);
                    sdf_ic.line_to(c.x + 2.0 * u, c.y + 2.6 * u);
                    sdf_ic.stroke(col, 1.75 * u);
                } else {
                    // Low/High: inner curved sound wave
                    sdf_ic.move_to(c.x + 1.74 * u, c.y - 3.0 * u);
                    sdf_ic.line_to(c.x + 2.82 * u, c.y - 1.66 * u);
                    sdf_ic.line_to(c.x + 3.20 * u, c.y);
                    sdf_ic.line_to(c.x + 2.82 * u, c.y + 1.66 * u);
                    sdf_ic.line_to(c.x + 1.74 * u, c.y + 3.0 * u);
                    sdf_ic.stroke(col, 1.55 * u);

                    if (self.level_mode > 1.5) {
                        // High: outer curved sound wave
                        sdf_ic.move_to(c.x + 3.71 * u, c.y - 5.52 * u);
                        sdf_ic.line_to(c.x + 5.69 * u, c.y - 3.07 * u);
                        sdf_ic.line_to(c.x + 6.40 * u, c.y);
                        sdf_ic.line_to(c.x + 5.69 * u, c.y + 3.07 * u);
                        sdf_ic.line_to(c.x + 3.71 * u, c.y + 5.52 * u);
                        sdf_ic.stroke(col, 1.55 * u);
                    }
                }

                let ic_r = sdf_ic.result;
                return ic_r + bg_r * (1.0 - ic_r.w);
            }
        }
    }

    pub FerricBarSlider = {{FerricBarSlider}} {
        width: Fill,
        height: 20,
        draw_bg: {
            uniform track_col: #2A2C38
            uniform fill_col: #E86A2C
            uniform thumb_col: #F4F4F7

            fn pixel(self) -> vec4 {
                let p = self.pos * self.rect_size;
                let sdf = Sdf2d::viewport(p);
                let pad = 7.0;
                let usable = max(self.rect_size.x - pad * 2.0, 2.0);
                let cy = self.rect_size.y * 0.5;
                let t = clamp(self.norm_val, 0.0, 1.0);
                let tx = pad + usable * t;
                let active_amt = max(self.hover, self.drag);
                let track_h = mix(3.0, 4.4, active_amt);
                let track_r = track_h * 0.25;

                sdf.box(pad, cy - track_h * 0.5, usable, track_h, track_r);
                sdf.fill(self.track_col);

                let fill_w = tx - pad;
                if (fill_w > 0.5) {
                    let fill_r = min(track_h, fill_w) * 0.25;
                    sdf.box(pad, cy - track_h * 0.5, fill_w, track_h, fill_r);
                    sdf.fill(self.fill_col);
                }

                if (active_amt > 0.01) {
                    sdf.circle(tx, cy, mix(7.2, 9.4, self.drag));
                    sdf.fill(vec4(self.fill_col.xyz, 0.28 * active_amt));
                }

                let r = mix(4.2, 6.0, active_amt);
                sdf.circle(tx, cy, r);
                sdf.fill_keep(self.thumb_col);
                sdf.stroke(#0E0F13, 0.9);
                return sdf.result;
            }
        }
    }

    pub FerricVertSlider = {{FerricVertSlider}} {
        width: 34,
        height: 148,
        min: -12.0,
        max: 12.0,
        value: 0.0,
        draw_bg: {
            uniform track_col: #262834
            uniform fill_col: #E86A2C
            uniform thumb_col: #F4F4F7
            uniform tick_col: #323544

            fn pixel(self) -> vec4 {
                let p = self.pos * self.rect_size;
                let sdf = Sdf2d::viewport(p);
                let pad = 9.0;
                let usable = max(self.rect_size.y - pad * 2.0, 4.0);
                let cx = self.rect_size.x * 0.5;
                let t = clamp(self.norm_val, 0.0, 1.0);
                let ty = self.rect_size.y - pad - usable * t;
                let mid_y = self.rect_size.y * 0.5;

                sdf.rect(cx - 6.0, mid_y - 0.5, 12.0, 1.0);
                sdf.fill(self.tick_col);

                sdf.box(cx - 1.75, pad, 3.5, usable, 0.85);
                sdf.fill(self.track_col);

                let bar_h = max((self.rect_size.y - pad) - ty, 1.0);
                let bar_r = min(0.85, min(3.5, bar_h) * 0.24);
                sdf.box(cx - 1.75, ty, 3.5, bar_h, bar_r);
                sdf.fill(self.fill_col);

                let active_amt = max(self.hover, self.drag);
                if (active_amt > 0.01) {
                    sdf.circle(cx, ty, 9.5);
                    sdf.fill(vec4(self.fill_col.xyz, 0.24 * active_amt));
                }

                let r = mix(5.2, 6.4, active_amt);
                sdf.circle(cx, ty, r);
                sdf.fill_keep(self.thumb_col);
                sdf.stroke(#0E0F13, 1.1);
                return sdf.result;
            }
        }
    }

    pub FerricToggle = {{FerricToggle}} {
        width: 42,
        height: 23,
        draw_bg: {
            uniform on_col: #E86A2C
            uniform off_col: #222430
            uniform border_col: #323544
            uniform knob_col: #F4F4F7

            fn pixel(self) -> vec4 {
                let p = self.pos * self.rect_size;
                let sdf = Sdf2d::viewport(p);
                let h = self.rect_size.y;
                let box_r = (h - 2.0) * 0.25;
                sdf.box(1.0, 1.0, self.rect_size.x - 2.0, h - 2.0, box_r);
                let t_a = self.active * self.active * (3.0 - 2.0 * self.active);
                let bg = mix(self.off_col, self.on_col, t_a);
                sdf.fill_keep(bg);
                let bcol = mix(self.border_col, self.on_col, t_a);
                sdf.stroke(bcol, 1.0);

                let kx = mix(h * 0.5, self.rect_size.x - h * 0.5, t_a);
                let kr = (h - 2.0) * 0.5 - 3.0 + self.hover * 0.35;
                sdf.circle(kx, h * 0.5, kr);
                sdf.fill(self.knob_col);
                return sdf.result;
            }
        }
    }

    pub FerricWinBtn = {{FerricWinBtn}} {
        width: 36,
        height: 28,
        draw_bg: {
            uniform fg_col: #9A9CA8
            uniform fg_hover: #F4F4F7
            uniform light_mode: 0.0

            fn pixel(self) -> vec4 {
                let p = self.pos * self.rect_size;
                let sdf = Sdf2d::viewport(p);
                let c = self.rect_size * 0.5;

                if (self.hover > 0.01 || self.down > 0.01) {
                    let inset = 2.0 + self.down * 0.9;
                    sdf.box(inset, inset, self.rect_size.x - inset * 2.0, self.rect_size.y - inset * 2.0, 4.5);
                    if (self.kind > 1.5 && self.kind < 2.5) {
                        sdf.fill(vec4(0.84, 0.22, 0.20, (0.88 + 0.12 * self.down) * max(self.hover, self.down)));
                    } else {
                        let hov_dark = vec4(0.22, 0.24, 0.32, (0.78 + 0.20 * self.down) * max(self.hover, self.down));
                        let hov_light = vec4(0.05, 0.06, 0.10, (0.13 + 0.09 * self.down) * max(self.hover, self.down));
                        sdf.fill(mix(hov_dark, hov_light, self.light_mode));
                    }
                }

                let stroke_col = mix(self.fg_col, self.fg_hover, self.hover);
                if (self.kind < 0.5) {
                    sdf.move_to(c.x - 5.0, c.y + 0.5);
                    sdf.line_to(c.x + 5.0, c.y + 0.5);
                    sdf.stroke(stroke_col, 1.25);
                } else if (self.kind < 1.5) {
                    if (self.is_maximized > 0.5) {
                        sdf.move_to(c.x - 2.5, c.y - 5.0);
                        sdf.line_to(c.x + 4.5, c.y - 5.0);
                        sdf.line_to(c.x + 4.5, c.y + 2.0);
                        sdf.stroke(stroke_col, 1.15);
                        sdf.rect(c.x - 5.0, c.y - 3.0, 7.5, 7.5);
                        sdf.stroke(stroke_col, 1.2);
                    } else {
                        sdf.rect(c.x - 4.5, c.y - 4.5, 9.0, 9.0);
                        sdf.stroke(stroke_col, 1.2);
                    }
                } else if (self.kind < 2.5) {
                    let close_col = mix(stroke_col, #FFFFFF, self.hover);
                    sdf.move_to(c.x - 4.5, c.y - 4.5);
                    sdf.line_to(c.x + 4.5, c.y + 4.5);
                    sdf.move_to(c.x + 4.5, c.y - 4.5);
                    sdf.line_to(c.x - 4.5, c.y + 4.5);
                    sdf.stroke(close_col, 1.3);
                } else {
                    sdf.box(c.x - 6.0, c.y - 4.5, 12.0, 9.0, 1.5);
                    sdf.stroke(stroke_col, 1.15);
                    sdf.rect(c.x + 0.2, c.y - 0.2, 4.8, 3.8);
                    sdf.fill(#E86A2C);
                }
                return sdf.result;
            }
        }
    }

    pub FerricEqGraph = {{FerricEqGraph}} {
        width: Fill,
        height: 176,
        draw_bg: {
            uniform accent: #E86A2C
            uniform bg_col: #12131A
            uniform border_col: #232530
            uniform tint_col: #0B0D14
            uniform acrylic_on: 0.0
            uniform light_mode: 0.0

            fn eval_curve_pt(self, idx: float) -> float {
                if idx < 0.5 { return self.c0.x; }
                if idx < 1.5 { return self.c0.y; }
                if idx < 2.5 { return self.c0.z; }
                if idx < 3.5 { return self.c0.w; }
                if idx < 4.5 { return self.c1.x; }
                if idx < 5.5 { return self.c1.y; }
                if idx < 6.5 { return self.c1.z; }
                if idx < 7.5 { return self.c1.w; }
                if idx < 8.5 { return self.c2.x; }
                if idx < 9.5 { return self.c2.y; }
                if idx < 10.5 { return self.c2.z; }
                if idx < 11.5 { return self.c2.w; }
                if idx < 12.5 { return self.c3.x; }
                if idx < 13.5 { return self.c3.y; }
                if idx < 14.5 { return self.c3.z; }
                if idx < 15.5 { return self.c3.w; }
                if idx < 16.5 { return self.c4.x; }
                if idx < 17.5 { return self.c4.y; }
                if idx < 18.5 { return self.c4.z; }
                if idx < 19.5 { return self.c4.w; }
                if idx < 20.5 { return self.c5.x; }
                if idx < 21.5 { return self.c5.y; }
                if idx < 22.5 { return self.c5.z; }
                return self.c5.w;
            }

            fn eval_band_y(self, idx: float) -> float {
                if idx < 0.5 { return self.gy0.x; }
                if idx < 1.5 { return self.gy0.y; }
                if idx < 2.5 { return self.gy0.z; }
                if idx < 3.5 { return self.gy0.w; }
                if idx < 4.5 { return self.gy1.x; }
                if idx < 5.5 { return self.gy1.y; }
                if idx < 6.5 { return self.gy1.z; }
                if idx < 7.5 { return self.gy1.w; }
                if idx < 8.5 { return self.gy2.x; }
                return self.gy2.y;
            }

            fn eval_band_x(self, idx: float) -> float {
                if idx < 0.5 { return self.gx0.x; }
                if idx < 1.5 { return self.gx0.y; }
                if idx < 2.5 { return self.gx0.z; }
                if idx < 3.5 { return self.gx0.w; }
                if idx < 4.5 { return self.gx1.x; }
                if idx < 5.5 { return self.gx1.y; }
                if idx < 6.5 { return self.gx1.z; }
                if idx < 7.5 { return self.gx1.w; }
                if idx < 8.5 { return self.gx2.x; }
                return self.gx2.y;
            }

            fn sample_curve_db(self, x_norm: float) -> float {
                // Smoothly sample the 24 precomputed true cascaded RBJ biquad points (20 Hz..20 kHz)
                let pos = clamp(x_norm, 0.0, 1.0) * 23.0;
                let idx = floor(pos);
                let frac = pos - idx;
                let smooth_t = (1.0 - cos(frac * 3.14159265)) * 0.5;
                let v0 = self.eval_curve_pt(idx);
                let v1 = self.eval_curve_pt(min(idx + 1.0, 23.0));
                return clamp(mix(v0, v1, smooth_t) * self.enabled, -14.0, 14.0);
            }

            fn over_pm(self, dst: vec4, src_rgb: vec3, src_a: float) -> vec4 {
                let sa = clamp(src_a, 0.0, 1.0);
                let inv = 1.0 - sa;
                return vec4(src_rgb * sa + dst.xyz * inv, sa + dst.w * inv);
            }

            fn pixel(self) -> vec4 {
                let p = self.pos * self.rect_size;
                let sdf = Sdf2d::viewport(p);
                let ink = mix(vec3(1.0, 1.0, 1.0), vec3(0.05, 0.06, 0.10), self.light_mode);
                let is_lg = smoothstep(1.4, 1.6, self.acrylic_on);
                let is_acr = clamp(self.acrylic_on, 0.0, 1.0) * (1.0 - is_lg);
                let acr_tint_rgb = clamp(self.tint_col.xyz * 1.40 + vec3(0.06, 0.06, 0.06), 0.0, 1.0);
                let acr_bg_rgb = mix(ink * 0.12, acr_tint_rgb, 0.48 * (1.0 - self.light_mode));
                let lg_top = 1.0 - smoothstep(0.0, 0.36, self.pos.y);
                let lg_sheen = lg_top * lg_top * 0.18;
                let lg_bg = vec4(
                    mix(clamp(vec3(0.055, 0.068, 0.098) + vec3(lg_sheen, lg_sheen, lg_sheen), 0.0, 1.0), vec3(1.0, 1.0, 1.0), self.light_mode),
                    mix(0.42, 0.50 + 0.14 * lg_top, self.light_mode)
                );
                let eff_bg = mix(
                    mix(self.bg_col, vec4(acr_bg_rgb, 0.14 + 0.06 * self.light_mode), is_acr),
                    lg_bg,
                    is_lg
                );
                let rim_dir = normalize(self.pos - vec2(0.5, 0.5) + vec2(0.0001, 0.0));
                let diag = abs(dot(rim_dir, vec2(0.7071068, 0.7071068)));
                let lg_border = vec4(1.0, 1.0, 1.0, 0.20 + 0.42 * diag * diag * diag);
                let eff_border = mix(
                    mix(self.border_col, vec4(ink, 0.12 + 0.08 * self.light_mode), is_acr),
                    lg_border,
                    is_lg
                );

                sdf.box(0.5, 0.5, self.rect_size.x - 1.0, self.rect_size.y - 1.0, mix(6.0, 10.0, is_lg));
                sdf.fill_keep(eff_bg);
                sdf.stroke(eff_border, 1.0);

                let left = 36.0;
                let right = self.rect_size.x - 20.0;
                let top = 16.0;
                let bot = self.rect_size.y - 16.0;
                let h = max(bot - top, 10.0);
                let w = max(right - left, 10.0);
                let mid_y = (top + bot) * 0.5;

                let mut col = sdf.result;

                // Horizontal dB gridlines (+12, +6, 0, -6, -12 dB)
                let grid_rgb = mix(vec3(0.90, 0.92, 0.98), vec3(0.30, 0.27, 0.23), self.light_mode);
                let glass_on = clamp(self.acrylic_on, 0.0, 1.0);
                for i in 0..5 {
                    let fi = float(i);
                    let gy = top + h * (fi / 4.0);
                    if (p.x >= left && p.x <= right && abs(p.y - gy) < 0.6) {
                        let mut grid_a = mix(0.10, 0.15, glass_on);
                        if (fi > 1.5 && fi < 2.5) {
                            grid_a = mix(0.26, 0.36, glass_on);
                        }
                        col = self.over_pm(col, grid_rgb, grid_a);
                    }
                }

                // Subtle vertical octave reference guides for each band anchor
                if (p.y >= top && p.y <= bot) {
                    for vi in 0..10 {
                        let vx = left + w * self.eval_band_x(float(vi));
                        if (abs(p.x - vx) < 0.5) {
                            col = self.over_pm(col, grid_rgb, mix(0.05, 0.08, glass_on));
                        }
                    }
                }

                if (p.x >= left && p.x <= right) {
                    let xn = (p.x - left) / w;
                    let db = self.sample_curve_db(xn);
                    let cy = mid_y - (db / 14.0) * (h * 0.5);
                    let dist = abs(p.y - cy);
                    let clip_blend = smoothstep(0.15, 0.95, db) * self.enabled;
                    let curve_rgb = mix(self.accent.xyz, vec3(1.0, 0.42, 0.30), clip_blend);

                    // Subtle accent tint fill between true response curve and 0 dB axis
                    if (p.y >= min(cy, mid_y) && p.y <= max(cy, mid_y)) {
                        let fade = 1.0 - clamp(abs(p.y - cy) / (h * 0.55), 0.0, 1.0);
                        let fill_a = (0.20 + 0.05 * self.light_mode) * fade * max(self.enabled, 0.25);
                        col = self.over_pm(col, curve_rgb, fill_a);
                    }

                    // Soft luminous halo + crisp anti-aliased response curve
                    let line_col = mix(vec3(0.42, 0.40, 0.38), curve_rgb, self.enabled);
                    let glow_a = exp(-dist * 0.45) * 0.22 * self.enabled;
                    if (glow_a > 0.005) {
                        col = self.over_pm(col, line_col, glow_a);
                    }
                    let line_alpha = clamp(2.0 - dist, 0.0, 1.0);
                    if (line_alpha > 0.001) {
                        col = self.over_pm(col, line_col, line_alpha);
                    }

                    // 10 anchor nodes aligned to exact log-frequency positions on the RBJ curve
                    for bi in 0..10 {
                        let bx = left + w * self.eval_band_x(float(bi));
                        let bdb = clamp(self.eval_band_y(float(bi)) * self.enabled, -14.0, 14.0);
                        let by = mid_y - (bdb / 14.0) * (h * 0.5);
                        let nd = length(p - vec2(bx, by));
                        if (nd < 4.4) {
                            let node_clip = smoothstep(0.15, 0.95, bdb) * self.enabled;
                            let node_col = mix(line_col, vec3(1.0, 0.42, 0.30), node_clip);
                            if (nd < 2.1) {
                                col = self.over_pm(col, eff_bg.xyz, max(eff_bg.w, 0.78));
                            } else {
                                col = self.over_pm(col, node_col, 1.0);
                            }
                        }
                    }
                }

                return col;
            }
        }
    }

    pub FerricQrView = {{FerricQrView}} {
        width: 148,
        height: 148,
        draw_bg: { color: #F3EEE3 }
        draw_mod: { color: #000000 }
    }

    pub FerricNowPlayingCanvas = <View> {
        width: Fill,
        height: 96,
        show_bg: true,
        draw_bg: {
            instance mode: 1.0
            instance phase: 0.0
            instance s0: 0.35
            instance s1: 0.55
            instance s2: 0.48
            instance s3: 0.62
            instance s4: 0.42
            instance s5: 0.50
            instance s6: 0.30
            instance s7: 0.24
            uniform accent: #E86A2C
            uniform acrylic_on: 0.0

            fn bin_val(self, i: float) -> float {
                if (i < 0.5) { return self.s0; }
                if (i < 1.5) { return self.s1; }
                if (i < 2.5) { return self.s2; }
                if (i < 3.5) { return self.s3; }
                if (i < 4.5) { return self.s4; }
                if (i < 5.5) { return self.s5; }
                if (i < 6.5) { return self.s6; }
                return self.s7;
            }

            fn over_pm(self, dst_rgb: vec3, dst_a: float, src_rgb: vec3, src_a: float) -> vec4 {
                let sa = clamp(src_a, 0.0, 1.0);
                let inv = 1.0 - sa;
                return vec4(src_rgb * sa + dst_rgb * inv, sa + dst_a * inv);
            }

            fn pixel(self) -> vec4 {
                let p = self.pos * self.rect_size;
                let w = max(self.rect_size.x, 40.0);
                let h = max(self.rect_size.y, 20.0);
                let u = clamp(p.x / w, 0.0, 1.0);
                let cy = h * 0.52;

                let sub = clamp((self.s0 + self.s1) * 0.5, 0.0, 1.0);
                let mid = clamp((self.s2 + self.s3 + self.s4) * 0.3333, 0.0, 1.0);
                let air = clamp((self.s5 + self.s6 + self.s7) * 0.3333, 0.0, 1.0);
                let energy = clamp(sub * 0.45 + mid * 0.38 + air * 0.17, 0.0, 1.0);

                // Smooth raised-cosine edge envelope so waves feather gracefully to zero at left/right edges
                let env = sin(u * 3.14159265);
                let env2 = env * env;
                let max_amp = h * 0.34;

                // Continuous 3-layer studio harmonic silk waves (fluid Siri / Apple Music oscilloscope feel, zero dots)
                let amp1 = max_amp * (0.14 + 0.86 * (sub * 0.62 + mid * 0.38)) * env2;
                let y1 = cy
                    + sin(u * 6.2831853 * 1.45 - self.phase * 1.35) * amp1 * 0.72
                    + sin(u * 6.2831853 * 2.85 + self.phase * 0.92) * amp1 * 0.28;

                let amp2 = max_amp * (0.11 + 0.78 * (mid * 0.65 + air * 0.35)) * env2;
                let y2 = cy
                    + sin(u * 6.2831853 * 2.15 + self.phase * 1.68 + 1.15) * amp2 * 0.68
                    + cos(u * 6.2831853 * 3.60 - self.phase * 1.12) * amp2 * 0.32;

                let amp3 = max_amp * (0.08 + 0.62 * (air * 0.60 + sub * 0.40)) * env2;
                let y3 = cy
                    + sin(u * 6.2831853 * 3.10 - self.phase * 2.05 + 2.40) * amp3 * 0.64
                    + sin(u * 6.2831853 * 1.20 + self.phase * 0.75) * amp3 * 0.36;

                let mut col = vec4(0.0, 0.0, 0.0, 0.0);

                // 1. Soft translucent silk veil between primary wave and baseline
                let y_lo = min(y1, cy);
                let y_hi = max(y1, cy);
                if (p.y >= y_lo - 4.0 && p.y <= y_hi + 4.0) {
                    let inside = smoothstep(y_lo - 2.0, y_lo + 2.0, p.y) * (1.0 - smoothstep(y_hi - 2.0, y_hi + 2.0, p.y));
                    let dist_from_curve = abs(p.y - y1) / max(abs(y1 - cy), 4.0);
                    let veil_a = inside * (1.0 - dist_from_curve * 0.72) * (0.10 + 0.16 * energy) * env;
                    let veil_col = mix(self.accent.xyz, vec3(1.0, 0.96, 0.92), 0.18);
                    col = self.over_pm(col.xyz, col.w, veil_col, veil_a);
                }

                // 2. Back harmonic wave (cool luminous tint)
                let d3 = abs(p.y - y3);
                let glow3 = exp(-d3 * d3 * 0.09) * (0.10 + 0.14 * air) * env;
                let line3 = exp(-d3 * d3 * 0.75) * (0.28 + 0.34 * air) * env;
                let col3 = mix(self.accent.xyz, vec3(0.84, 0.92, 1.0), 0.56);
                col = self.over_pm(col.xyz, col.w, col3, clamp(glow3 + line3, 0.0, 0.75));

                // 3. Mid harmonic ribbon (warm theme accent)
                let d2 = abs(p.y - y2);
                let glow2 = exp(-d2 * d2 * 0.075) * (0.14 + 0.20 * mid) * env;
                let line2 = exp(-d2 * d2 * 0.62) * (0.42 + 0.40 * mid) * env;
                let col2 = mix(self.accent.xyz, vec3(1.0, 0.92, 0.84), 0.30);
                col = self.over_pm(col.xyz, col.w, col2, clamp(glow2 + line2, 0.0, 0.88));

                // 4. Lead studio silk wave (crisp luminous core + soft halo)
                let d1 = abs(p.y - y1);
                let glow1 = exp(-d1 * d1 * 0.055) * (0.18 + 0.28 * energy) * env;
                let core1 = exp(-d1 * d1 * 0.55) * (0.64 + 0.34 * energy) * env;
                let spec1 = exp(-d1 * d1 * 1.90) * (0.45 + 0.45 * energy) * env;
                let col1_glow = mix(self.accent.xyz, vec3(1.0, 0.95, 0.90), 0.24);
                let col1_core = mix(self.accent.xyz, vec3(1.0, 1.0, 1.0), 0.68);
                col = self.over_pm(col.xyz, col.w, col1_glow, clamp(glow1, 0.0, 0.65));
                col = self.over_pm(col.xyz, col.w, col1_core, clamp(core1, 0.0, 0.92));
                col = self.over_pm(col.xyz, col.w, vec3(1.0, 1.0, 1.0), clamp(spec1 * 0.72, 0.0, 0.80));

                return vec4(clamp(col.xyz, 0.0, 1.0), clamp(col.w, 0.0, 0.96));
            }
        }
    }

    pub FerricColorPicker = {{FerricColorPicker}} {
        width: Fill,
        height: 138,
        draw_bg: {
            hue: 0.62
            sat: 0.45
            val: 0.08

            fn hsv_to_rgb(self, h: float, s: float, v: float) -> vec3 {
                let c = v * s;
                let hp = (h - floor(h)) * 6.0;
                let hp2 = hp - floor(hp * 0.5) * 2.0;
                let x = c * (1.0 - abs(hp2 - 1.0));
                let mut rgb = vec3(0.0, 0.0, 0.0);
                if (hp < 1.0) { rgb = vec3(c, x, 0.0); }
                else if (hp < 2.0) { rgb = vec3(x, c, 0.0); }
                else if (hp < 3.0) { rgb = vec3(0.0, c, x); }
                else if (hp < 4.0) { rgb = vec3(0.0, x, c); }
                else if (hp < 5.0) { rgb = vec3(x, 0.0, c); }
                else { rgb = vec3(c, 0.0, x); }
                let m = v - c;
                return rgb + vec3(m, m, m);
            }

            fn pixel(self) -> vec4 {
                let p = self.pos * self.rect_size;
                let sdf = Sdf2d::viewport(p);
                let w = max(self.rect_size.x, 40.0);
                let h = max(self.rect_size.y, 60.0);
                let hue_h = 16.0;
                let gap = 10.0;
                let sv_h = max(h - hue_h - gap, 24.0);
                let sv_y0 = 0.0;
                let hue_y0 = sv_h + gap;

                // 1. 2D Saturation-Value color square
                sdf.box(0.5, sv_y0 + 0.5, w - 1.0, sv_h - 1.0, 7.0);
                let u_sv = clamp(p.x / w, 0.0, 1.0);
                let v_sv = clamp(1.0 - (p.y - sv_y0) / sv_h, 0.0, 1.0);
                let sv_rgb = self.hsv_to_rgb(self.hue, u_sv, v_sv);
                sdf.fill_keep(vec4(sv_rgb, 1.0));
                sdf.stroke(vec4(1.0, 1.0, 1.0, 0.16), 1.0);

                // Crisp circular crosshair on SV pad
                let cx = clamp(self.sat, 0.0, 1.0) * (w - 14.0) + 7.0;
                let cy = sv_y0 + (1.0 - clamp(self.val, 0.0, 1.0)) * (sv_h - 14.0) + 7.0;
                let picked_rgb = self.hsv_to_rgb(self.hue, self.sat, self.val);
                sdf.circle(cx, cy, 7.0);
                sdf.fill_keep(vec4(picked_rgb, 1.0));
                sdf.stroke(#000000CC, 2.2);
                sdf.circle(cx, cy, 5.8);
                sdf.stroke(#FFFFFF, 1.6);

                // 2. Full 360-degree Rainbow Hue Spectrum bar
                sdf.box(0.5, hue_y0 + 0.5, w - 1.0, hue_h - 1.0, (hue_h - 1.0) * 0.25);
                let u_h = clamp(p.x / w, 0.0, 1.0);
                let hue_rgb = self.hsv_to_rgb(u_h, 1.0, 1.0);
                sdf.fill_keep(vec4(hue_rgb, 1.0));
                sdf.stroke(vec4(1.0, 1.0, 1.0, 0.16), 1.0);

                // Hue circular thumb
                let hx = clamp(self.hue, 0.0, 1.0) * (w - 16.0) + 8.0;
                let hy = hue_y0 + hue_h * 0.5;
                let pure_hue = self.hsv_to_rgb(self.hue, 1.0, 1.0);
                sdf.circle(hx, hy, 7.2);
                sdf.fill_keep(vec4(pure_hue, 1.0));
                sdf.stroke(#000000CC, 2.0);
                sdf.circle(hx, hy, 6.0);
                sdf.stroke(#FFFFFF, 1.6);

                return sdf.result;
            }
        }
    }

    pub FerricGlassStage = {{FerricGlassStage}} {
        width: Fill,
        height: Fill,
        flow: Overlay,
        draw_aurora: {
            stage_flags: vec4(0.0, 1.0, 0.048, 0.0),
            bg_params1: vec4(1.0, 0.0, 0.0, 0.0),
        }
        draw_blur_h: {
            texture src_tex: texture2d
            tex_step: vec2(0.001, 0.0)
            fn tap(self, uv: vec2) -> vec4 {
                return sample2d_rt(self.src_tex, clamp(uv, vec2(0.002, 0.002), vec2(0.998, 0.998)));
            }
            fn pixel(self) -> vec4 {
                let s = self.tex_step;
                let uv = self.pos;
                // Crystal-clear 11-tap separable Gaussian (matches Android Home Pill 7.5dp optical clarity)
                let mut acc = self.tap(uv) * 0.1746;
                acc = acc + (self.tap(uv + s * 1.1) + self.tap(uv - s * 1.1)) * 0.1578;
                acc = acc + (self.tap(uv + s * 2.3) + self.tap(uv - s * 2.3)) * 0.1211;
                acc = acc + (self.tap(uv + s * 3.6) + self.tap(uv - s * 3.6)) * 0.0775;
                acc = acc + (self.tap(uv + s * 5.0) + self.tap(uv - s * 5.0)) * 0.0407;
                acc = acc + (self.tap(uv + s * 6.5) + self.tap(uv - s * 6.5)) * 0.0156;
                return acc;
            }
        }
        draw_blur_v: {
            texture src_tex: texture2d
            tex_step: vec2(0.0, 0.001)
            fn tap(self, uv: vec2) -> vec4 {
                return sample2d_rt(self.src_tex, clamp(uv, vec2(0.002, 0.002), vec2(0.998, 0.998)));
            }
            fn pixel(self) -> vec4 {
                let s = self.tex_step;
                let uv = self.pos;
                let mut acc = self.tap(uv) * 0.1746;
                acc = acc + (self.tap(uv + s * 1.1) + self.tap(uv - s * 1.1)) * 0.1578;
                acc = acc + (self.tap(uv + s * 2.3) + self.tap(uv - s * 2.3)) * 0.1211;
                acc = acc + (self.tap(uv + s * 3.6) + self.tap(uv - s * 3.6)) * 0.0775;
                acc = acc + (self.tap(uv + s * 5.0) + self.tap(uv - s * 5.0)) * 0.0407;
                acc = acc + (self.tap(uv + s * 6.5) + self.tap(uv - s * 6.5)) * 0.0156;
                return acc;
            }
        }
        draw_blit: {
            texture backdrop: texture2d
            fn pixel(self) -> vec4 {
                return sample2d_rt(self.backdrop, self.pos);
            }
        }
    }

    pub FerricGlassPanel = {{FerricGlassPanel}} {
        width: Fill,
        height: Fit,
        draw_glass: {
            texture backdrop: texture2d
            has_backdrop: 0.0
            stage_pos: vec2(0.0, 0.0)
            stage_size: vec2(1280.0, 720.0)
            radius: 24.0
            bevel_width: 24.0
            extrusion: 6.5
            strength: 28.0
            aberration: 4.5
            is_pill: 0.0
            tint_alpha: 0.34
            tint_col: #0B101C
            accent_col: #E86A2C
            light_mode: 0.0

            fn sd_rrect_in(self, p: vec2, hs: vec2, r: float) -> float {
                let cr = clamp(r, 0.0, min(hs.x, hs.y));
                let q = abs(p) - hs + vec2(cr, cr);
                return -(length(max(q, vec2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - cr);
            }

            fn bevel_h(self, p: vec2, hs: vec2, r: float, bw: float, extr: float) -> float {
                // Exact C3-continuous Android Home Pill / iOS 26 meniscus (zero inner box seam)
                let d = self.sd_rrect_in(p, hs, r);
                let t = clamp(d / max(bw, 1.0), 0.0, 1.0);
                let q = 1.0 - t;
                let m = q * q * (2.0 - q);
                return extr * sqrt(max(1.0 - m * m, 0.0));
            }

            fn sample_bg(self, uv: vec2) -> vec3 {
                let c_uv = clamp(uv, vec2(0.002, 0.002), vec2(0.998, 0.998));
                let s = sample2d_rt(self.backdrop, c_uv);
                return s.xyz / max(s.w, 0.001);
            }

            fn boost_sat(self, rgb: vec3, sat: float) -> vec3 {
                let luma = dot(rgb, vec3(0.299, 0.587, 0.114));
                return clamp(mix(vec3(luma, luma, luma), rgb, sat), 0.0, 1.0);
            }

            fn pixel(self) -> vec4 {
                let sz = max(self.rect_size, vec2(2.0, 2.0));
                let hs = sz * 0.5;
                let p = self.pos * sz;
                let c = p - hs;
                let rad = mix(min(self.radius, min(hs.x, hs.y)), min(hs.x, hs.y), self.is_pill);
                let d = self.sd_rrect_in(c, hs, rad);
                let mask = smoothstep(-0.9, 0.9, d);
                if (mask <= 0.001) {
                    return vec4(0.0, 0.0, 0.0, 0.0);
                }

                let bw = clamp(self.bevel_width, 8.0, min(hs.x, hs.y) * 0.66);
                let extr = clamp(self.extrusion, 3.0, 16.0);
                let inv_stage = vec2(1.0 / max(self.stage_size.x, 1.0), 1.0 / max(self.stage_size.y, 1.0));
                let world_px = self.rect_pos + p;
                let uv0 = (world_px - self.stage_pos) * inv_stage;

                // Smooth C-infinity isotropic convex liquid dome magnification matching Android achromatic crystal glass
                let ref_rad = max(min(hs.x, hs.y), 12.0);
                let u_dom = c / (ref_rad * 1.40);
                let dome_px = -(u_dom / (1.0 + 0.42 * dot(u_dom, u_dom))) * min(ref_rad * 0.24, 15.0);

                // Ultra-clear crystal obsidian veil (matching Android Home Pill)
                let tint_dark = clamp(vec3(0.044, 0.052, 0.076) + self.accent_col.xyz * 0.04, 0.0, 1.0);
                let tint_light = vec3(0.96, 0.96, 0.98);
                let tint_rgb = mix(tint_dark, tint_light, self.light_mode);

                // C3-continuous 3D meniscus normal + exact GLSL/AGSL refract(vec3(0,0,1), n, 1/1.5)
                let eps = 2.0;
                let hL = self.bevel_h(c - vec2(eps, 0.0), hs, rad, bw, extr);
                let hR = self.bevel_h(c + vec2(eps, 0.0), hs, rad, bw, extr);
                let hD = self.bevel_h(c - vec2(0.0, eps), hs, rad, bw, extr);
                let hU = self.bevel_h(c + vec2(0.0, eps), hs, rad, bw, extr);
                let n = normalize(vec3(hL - hR, hD - hU, 2.0 * eps));

                let eta = 0.6666667;
                let cosi = clamp(n.z, 0.0, 1.0);
                let k = max(1.0 - eta * eta * (1.0 - cosi * cosi), 0.0);
                let ref_xy = -n.xy * (eta * cosi + sqrt(k));
                let ref_uv = uv0 + (dome_px + ref_xy * self.strength) * inv_stage;

                let mut glass_rgb = tint_rgb;
                if (self.has_backdrop > 0.5) {
                    // Pure achromatic single-tap optical refraction (zero rainbow RGB split, 3x fewer taps)
                    let refracted = self.sample_bg(ref_uv);
                    let vivid = self.boost_sat(refracted, 1.18);
                    // Adaptive contrast cushion strictly over bright refracted areas (lime/pink/white covers)
                    // so timestamps & seekbar stay razor-sharp while dark/mid regions stay crystal-clear
                    let bg_luma = dot(vivid, vec3(0.299, 0.587, 0.114));
                    let bright_guard = smoothstep(0.36, 0.78, bg_luma) * 0.34 * (1.0 - self.light_mode);
                    let eff_tint = clamp(self.tint_alpha + bright_guard, 0.08, 0.76);
                    glass_rgb = mix(vivid, tint_rgb, eff_tint);
                }

                // Tight crisp upper-lip specular sheen + soft lower bounce
                let top_sheen = (1.0 - smoothstep(0.0, 0.22, self.pos.y)) * (0.065 - 0.02 * self.light_mode);
                let bot_bounce = smoothstep(0.80, 1.0, self.pos.y) * 0.028;

                // Mirrored 45-degree physical Fresnel rim catchlight (1:1 parity with Android Home Pill)
                let fresnel = clamp(1.0 - cosi, 0.0, 1.0);
                let rim_dir = normalize(n.xy + vec2(1e-5, 0.0));
                let axis = abs(dot(rim_dir, vec2(0.7071068, 0.7071068)));
                let dir2 = axis * axis;
                let directional = dir2 * dir2;
                let outer_hairline = smoothstep(1.8, 0.0, d) * (0.14 + 0.44 * directional);
                let rim = fresnel * (0.14 + 0.86 * directional) * (0.74 - 0.24 * self.light_mode) + outer_hairline;
                let accent_glint = (fresnel * directional * 0.12) + outer_hairline * 0.10;

                glass_rgb = clamp(
                    glass_rgb
                        + vec3(top_sheen + bot_bounce + rim, top_sheen + bot_bounce + rim, top_sheen + bot_bounce + rim)
                        + self.accent_col.xyz * accent_glint,
                    0.0,
                    1.0
                );

                // Crisp status dot for floating capsule toast pills
                if (self.is_pill > 0.5) {
                    let dot_d = length(p - vec2(12.0, sz.y * 0.5)) - 2.8;
                    let dot_m = 1.0 - smoothstep(-0.7, 0.7, dot_d);
                    glass_rgb = mix(glass_rgb, self.accent_col.xyz, dot_m * 0.96);
                }

                return vec4(glass_rgb * mask, mask);
            }
        }
    }
}

#[derive(Clone, Debug, DefaultNone)]
pub enum FerricSliderAction {
    Changed(f64),
    Released(f64),
    None,
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawFerricSlider {
    #[deref]
    draw_super: DrawQuad,
    #[live(0.0_f32)]
    norm_val: f32,
    #[live(0.0_f32)]
    hover: f32,
    #[live(0.0_f32)]
    drag: f32,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricBarSlider {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawFerricSlider,
    #[live(0.0)]
    min: f64,
    #[live(1.0)]
    max: f64,
    #[live(0.0)]
    value: f64,
    #[live(false)]
    wheel_adjust: bool,
    #[live(0.05)]
    wheel_step: f64,
    #[rust]
    dragging: bool,
    #[rust]
    hover_target: f32,
    #[rust]
    drag_target: f32,
    #[rust]
    last_anim_t: f64,
    #[rust]
    anim_frame: NextFrame,
}

impl FerricBarSlider {
    fn update_from_abs(&mut self, cx: &mut Cx, abs_x: f64) -> f64 {
        let rect = self.draw_bg.area().rect(cx);
        let pad = 7.0;
        let w = (rect.size.x - pad * 2.0).max(2.0);
        let norm = ((abs_x - (rect.pos.x + pad)) / w).clamp(0.0, 1.0);
        self.value = self.min + norm * (self.max - self.min);
        self.draw_bg.norm_val = norm as f32;
        self.draw_bg.redraw(cx);
        self.value
    }
}

impl Widget for FerricBarSlider {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        if let Some(nf) = self.anim_frame.is_event(event) {
            let dt = if self.last_anim_t > 0.0 {
                (nf.time - self.last_anim_t).clamp(0.004, 0.045)
            } else {
                0.016
            };
            self.last_anim_t = nf.time;
            let kh = (1.0 - (-8.0 * dt).exp()) as f32;
            let kd = (1.0 - (-10.5 * dt).exp()) as f32;
            self.draw_bg.hover += (self.hover_target - self.draw_bg.hover) * kh;
            self.draw_bg.drag += (self.drag_target - self.draw_bg.drag) * kd;
            let done = (self.hover_target - self.draw_bg.hover).abs() < 0.006
                && (self.drag_target - self.draw_bg.drag).abs() < 0.006;
            if done {
                self.draw_bg.hover = self.hover_target;
                self.draw_bg.drag = self.drag_target;
                self.last_anim_t = 0.0;
            } else {
                self.anim_frame = cx.new_next_frame();
            }
            self.draw_bg.redraw(cx);
        }

        let uid = self.widget_uid();
        match event.hits(cx, self.draw_bg.area()) {
            Hit::FingerHoverIn(_) => {
                cx.set_cursor(MouseCursor::Hand);
                self.hover_target = 1.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerHoverOut(_) => {
                self.hover_target = 0.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerScroll(fs) if self.wheel_adjust => {
                let step = self.wheel_step.abs().max(0.01);
                let delta = if fs.scroll.y < 0.0 { step } else { -step };
                let next = (self.value + delta).clamp(self.min, self.max);
                if (next - self.value).abs() > 1e-6 {
                    self.value = next;
                    let span = (self.max - self.min).abs().max(1e-6);
                    self.draw_bg.norm_val = ((self.value - self.min) / span).clamp(0.0, 1.0) as f32;
                    self.draw_bg.hover = 1.0;
                    self.hover_target = 1.0;
                    self.anim_frame = cx.new_next_frame();
                    self.draw_bg.redraw(cx);
                    cx.widget_action(uid, &scope.path, FerricSliderAction::Changed(next));
                    cx.widget_action(uid, &scope.path, FerricSliderAction::Released(next));
                }
            }
            Hit::FingerDown(fe) => {
                self.dragging = true;
                self.drag_target = 1.0;
                self.anim_frame = cx.new_next_frame();
                let v = self.update_from_abs(cx, fe.abs.x);
                cx.widget_action(uid, &scope.path, FerricSliderAction::Changed(v));
            }
            Hit::FingerMove(fe) if self.dragging => {
                let v = self.update_from_abs(cx, fe.abs.x);
                cx.widget_action(uid, &scope.path, FerricSliderAction::Changed(v));
            }
            Hit::FingerUp(fe) if self.dragging => {
                self.dragging = false;
                self.drag_target = 0.0;
                self.anim_frame = cx.new_next_frame();
                let v = self.update_from_abs(cx, fe.abs.x);
                cx.widget_action(uid, &scope.path, FerricSliderAction::Released(v));
            }
            _ => {}
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        let span = (self.max - self.min).abs().max(1e-6);
        self.draw_bg.norm_val = ((self.value - self.min) / span).clamp(0.0, 1.0) as f32;
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

impl FerricBarSliderRef {
    pub fn set_value(&self, cx: &mut Cx, val: f64) {
        if let Some(mut inner) = self.borrow_mut()
            && !inner.dragging
        {
            let clamped = val.clamp(inner.min, inner.max);
            if (inner.value - clamped).abs() > 2.5e-3 {
                inner.value = clamped;
                inner.draw_bg.redraw(cx);
            }
        }
    }

    pub fn changed(&self, actions: &Actions) -> Option<f64> {
        let mut last = None;
        for action in actions.filter_widget_actions(self.widget_uid()) {
            if let FerricSliderAction::Changed(v) = action.cast() {
                last = Some(v);
            }
        }
        last
    }

    pub fn released(&self, actions: &Actions) -> Option<f64> {
        let mut last = None;
        for action in actions.filter_widget_actions(self.widget_uid()) {
            if let FerricSliderAction::Released(v) = action.cast() {
                last = Some(v);
            }
        }
        last
    }
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricVertSlider {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawFerricSlider,
    #[live(-12.0)]
    min: f64,
    #[live(12.0)]
    max: f64,
    #[live(0.0)]
    value: f64,
    #[rust]
    dragging: bool,
}

impl FerricVertSlider {
    fn update_from_abs(&mut self, cx: &mut Cx, abs_y: f64) -> f64 {
        let rect = self.draw_bg.area().rect(cx);
        let pad = 9.0;
        let h = (rect.size.y - pad * 2.0).max(4.0);
        let norm = (1.0 - (abs_y - (rect.pos.y + pad)) / h).clamp(0.0, 1.0);
        self.value = self.min + norm * (self.max - self.min);
        self.draw_bg.norm_val = norm as f32;
        self.draw_bg.redraw(cx);
        self.value
    }
}

impl Widget for FerricVertSlider {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        let uid = self.widget_uid();
        match event.hits(cx, self.draw_bg.area()) {
            Hit::FingerHoverIn(_) => {
                cx.set_cursor(MouseCursor::Hand);
                self.draw_bg.hover = 1.0;
                self.draw_bg.redraw(cx);
            }
            Hit::FingerHoverOut(_) => {
                self.draw_bg.hover = 0.0;
                self.draw_bg.redraw(cx);
            }
            Hit::FingerDown(fe) => {
                if fe.tap_count >= 2 {
                    self.value = 0.0;
                    self.draw_bg.redraw(cx);
                    cx.widget_action(uid, &scope.path, FerricSliderAction::Changed(0.0));
                    cx.widget_action(uid, &scope.path, FerricSliderAction::Released(0.0));
                    return;
                }
                self.dragging = true;
                self.draw_bg.drag = 1.0;
                let v = self.update_from_abs(cx, fe.abs.y);
                cx.widget_action(uid, &scope.path, FerricSliderAction::Changed(v));
            }
            Hit::FingerMove(fe) if self.dragging => {
                let v = self.update_from_abs(cx, fe.abs.y);
                cx.widget_action(uid, &scope.path, FerricSliderAction::Changed(v));
            }
            Hit::FingerUp(fe) if self.dragging => {
                self.dragging = false;
                self.draw_bg.drag = 0.0;
                let v = self.update_from_abs(cx, fe.abs.y);
                cx.widget_action(uid, &scope.path, FerricSliderAction::Released(v));
            }
            _ => {}
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        let span = (self.max - self.min).abs().max(1e-6);
        self.draw_bg.norm_val = ((self.value - self.min) / span).clamp(0.0, 1.0) as f32;
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

impl FerricVertSliderRef {
    pub fn set_value(&self, cx: &mut Cx, val: f64) {
        if let Some(mut inner) = self.borrow_mut()
            && !inner.dragging
        {
            let clamped = val.clamp(inner.min, inner.max);
            if (inner.value - clamped).abs() > 2.5e-3 {
                inner.value = clamped;
                inner.draw_bg.redraw(cx);
            }
        }
    }

    pub fn changed(&self, actions: &Actions) -> Option<f64> {
        let mut last = None;
        for action in actions.filter_widget_actions(self.widget_uid()) {
            if let FerricSliderAction::Changed(v) = action.cast() {
                last = Some(v);
            }
        }
        last
    }

    pub fn released(&self, actions: &Actions) -> Option<f64> {
        let mut last = None;
        for action in actions.filter_widget_actions(self.widget_uid()) {
            if let FerricSliderAction::Released(v) = action.cast() {
                last = Some(v);
            }
        }
        last
    }
}

#[derive(Clone, Debug, DefaultNone)]
pub enum FerricToggleAction {
    Toggled(bool),
    None,
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawFerricToggle {
    #[deref]
    draw_super: DrawQuad,
    #[live(0.0_f32)]
    active: f32,
    #[live(0.0_f32)]
    hover: f32,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricToggle {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawFerricToggle,
    #[live(false)]
    is_on: bool,
    #[rust]
    visual_active: f32,
    #[rust]
    visual_hover: f32,
    #[rust]
    hover_target: f32,
    #[rust]
    visual_synced: bool,
    #[rust]
    last_anim_t: f64,
    #[rust]
    anim_frame: NextFrame,
}

impl Widget for FerricToggle {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        if let Some(nf) = self.anim_frame.is_event(event) {
            let dt = if self.last_anim_t > 0.0 {
                (nf.time - self.last_anim_t).clamp(0.004, 0.045)
            } else {
                0.016
            };
            self.last_anim_t = nf.time;
            let k = (1.0 - (-8.2 * dt).exp()) as f32;
            let target_a = if self.is_on { 1.0_f32 } else { 0.0_f32 };
            let target_h = self.hover_target;
            self.visual_active += (target_a - self.visual_active) * k;
            self.visual_hover += (target_h - self.visual_hover) * k;
            if (target_a - self.visual_active).abs() < 0.005 {
                self.visual_active = target_a;
            }
            if (target_h - self.visual_hover).abs() < 0.005 {
                self.visual_hover = target_h;
            }
            self.draw_bg.active = self.visual_active;
            self.draw_bg.hover = self.visual_hover;
            self.draw_bg.redraw(cx);
            if (target_a - self.visual_active).abs() > 0.005
                || (target_h - self.visual_hover).abs() > 0.005
            {
                self.anim_frame = cx.new_next_frame();
            } else {
                self.last_anim_t = 0.0;
            }
        }
        let uid = self.widget_uid();
        match event.hits(cx, self.draw_bg.area()) {
            Hit::FingerHoverIn(_) => {
                cx.set_cursor(MouseCursor::Hand);
                self.hover_target = 1.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerHoverOut(_) => {
                self.hover_target = 0.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerUp(fe) if fe.is_over => {
                self.is_on = !self.is_on;
                self.visual_synced = true;
                self.anim_frame = cx.new_next_frame();
                cx.widget_action(uid, &scope.path, FerricToggleAction::Toggled(self.is_on));
            }
            _ => {}
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        if !self.visual_synced {
            self.visual_synced = true;
            self.visual_active = if self.is_on { 1.0 } else { 0.0 };
        }
        self.draw_bg.active = self.visual_active;
        self.draw_bg.hover = self.visual_hover;
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

impl FerricToggleRef {
    pub fn set_active(&self, cx: &mut Cx, active: bool) {
        if let Some(mut inner) = self.borrow_mut() {
            let changed = inner.is_on != active;
            inner.is_on = active;
            if !inner.visual_synced {
                inner.visual_synced = true;
                inner.visual_active = if active { 1.0 } else { 0.0 };
                inner.draw_bg.active = inner.visual_active;
                inner.draw_bg.redraw(cx);
            } else if changed {
                inner.anim_frame = cx.new_next_frame();
            }
        }
    }

    pub fn toggled(&self, actions: &Actions) -> Option<bool> {
        match actions.find_widget_action(self.widget_uid()).cast() {
            FerricToggleAction::Toggled(b) => Some(b),
            FerricToggleAction::None => None,
        }
    }
}

#[derive(Clone, Debug, DefaultNone)]
pub enum FerricWinBtnAction {
    Clicked,
    None,
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawFerricWinBtn {
    #[deref]
    draw_super: DrawQuad,
    #[live(0.0_f32)]
    kind: f32,
    #[live(0.0_f32)]
    is_maximized: f32,
    #[live(0.0_f32)]
    hover: f32,
    #[live(0.0_f32)]
    down: f32,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricWinBtn {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawFerricWinBtn,
    #[rust]
    hover_target: f32,
    #[rust]
    down_target: f32,
    #[rust]
    last_anim_t: f64,
    #[rust]
    anim_frame: NextFrame,
}

impl Widget for FerricWinBtn {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        if let Some(nf) = self.anim_frame.is_event(event) {
            let dt = if self.last_anim_t > 0.0 {
                (nf.time - self.last_anim_t).clamp(0.004, 0.045)
            } else {
                0.016
            };
            self.last_anim_t = nf.time;
            let kh = (1.0 - (-8.0 * dt).exp()) as f32;
            let kd = (1.0 - (-10.5 * dt).exp()) as f32;
            self.draw_bg.hover += (self.hover_target - self.draw_bg.hover) * kh;
            self.draw_bg.down += (self.down_target - self.draw_bg.down) * kd;
            let done = (self.hover_target - self.draw_bg.hover).abs() < 0.006
                && (self.down_target - self.draw_bg.down).abs() < 0.006;
            if done {
                self.draw_bg.hover = self.hover_target;
                self.draw_bg.down = self.down_target;
                self.last_anim_t = 0.0;
            } else {
                self.anim_frame = cx.new_next_frame();
            }
            self.draw_bg.redraw(cx);
        }
        let uid = self.widget_uid();
        match event.hits(cx, self.draw_bg.area()) {
            Hit::FingerHoverIn(_) => {
                cx.set_cursor(MouseCursor::Hand);
                self.hover_target = 1.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerHoverOut(_) => {
                self.hover_target = 0.0;
                self.down_target = 0.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerDown(_) => {
                self.down_target = 1.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerUp(fe) => {
                self.down_target = 0.0;
                if fe.is_over {
                    self.hover_target = 0.0;
                    self.draw_bg.hover = 0.0;
                    self.draw_bg.down = 0.0;
                    self.draw_bg.redraw(cx);
                    cx.widget_action(uid, &scope.path, FerricWinBtnAction::Clicked);
                } else {
                    self.anim_frame = cx.new_next_frame();
                }
            }
            _ => {}
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

impl FerricWinBtnRef {
    pub fn clicked(&self, actions: &Actions) -> bool {
        matches!(
            actions.find_widget_action(self.widget_uid()).cast(),
            FerricWinBtnAction::Clicked
        )
    }

    pub fn set_maximized(&self, cx: &mut Cx, maximized: bool) {
        if let Some(mut inner) = self.borrow_mut() {
            let next = if maximized { 1.0 } else { 0.0 };
            if (inner.draw_bg.is_maximized - next).abs() > 0.1 {
                inner.draw_bg.is_maximized = next;
                inner.draw_bg.redraw(cx);
            }
        }
    }
}

#[derive(Clone, Debug, DefaultNone)]
pub enum FerricPlayBtnAction {
    Clicked,
    None,
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawFerricPlayBtn {
    #[deref]
    draw_super: DrawQuad,
    #[live(0.0_f32)]
    playing: f32,
    #[live(0.0_f32)]
    hover: f32,
    #[live(0.0_f32)]
    down: f32,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricPlayBtn {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawFerricPlayBtn,
    #[rust]
    hover_target: f32,
    #[rust]
    down_target: f32,
    #[rust]
    playing_target: f32,
    #[rust]
    playing_synced: bool,
    #[rust]
    last_anim_t: f64,
    #[rust]
    anim_frame: NextFrame,
}

impl Widget for FerricPlayBtn {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        if let Some(nf) = self.anim_frame.is_event(event) {
            let dt = if self.last_anim_t > 0.0 {
                (nf.time - self.last_anim_t).clamp(0.004, 0.045)
            } else {
                0.016
            };
            self.last_anim_t = nf.time;
            let kh = (1.0 - (-8.0 * dt).exp()) as f32;
            let kd = (1.0 - (-10.5 * dt).exp()) as f32;
            let kp = (1.0 - (-8.2 * dt).exp()) as f32;
            self.draw_bg.hover += (self.hover_target - self.draw_bg.hover) * kh;
            self.draw_bg.down += (self.down_target - self.draw_bg.down) * kd;
            self.draw_bg.playing += (self.playing_target - self.draw_bg.playing) * kp;
            let done = (self.hover_target - self.draw_bg.hover).abs() < 0.006
                && (self.down_target - self.draw_bg.down).abs() < 0.006
                && (self.playing_target - self.draw_bg.playing).abs() < 0.005;
            if done {
                self.draw_bg.hover = self.hover_target;
                self.draw_bg.down = self.down_target;
                self.draw_bg.playing = self.playing_target;
                self.last_anim_t = 0.0;
            } else {
                self.anim_frame = cx.new_next_frame();
            }
            self.draw_bg.redraw(cx);
        }
        let uid = self.widget_uid();
        match event.hits(cx, self.draw_bg.area()) {
            Hit::FingerHoverIn(_) => {
                cx.set_cursor(MouseCursor::Hand);
                self.hover_target = 1.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerHoverOut(_) => {
                self.hover_target = 0.0;
                self.down_target = 0.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerDown(_) => {
                self.down_target = 1.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerUp(fe) => {
                self.down_target = 0.0;
                self.anim_frame = cx.new_next_frame();
                if fe.is_over {
                    cx.widget_action(uid, &scope.path, FerricPlayBtnAction::Clicked);
                }
            }
            _ => {}
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

impl FerricPlayBtnRef {
    pub fn clicked(&self, actions: &Actions) -> bool {
        matches!(
            actions.find_widget_action(self.widget_uid()).cast(),
            FerricPlayBtnAction::Clicked
        )
    }

    pub fn set_playing(&self, cx: &mut Cx, playing: bool) {
        if let Some(mut inner) = self.borrow_mut() {
            let next = if playing { 1.0 } else { 0.0 };
            if !inner.playing_synced {
                inner.playing_synced = true;
                inner.playing_target = next;
                inner.draw_bg.playing = next;
                inner.draw_bg.redraw(cx);
            } else if (inner.playing_target - next).abs() > 0.1 {
                inner.playing_target = next;
                inner.anim_frame = cx.new_next_frame();
            }
        }
    }
}

#[derive(Clone, Debug, DefaultNone)]
pub enum FerricRepeatBtnAction {
    Clicked,
    None,
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawFerricRepeatBtn {
    #[deref]
    draw_super: DrawQuad,
    #[live(0.0_f32)]
    mode: f32,
    #[live(0.0_f32)]
    hover: f32,
    #[live(0.0_f32)]
    down: f32,
    #[live(0.0_f32)]
    pulse: f32,
    #[live(0.0_f32)]
    light_mode: f32,
    #[live(0.0_f32)]
    acrylic_on: f32,
    #[live]
    fg_col: Vec4,
    #[live]
    fg_hover: Vec4,
    #[live]
    stage_pos: Vec2,
    #[live]
    stage_size: Vec2,
    #[live(0.0_f32)]
    has_backdrop: f32,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricRepeatBtn {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawFerricRepeatBtn,
    #[rust]
    hover_target: f32,
    #[rust]
    down_target: f32,
    #[rust]
    pulse_active: bool,
    #[rust]
    pulse_last_t: f64,
    #[rust]
    anim_frame: NextFrame,
}

impl Widget for FerricRepeatBtn {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        if let Some(nf) = self.anim_frame.is_event(event) {
            let dt = if self.pulse_last_t > 0.0 {
                (nf.time - self.pulse_last_t).clamp(0.004, 0.045) as f32
            } else {
                0.016
            };
            self.pulse_last_t = nf.time;
            let kh = (1.0 - (-15.0 * f64::from(dt)).exp()) as f32;
            let kd = (1.0 - (-19.0 * f64::from(dt)).exp()) as f32;
            self.draw_bg.hover += (self.hover_target - self.draw_bg.hover) * kh;
            self.draw_bg.down += (self.down_target - self.draw_bg.down) * kd;
            if self.pulse_active {
                self.draw_bg.pulse += dt / 0.32_f32;
                if self.draw_bg.pulse >= 1.0 {
                    self.draw_bg.pulse = 0.0;
                    self.pulse_active = false;
                    self.pulse_last_t = 0.0;
                }
            }
            let done = (self.hover_target - self.draw_bg.hover).abs() < 0.008
                && (self.down_target - self.draw_bg.down).abs() < 0.008
                && !self.pulse_active;
            if done {
                self.draw_bg.hover = self.hover_target;
                self.draw_bg.down = self.down_target;
                self.pulse_last_t = 0.0;
            } else {
                self.anim_frame = cx.new_next_frame();
            }
            self.draw_bg.redraw(cx);
        }
        let uid = self.widget_uid();
        match event.hits(cx, self.draw_bg.area()) {
            Hit::FingerHoverIn(_) => {
                cx.set_cursor(MouseCursor::Hand);
                self.hover_target = 1.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerHoverOut(_) => {
                self.hover_target = 0.0;
                self.down_target = 0.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerDown(_) => {
                self.down_target = 1.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerUp(fe) => {
                self.down_target = 0.0;
                self.anim_frame = cx.new_next_frame();
                if fe.is_over {
                    cx.widget_action(uid, &scope.path, FerricRepeatBtnAction::Clicked);
                }
            }
            _ => {}
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        if self.draw_bg.acrylic_on > 1.4 {
            let snap = LIQUID_GLASS_BACKDROP
                .with(|cell| cell.borrow().clone())
                .or_else(|| {
                    LIQUID_GLASS_BG_BLUR.with(|cell| {
                        cell.borrow().as_ref().map(|(tex, sz)| {
                            (
                                tex.clone(),
                                Rect {
                                    pos: dvec2(0.0, 0.0),
                                    size: dvec2(f64::from(sz.x), f64::from(sz.y)),
                                },
                            )
                        })
                    })
                });
            if let Some((tex, stage_rect)) = snap {
                self.draw_bg.draw_vars.set_texture(0, &tex);
                self.draw_bg.stage_pos = stage_rect.pos.into();
                self.draw_bg.stage_size = stage_rect.size.into();
                self.draw_bg.has_backdrop = 1.0;
            } else {
                self.draw_bg.draw_vars.empty_texture(0);
                self.draw_bg.has_backdrop = 0.0;
            }
        } else {
            self.draw_bg.draw_vars.empty_texture(0);
            self.draw_bg.has_backdrop = 0.0;
        }
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

impl FerricRepeatBtnRef {
    pub fn clicked(&self, actions: &Actions) -> bool {
        matches!(
            actions.find_widget_action(self.widget_uid()).cast(),
            FerricRepeatBtnAction::Clicked
        )
    }

    pub fn set_state(
        &self,
        cx: &mut Cx,
        mode: f32,
        fg_col: Vec4,
        fg_hover: Vec4,
        light_mode: f32,
        acrylic_on: f32,
    ) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.draw_bg.mode = mode;
            inner.draw_bg.fg_col = fg_col;
            inner.draw_bg.fg_hover = fg_hover;
            inner.draw_bg.light_mode = light_mode;
            inner.draw_bg.acrylic_on = acrylic_on;
            inner.draw_bg.redraw(cx);
        }
    }

    pub fn trigger_anim(&self, cx: &mut Cx) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.draw_bg.pulse = 0.005;
            inner.pulse_active = true;
            inner.pulse_last_t = 0.0;
            inner.anim_frame = cx.new_next_frame();
            inner.draw_bg.redraw(cx);
        }
    }
}

#[derive(Clone, Debug, DefaultNone)]
pub enum FerricVolumeBtnAction {
    Clicked,
    None,
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawFerricVolumeBtn {
    #[deref]
    draw_super: DrawQuad,
    #[live(2.0_f32)]
    level_mode: f32,
    #[live(0.0_f32)]
    hover: f32,
    #[live(0.0_f32)]
    down: f32,
    #[live(0.0_f32)]
    pulse: f32,
    #[live(0.0_f32)]
    light_mode: f32,
    #[live(0.0_f32)]
    acrylic_on: f32,
    #[live]
    fg_col: Vec4,
    #[live]
    fg_hover: Vec4,
    #[live]
    stage_pos: Vec2,
    #[live]
    stage_size: Vec2,
    #[live(0.0_f32)]
    has_backdrop: f32,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricVolumeBtn {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawFerricVolumeBtn,
    #[rust]
    hover_target: f32,
    #[rust]
    down_target: f32,
    #[rust]
    pulse_active: bool,
    #[rust]
    pulse_last_t: f64,
    #[rust]
    anim_frame: NextFrame,
}

impl Widget for FerricVolumeBtn {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        if let Some(nf) = self.anim_frame.is_event(event) {
            let dt = if self.pulse_last_t > 0.0 {
                (nf.time - self.pulse_last_t).clamp(0.004, 0.045) as f32
            } else {
                0.016
            };
            self.pulse_last_t = nf.time;
            let kh = (1.0 - (-15.0 * f64::from(dt)).exp()) as f32;
            let kd = (1.0 - (-19.0 * f64::from(dt)).exp()) as f32;
            self.draw_bg.hover += (self.hover_target - self.draw_bg.hover) * kh;
            self.draw_bg.down += (self.down_target - self.draw_bg.down) * kd;
            if self.pulse_active {
                self.draw_bg.pulse += dt / 0.32_f32;
                if self.draw_bg.pulse >= 1.0 {
                    self.draw_bg.pulse = 0.0;
                    self.pulse_active = false;
                    self.pulse_last_t = 0.0;
                }
            }
            let done = (self.hover_target - self.draw_bg.hover).abs() < 0.008
                && (self.down_target - self.draw_bg.down).abs() < 0.008
                && !self.pulse_active;
            if done {
                self.draw_bg.hover = self.hover_target;
                self.draw_bg.down = self.down_target;
                self.pulse_last_t = 0.0;
            } else {
                self.anim_frame = cx.new_next_frame();
            }
            self.draw_bg.redraw(cx);
        }
        let uid = self.widget_uid();
        match event.hits(cx, self.draw_bg.area()) {
            Hit::FingerHoverIn(_) => {
                cx.set_cursor(MouseCursor::Hand);
                self.hover_target = 1.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerHoverOut(_) => {
                self.hover_target = 0.0;
                self.down_target = 0.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerDown(_) => {
                self.down_target = 1.0;
                self.anim_frame = cx.new_next_frame();
            }
            Hit::FingerUp(fe) => {
                self.down_target = 0.0;
                self.anim_frame = cx.new_next_frame();
                if fe.is_over {
                    cx.widget_action(uid, &scope.path, FerricVolumeBtnAction::Clicked);
                }
            }
            _ => {}
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        if self.draw_bg.acrylic_on > 1.4 {
            let snap = LIQUID_GLASS_BACKDROP
                .with(|cell| cell.borrow().clone())
                .or_else(|| {
                    LIQUID_GLASS_BG_BLUR.with(|cell| {
                        cell.borrow().as_ref().map(|(tex, sz)| {
                            (
                                tex.clone(),
                                Rect {
                                    pos: dvec2(0.0, 0.0),
                                    size: dvec2(f64::from(sz.x), f64::from(sz.y)),
                                },
                            )
                        })
                    })
                });
            if let Some((tex, stage_rect)) = snap {
                self.draw_bg.draw_vars.set_texture(0, &tex);
                self.draw_bg.stage_pos = stage_rect.pos.into();
                self.draw_bg.stage_size = stage_rect.size.into();
                self.draw_bg.has_backdrop = 1.0;
            } else {
                self.draw_bg.draw_vars.empty_texture(0);
                self.draw_bg.has_backdrop = 0.0;
            }
        } else {
            self.draw_bg.draw_vars.empty_texture(0);
            self.draw_bg.has_backdrop = 0.0;
        }
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

impl FerricVolumeBtnRef {
    pub fn clicked(&self, actions: &Actions) -> bool {
        matches!(
            actions.find_widget_action(self.widget_uid()).cast(),
            FerricVolumeBtnAction::Clicked
        )
    }

    pub fn set_state(
        &self,
        cx: &mut Cx,
        level_mode: f32,
        fg_col: Vec4,
        fg_hover: Vec4,
        light_mode: f32,
        acrylic_on: f32,
    ) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.draw_bg.level_mode = level_mode;
            inner.draw_bg.fg_col = fg_col;
            inner.draw_bg.fg_hover = fg_hover;
            inner.draw_bg.light_mode = light_mode;
            inner.draw_bg.acrylic_on = acrylic_on;
            inner.draw_bg.redraw(cx);
        }
    }

    pub fn trigger_anim(&self, cx: &mut Cx) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.draw_bg.pulse = 0.005;
            inner.pulse_active = true;
            inner.pulse_last_t = 0.0;
            inner.anim_frame = cx.new_next_frame();
            inner.draw_bg.redraw(cx);
        }
    }

    pub fn area(&self) -> Area {
        if let Some(inner) = self.borrow() {
            inner.draw_bg.area()
        } else {
            Area::Empty
        }
    }
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawFerricEqGraph {
    #[deref]
    draw_super: DrawQuad,
    #[live(1.0_f32)]
    enabled: f32,
    #[live]
    c0: Vec4,
    #[live]
    c1: Vec4,
    #[live]
    c2: Vec4,
    #[live]
    c3: Vec4,
    #[live]
    c4: Vec4,
    #[live]
    c5: Vec4,
    #[live]
    gy0: Vec4,
    #[live]
    gy1: Vec4,
    #[live]
    gy2: Vec4,
    #[live]
    gx0: Vec4,
    #[live]
    gx1: Vec4,
    #[live]
    gx2: Vec4,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricEqGraph {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawFerricEqGraph,
}

impl Widget for FerricEqGraph {
    fn handle_event(&mut self, _cx: &mut Cx, _event: &Event, _scope: &mut Scope) {}

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

impl FerricEqGraphRef {
    pub fn set_config(&self, cx: &mut Cx, eq: &ferric_core::eq::EqConfig) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.draw_bg.enabled = if eq.enabled { 1.0 } else { 0.0 };
            let samples = eq.sample_response_curve(24, 48_000);
            let s = |i: usize| samples.get(i).copied().unwrap_or(0.0);
            inner.draw_bg.c0 = vec4(s(0), s(1), s(2), s(3));
            inner.draw_bg.c1 = vec4(s(4), s(5), s(6), s(7));
            inner.draw_bg.c2 = vec4(s(8), s(9), s(10), s(11));
            inner.draw_bg.c3 = vec4(s(12), s(13), s(14), s(15));
            inner.draw_bg.c4 = vec4(s(16), s(17), s(18), s(19));
            inner.draw_bg.c5 = vec4(s(20), s(21), s(22), s(23));

            let min_log = 20.0_f32.log10();
            let span_log = 20_000.0_f32.log10() - min_log;
            let mut node_y = [0.0_f32; 10];
            let mut node_x = [0.0_f32; 10];
            for (i, &def_f) in ferric_core::eq::STANDARD_10_BAND_FREQS.iter().enumerate() {
                let f = eq
                    .bands
                    .get(i)
                    .map(|b| b.freq_hz.clamp(20.0, 20_000.0))
                    .unwrap_or(def_f);
                node_x[i] = ((f.log10() - min_log) / span_log).clamp(0.0, 1.0);
                node_y[i] = eq.response_db_at(f, 48_000);
            }
            inner.draw_bg.gy0 = vec4(node_y[0], node_y[1], node_y[2], node_y[3]);
            inner.draw_bg.gy1 = vec4(node_y[4], node_y[5], node_y[6], node_y[7]);
            inner.draw_bg.gy2 = vec4(node_y[8], node_y[9], 0.0, 0.0);
            inner.draw_bg.gx0 = vec4(node_x[0], node_x[1], node_x[2], node_x[3]);
            inner.draw_bg.gx1 = vec4(node_x[4], node_x[5], node_x[6], node_x[7]);
            inner.draw_bg.gx2 = vec4(node_x[8], node_x[9], 0.0, 0.0);
            inner.draw_bg.redraw(cx);
        }
    }
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricQrView {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawColor,
    #[live]
    draw_mod: DrawColor,
    #[rust]
    qr_size: usize,
    #[rust]
    modules: Vec<bool>,
}

impl Widget for FerricQrView {
    fn handle_event(&mut self, _cx: &mut Cx, _event: &Event, _scope: &mut Scope) {}

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        let rect = cx.walk_turtle(walk);
        self.draw_bg.draw_abs(cx, rect);
        if self.qr_size > 0 && self.modules.len() >= self.qr_size * self.qr_size {
            let quiet = 3usize;
            let total = (self.qr_size + quiet * 2) as f64;
            let side = rect.size.x.min(rect.size.y);
            let cell = (side / total).max(1.0);
            let ox = rect.pos.x + (rect.size.x - cell * total) * 0.5;
            let oy = rect.pos.y + (rect.size.y - cell * total) * 0.5;
            for y in 0..self.qr_size {
                for x in 0..self.qr_size {
                    if self.modules[y * self.qr_size + x] {
                        self.draw_mod.draw_abs(
                            cx,
                            Rect {
                                pos: dvec2(
                                    ox + (x + quiet) as f64 * cell,
                                    oy + (y + quiet) as f64 * cell,
                                ),
                                size: dvec2(cell + 0.35, cell + 0.35),
                            },
                        );
                    }
                }
            }
        }
        DrawStep::done()
    }
}

impl FerricQrViewRef {
    pub fn set_matrix(&self, cx: &mut Cx, size: usize, modules: Vec<bool>) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.qr_size = size;
            inner.modules = modules;
            inner.draw_bg.redraw(cx);
        }
    }
}

#[derive(Clone, Debug, DefaultNone)]
pub enum FerricCoverArtAction {
    Clicked,
    None,
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawFerricCoverArt {
    #[deref]
    draw_super: DrawQuad,
    #[live(0.0_f32)]
    has_image: f32,
    #[live(1.0_f32)]
    img_aspect: f32,
    #[live(12.0_f32)]
    radius: f32,
    #[live(0.0_f32)]
    circle: f32,
    #[live(0.0_f32)]
    playing: f32,
    #[live(0.5_f32)]
    level: f32,
    #[live(0.0_f32)]
    eq_time: f32,
    #[live(0.0_f32)]
    hover: f32,
    #[live(0.5_f32)]
    hover_x: f32,
    #[live(0.5_f32)]
    hover_y: f32,
    #[live(0.0_f32)]
    hero: f32,
    #[live(1.0_f32)]
    opacity: f32,
    #[live]
    accent: Vec4,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricCoverArt {
    #[live(true)]
    visible: bool,
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawFerricCoverArt,
    #[rust]
    texture: Option<Texture>,
    #[rust]
    hover_target: f32,
    #[rust]
    hover_tx: f32,
    #[rust]
    hover_ty: f32,
    #[rust]
    last_anim_t: f64,
    #[rust]
    frame_scheduled: bool,
    #[rust]
    missed_draws: u8,
    #[rust]
    anim_frame: NextFrame,
}

thread_local! {
    static COVER_ART_ANIM_PAUSED: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
}

pub fn set_cover_art_anim_paused(paused: bool) {
    COVER_ART_ANIM_PAUSED.with(|c| c.set(paused));
}

#[inline]
fn cover_art_anim_paused() -> bool {
    COVER_ART_ANIM_PAUSED.with(std::cell::Cell::get)
}

impl FerricCoverArt {
    fn sync_anim_frame(&mut self, cx: &mut Cx) {
        let want_hover = (self.hover_target - self.draw_bg.hover).abs() >= 0.006
            || (self.hover_tx - self.draw_bg.hover_x).abs() >= 0.006
            || (self.hover_ty - self.draw_bg.hover_y).abs() >= 0.006;
        let want_eq = self.visible && self.draw_bg.playing > 0.5 && !cover_art_anim_paused();
        if want_hover || want_eq {
            if !self.frame_scheduled {
                self.frame_scheduled = true;
                self.last_anim_t = 0.0;
                self.anim_frame = cx.new_next_frame();
            }
        } else {
            self.frame_scheduled = false;
            self.last_anim_t = 0.0;
            self.anim_frame = NextFrame::default();
        }
    }
}

impl Widget for FerricCoverArt {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        if !self.visible {
            return;
        }
        if let Some(nf) = self.anim_frame.is_event(event) {
            let want_eq = self.visible && self.draw_bg.playing > 0.5 && !cover_art_anim_paused();
            self.missed_draws = self.missed_draws.saturating_add(1);
            if self.missed_draws > 2 {
                // Parent View is hidden (visible: false); stop spinning NextFrame until draw_walk runs again.
                self.frame_scheduled = false;
                self.last_anim_t = 0.0;
                self.anim_frame = NextFrame::default();
                return;
            }
            let dt = if self.last_anim_t > 0.0 {
                (nf.time - self.last_anim_t).clamp(0.004, 0.05)
            } else {
                0.016
            };
            self.last_anim_t = nf.time;
            let k = (1.0 - (-12.5 * dt).exp()) as f32;
            self.draw_bg.hover += (self.hover_target - self.draw_bg.hover) * k;
            self.draw_bg.hover_x += (self.hover_tx - self.draw_bg.hover_x) * k;
            self.draw_bg.hover_y += (self.hover_ty - self.draw_bg.hover_y) * k;
            let hover_done = (self.hover_target - self.draw_bg.hover).abs() < 0.006
                && (self.hover_tx - self.draw_bg.hover_x).abs() < 0.006
                && (self.hover_ty - self.draw_bg.hover_y).abs() < 0.006;
            if hover_done {
                self.draw_bg.hover = self.hover_target;
                self.draw_bg.hover_x = self.hover_tx;
                self.draw_bg.hover_y = self.hover_ty;
            }
            if want_eq {
                self.draw_bg.eq_time = (self.draw_bg.eq_time + dt as f32) % 628.3185;
            }
            if !hover_done || want_eq {
                self.frame_scheduled = true;
                self.anim_frame = cx.new_next_frame();
            } else {
                self.frame_scheduled = false;
                self.last_anim_t = 0.0;
                self.anim_frame = NextFrame::default();
            }
            self.draw_bg.redraw(cx);
        }
        let uid = self.widget_uid();
        match event.hits(cx, self.draw_bg.area()) {
            Hit::FingerHoverIn(fh) | Hit::FingerHoverOver(fh) => {
                cx.set_cursor(MouseCursor::Hand);
                let rect = self.draw_bg.area().rect(cx);
                if rect.size.x > 1.0 && rect.size.y > 1.0 {
                    self.hover_tx = ((fh.abs.x - rect.pos.x) / rect.size.x).clamp(0.0, 1.0) as f32;
                    self.hover_ty = ((fh.abs.y - rect.pos.y) / rect.size.y).clamp(0.0, 1.0) as f32;
                }
                self.hover_target = 1.0;
                self.missed_draws = 0;
                self.sync_anim_frame(cx);
            }
            Hit::FingerHoverOut(_) => {
                self.hover_target = 0.0;
                self.hover_tx = 0.5;
                self.hover_ty = 0.5;
                self.missed_draws = 0;
                self.sync_anim_frame(cx);
            }
            Hit::FingerUp(fe) if fe.is_over && (fe.abs - fe.abs_start).length() < 16.0 => {
                cx.widget_action(uid, &scope.path, FerricCoverArtAction::Clicked);
            }
            _ => {}
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        if !self.visible {
            return DrawStep::done();
        }
        self.missed_draws = 0;
        if self.draw_bg.playing > 0.5 && !cover_art_anim_paused() {
            if !self.frame_scheduled {
                self.last_anim_t = 0.0;
                self.frame_scheduled = true;
            }
            // Re-arm NextFrame on draw so switching pages or un-hiding a parent View
            // always resumes the animated 3-bar equalizer cleanly.
            self.anim_frame = cx.new_next_frame();
        } else {
            self.sync_anim_frame(cx);
        }
        if let Some(tex) = &self.texture {
            self.draw_bg.draw_vars.set_texture(0, tex);
            self.draw_bg.has_image = 1.0;
        } else {
            self.draw_bg.draw_vars.empty_texture(0);
            self.draw_bg.has_image = 0.0;
        }
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

impl FerricCoverArtRef {
    pub fn set_visible(&self, cx: &mut Cx, visible: bool) {
        if let Some(mut inner) = self.borrow_mut()
            && inner.visible != visible
        {
            inner.visible = visible;
            inner.sync_anim_frame(cx);
            if inner.draw_bg.area().is_empty() {
                cx.redraw_all();
            } else {
                inner.draw_bg.redraw(cx);
            }
        }
    }

    pub fn clicked(&self, actions: &Actions) -> bool {
        matches!(
            actions.find_widget_action(self.widget_uid()).cast(),
            FerricCoverArtAction::Clicked
        )
    }

    pub fn set_texture(&self, cx: &mut Cx, texture: Option<Texture>, aspect: f32) {
        if let Some(mut inner) = self.borrow_mut() {
            let clamped = aspect.clamp(0.25, 4.0);
            let same_tex = inner.texture.as_ref().map(|t| t.texture_id())
                == texture.as_ref().map(|t| t.texture_id());
            if same_tex && (inner.draw_bg.img_aspect - clamped).abs() < 0.001 {
                return;
            }
            inner.texture = texture;
            inner.draw_bg.img_aspect = clamped;
            if inner.draw_bg.area().is_empty() {
                cx.redraw_all();
            } else {
                inner.draw_bg.redraw(cx);
            }
        }
    }

    pub fn set_opacity(&self, cx: &mut Cx, opacity: f32) {
        if let Some(mut inner) = self.borrow_mut() {
            let clamped = opacity.clamp(0.0, 1.0);
            if (inner.draw_bg.opacity - clamped).abs() < 0.004 {
                return;
            }
            inner.draw_bg.opacity = clamped;
            inner.draw_bg.redraw(cx);
        }
    }

    pub fn set_state(&self, cx: &mut Cx, playing: bool, level: f32, accent: Vec4, circle: bool) {
        if let Some(mut inner) = self.borrow_mut() {
            let next_play = if playing { 1.0 } else { 0.0 };
            let next_circ = if circle { 1.0 } else { 0.0 };
            if (inner.draw_bg.playing - next_play).abs() < 0.001
                && (inner.draw_bg.level - level).abs() < 0.015
                && (inner.draw_bg.circle - next_circ).abs() < 0.001
                && (inner.draw_bg.accent.x - accent.x).abs() < 0.004
                && (inner.draw_bg.accent.y - accent.y).abs() < 0.004
                && (inner.draw_bg.accent.z - accent.z).abs() < 0.004
            {
                return;
            }
            inner.draw_bg.playing = next_play;
            inner.draw_bg.level = level;
            inner.draw_bg.accent = accent;
            inner.draw_bg.circle = next_circ;
            inner.missed_draws = 0;
            inner.sync_anim_frame(cx);
            inner.draw_bg.redraw(cx);
        }
    }

    pub fn set_morph_visual(&self, cx: &mut Cx, opacity: f32, radius: f32) {
        if let Some(mut inner) = self.borrow_mut() {
            let next_op = opacity.clamp(0.0, 1.0);
            let next_rad = radius.clamp(4.0, 40.0);
            if (inner.draw_bg.opacity - next_op).abs() < 0.004
                && (inner.draw_bg.radius - next_rad).abs() < 0.05
            {
                return;
            }
            inner.draw_bg.opacity = next_op;
            inner.draw_bg.radius = next_rad;
            inner.draw_bg.redraw(cx);
        }
    }
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawAmbientStage {
    #[deref]
    draw_super: DrawQuad,
    #[live]
    accent: Vec4,
    #[live]
    zone0: Vec4,
    #[live]
    zone1: Vec4,
    #[live]
    zone2: Vec4,
    #[live]
    zone3: Vec4,
    #[live(0.0_f32)]
    has_zones: f32,
    #[live(0.0_f32)]
    phase: f32,
    #[live(0.5_f32)]
    mouse_x: f32,
    #[live(0.5_f32)]
    mouse_y: f32,
    #[live(0.0_f32)]
    hover_amt: f32,
    #[live(0.0_f32)]
    acrylic_on: f32,
    #[live(1.0_f32)]
    opacity: f32,
}

/// Full-bleed liquid-aurora ambient stage driven by 4 CPU-extracted cover pigments
/// (0 GPU texture fetches per pixel) with smooth slow drift and cursor spotlight.
#[derive(Live, LiveHook, Widget)]
pub struct FerricAmbientStage {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawAmbientStage,
    #[rust]
    glass_pass: Option<Pass>,
    #[rust]
    glass_draw_list: Option<DrawList2d>,
    #[rust]
    glass_texture: Option<Texture>,
    #[rust]
    glass_dirty_frames: u8,
    #[rust]
    last_glass_size: DVec2,
    #[rust]
    target_mx: f32,
    #[rust]
    target_my: f32,
    #[rust]
    target_hover: f32,
    #[rust]
    playing: bool,
    #[rust]
    active: bool,
    #[rust]
    last_time: f64,
    #[rust]
    anim_frame: NextFrame,
    #[rust]
    drift_timer: Timer,
}

impl FerricAmbientStage {
    fn sync_drift_timer(&mut self, cx: &mut Cx) {
        let want = self.active && self.playing;
        if want && self.drift_timer.is_empty() {
            self.drift_timer = cx.start_interval(0.055);
        } else if !want && !self.drift_timer.is_empty() {
            cx.stop_timer(self.drift_timer);
            self.drift_timer = Timer::empty();
        }
    }
}

impl Widget for FerricAmbientStage {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, _scope: &mut Scope) {
        if let Event::MouseMove(mm) = event
            && self.active
            && self.playing
        {
            let rect = self.draw_bg.area().rect(cx);
            if rect.size.x > 10.0 && rect.size.y > 10.0 && rect.contains(mm.abs) {
                self.target_mx = ((mm.abs.x - rect.pos.x) / rect.size.x).clamp(0.0, 1.0) as f32;
                self.target_my = ((mm.abs.y - rect.pos.y) / rect.size.y).clamp(0.0, 1.0) as f32;
                self.target_hover = 1.0;
                self.anim_frame = cx.new_next_frame();
            } else if self.target_hover > 0.01 {
                self.target_hover = 0.0;
                self.anim_frame = cx.new_next_frame();
            }
        }
        if self.drift_timer.is_event(event).is_some() {
            if !self.active || !self.playing {
                self.sync_drift_timer(cx);
                return;
            }
            self.draw_bg.phase = (self.draw_bg.phase + 0.055 * 0.65) % 628.3;
            self.glass_dirty_frames = self.glass_dirty_frames.max(1);
            self.draw_bg.redraw(cx);
            return;
        }
        if let Some(nf) = self.anim_frame.is_event(event) {
            if !self.active {
                return;
            }
            let dt = if self.last_time > 0.0 {
                (nf.time - self.last_time).clamp(0.004, 0.05) as f32
            } else {
                0.016
            };
            self.last_time = nf.time;
            let k = 1.0 - (-8.0 * dt).exp();
            self.draw_bg.mouse_x += (self.target_mx - self.draw_bg.mouse_x) * k;
            self.draw_bg.mouse_y += (self.target_my - self.draw_bg.mouse_y) * k;
            self.draw_bg.hover_amt += (self.target_hover - self.draw_bg.hover_amt) * k;
            let still_moving = (self.target_mx - self.draw_bg.mouse_x).abs() > 0.003
                || (self.target_my - self.draw_bg.mouse_y).abs() > 0.003
                || (self.target_hover - self.draw_bg.hover_amt).abs() > 0.005;
            if still_moving {
                self.anim_frame = cx.new_next_frame();
            } else {
                self.draw_bg.mouse_x = self.target_mx;
                self.draw_bg.mouse_y = self.target_my;
                self.draw_bg.hover_amt = self.target_hover;
            }
            self.glass_dirty_frames = self.glass_dirty_frames.max(1);
            self.draw_bg.redraw(cx);
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        let rect = cx.walk_turtle(walk);
        // In Liquid Glass mode, capture Full Player's own cover-matched aurora into a lightweight
        // quarter-res backdrop texture and publish it to GLOBAL_GLASS_BACKDROP so Full Player
        // pills, transport controls, and toasts refract the Full Player aurora — never Home behind it.
        if self.draw_bg.acrylic_on > 1.4
            && self.draw_bg.opacity > 0.35
            && rect.size.x >= 2.0
            && rect.size.y >= 2.0
        {
            let had_tex = self.glass_texture.is_some();
            let glass_pass = self.glass_pass.get_or_insert_with(|| Pass::new(cx));
            let glass_dl = self
                .glass_draw_list
                .get_or_insert_with(|| DrawList2d::new(cx));
            let glass_tex = self.glass_texture.get_or_insert_with(|| {
                let tex = Texture::new_with_format(
                    cx,
                    TextureFormat::RenderBGRAu8 {
                        size: TextureSize::Auto,
                        initial: true,
                    },
                );
                glass_pass.set_color_texture(
                    cx,
                    &tex,
                    PassClearColor::ClearWith(vec4(0.0, 0.0, 0.0, 1.0)),
                );
                tex
            });
            let size_changed = (rect.size.x - self.last_glass_size.x).abs() > 0.5
                || (rect.size.y - self.last_glass_size.y).abs() > 0.5;
            if !had_tex || size_changed || self.glass_dirty_frames > 0 {
                self.last_glass_size = rect.size;
                if self.glass_dirty_frames > 0 {
                    self.glass_dirty_frames -= 1;
                }
                let glass_dpi = (cx.current_dpi_factor().max(1.0) * 0.25).clamp(0.25, 0.45);
                let saved_opacity = self.draw_bg.opacity;
                self.draw_bg.opacity = 1.0;
                cx.make_child_pass(glass_pass);
                cx.begin_pass(glass_pass, Some(glass_dpi));
                glass_dl.begin_always(cx);
                self.draw_bg.draw_abs(
                    cx,
                    Rect {
                        pos: dvec2(0.0, 0.0),
                        size: rect.size,
                    },
                );
                glass_dl.end(cx);
                cx.end_pass(glass_pass);
                self.draw_bg.opacity = saved_opacity;
            }
            self.draw_bg.draw_abs(cx, rect);
            cx.set_pass_area(glass_pass, self.draw_bg.area());
            let glass_clone = glass_tex.clone();
            let rect_sz = vec2(rect.size.x as f32, rect.size.y as f32);
            LIQUID_GLASS_BACKDROP.with(|cell| {
                *cell.borrow_mut() = Some((glass_clone.clone(), rect));
            });
            LIQUID_GLASS_BG_BLUR.with(|cell| {
                *cell.borrow_mut() = Some((glass_clone.clone(), rect_sz));
            });
            makepad_draw::shader::draw_color::set_global_glass_backdrop(Some((
                glass_clone,
                vec2(rect.pos.x as f32, rect.pos.y as f32),
                rect_sz,
            )));
        } else if rect.size.x >= 2.0 && rect.size.y >= 2.0 {
            self.draw_bg.draw_abs(cx, rect);
        }
        DrawStep::done()
    }
}

impl FerricAmbientStageRef {
    pub fn set_aurora_zones(&self, cx: &mut Cx, zones: Option<[[f32; 3]; 4]>) {
        if let Some(mut inner) = self.borrow_mut() {
            if let Some(z) = zones {
                let z0 = vec4(z[0][0], z[0][1], z[0][2], 1.0);
                let z1 = vec4(z[1][0], z[1][1], z[1][2], 1.0);
                let z2 = vec4(z[2][0], z[2][1], z[2][2], 1.0);
                let z3 = vec4(z[3][0], z[3][1], z[3][2], 1.0);
                let same_rgb = |a: Vec4, b: Vec4| {
                    (a.x - b.x).abs() + (a.y - b.y).abs() + (a.z - b.z).abs() < 0.008
                };
                let same = inner.draw_bg.has_zones > 0.5
                    && same_rgb(inner.draw_bg.zone0, z0)
                    && same_rgb(inner.draw_bg.zone1, z1)
                    && same_rgb(inner.draw_bg.zone2, z2)
                    && same_rgb(inner.draw_bg.zone3, z3);
                if !same {
                    inner.draw_bg.zone0 = z0;
                    inner.draw_bg.zone1 = z1;
                    inner.draw_bg.zone2 = z2;
                    inner.draw_bg.zone3 = z3;
                    inner.draw_bg.has_zones = 1.0;
                    inner.glass_dirty_frames = inner.glass_dirty_frames.max(2);
                    if inner.active {
                        inner.draw_bg.redraw(cx);
                    }
                }
            } else if inner.draw_bg.has_zones > 0.5 {
                inner.draw_bg.has_zones = 0.0;
                inner.glass_dirty_frames = inner.glass_dirty_frames.max(2);
                if inner.active {
                    inner.draw_bg.redraw(cx);
                }
            }
        }
    }

    pub fn set_state(&self, cx: &mut Cx, active: bool, playing: bool, accent: Vec4, acrylic: f32) {
        if let Some(mut inner) = self.borrow_mut() {
            let changed = inner.active != active
                || inner.playing != playing
                || (inner.draw_bg.accent.x - accent.x).abs() > 0.004
                || (inner.draw_bg.accent.y - accent.y).abs() > 0.004
                || (inner.draw_bg.accent.z - accent.z).abs() > 0.004
                || (inner.draw_bg.acrylic_on - acrylic).abs() > 0.01;
            inner.active = active;
            inner.playing = playing;
            inner.draw_bg.accent = accent;
            inner.draw_bg.acrylic_on = acrylic;
            inner.sync_drift_timer(cx);
            if !active {
                inner.anim_frame = NextFrame::default();
            }
            if changed {
                inner.glass_dirty_frames = inner.glass_dirty_frames.max(2);
                inner.draw_bg.redraw(cx);
            }
        }
    }

    pub fn set_opacity(&self, cx: &mut Cx, opacity: f32) {
        if let Some(mut inner) = self.borrow_mut() {
            let next = opacity.clamp(0.0, 1.0);
            if (inner.draw_bg.opacity - next).abs() < 0.004 {
                return;
            }
            inner.draw_bg.opacity = next;
            if next > 0.35 {
                inner.glass_dirty_frames = inner.glass_dirty_frames.max(1);
            }
            inner.draw_bg.redraw(cx);
        }
    }
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawSeasonalOverlay {
    #[deref]
    draw_super: DrawQuad,
    #[live]
    accent: Vec4,
    #[live(0.0_f32)]
    effect_id: f32,
    #[live(0.65_f32)]
    intensity: f32,
    #[live(0.0_f32)]
    phase: f32,
    #[live(0.0_f32)]
    light_mode: f32,
    #[live]
    ledge0: Vec4,
    #[live]
    ledge1: Vec4,
    #[live]
    ledge2: Vec4,
    #[live]
    ledge3: Vec4,
    #[live(0.35_f32)]
    accum: f32,
    #[live(-1000.0_f32)]
    brush_x: f32,
    #[live(-1000.0_f32)]
    brush_y: f32,
    #[live(0.0_f32)]
    brush_amt: f32,
}

/// Non-interactive, zero-texture GPU seasonal ambient particle overlay driven by a paced 30 Hz
/// timer so Windows sleeps in EventFlow::Wait between frames (0% idle CPU spin) and stops
/// completely when `effect_id == 0` or hidden/minimized.
#[derive(Live, LiveHook, Widget)]
pub struct FerricSeasonalOverlay {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawSeasonalOverlay,
    #[rust]
    active: bool,
    #[rust]
    paused: bool,
    #[rust(1.0_f32)]
    speed: f32,
    #[rust]
    anim_timer: Timer,
    #[rust]
    last_anim_t: f64,
}

impl FerricSeasonalOverlay {
    fn sync_frame(&mut self, cx: &mut Cx) {
        let want = self.active
            && !self.paused
            && self.draw_bg.effect_id >= 0.5
            && self.draw_bg.intensity > 0.01;
        if want && self.anim_timer.is_empty() {
            self.last_anim_t = 0.0;
            self.anim_timer = cx.start_interval(0.016);
        } else if !want && !self.anim_timer.is_empty() {
            cx.stop_timer(self.anim_timer);
            self.anim_timer = Timer::empty();
            self.last_anim_t = 0.0;
        }
    }
}

impl Widget for FerricSeasonalOverlay {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, _scope: &mut Scope) {
        // Passive mouse-move observer: brushes snow/petals/leaves apart along UI ledges without
        // stealing or intercepting any clicks from underlying controls.
        if self.active
            && !self.paused
            && self.draw_bg.effect_id >= 0.5
            && let Event::MouseMove(mm) = event
        {
            let ov = self.draw_bg.area().rect(cx);
            if ov.size.x > 10.0 && ov.size.y > 10.0 {
                let lx = (mm.abs.x - ov.pos.x) as f32;
                let ly = (mm.abs.y - ov.pos.y) as f32;
                let near_ledge = |l: Vec4| -> bool {
                    l.y > l.x + 24.0
                        && lx >= l.x - 18.0
                        && lx <= l.y + 18.0
                        && (ly - l.z).abs() <= 26.0
                };
                if near_ledge(self.draw_bg.ledge0)
                    || near_ledge(self.draw_bg.ledge1)
                    || near_ledge(self.draw_bg.ledge2)
                    || near_ledge(self.draw_bg.ledge3)
                {
                    self.draw_bg.brush_x = lx;
                    self.draw_bg.brush_y = ly;
                    self.draw_bg.brush_amt = 1.0;
                }
            }
        }
        if let Some(te) = self.anim_timer.is_event(event) {
            let want = self.active
                && !self.paused
                && self.draw_bg.effect_id >= 0.5
                && self.draw_bg.intensity > 0.01;
            if !want {
                self.sync_frame(cx);
                return;
            }
            let dt = match te.time {
                Some(t) if self.last_anim_t > 0.0 => {
                    let d = t - self.last_anim_t;
                    self.last_anim_t = t;
                    d.clamp(0.004, 0.06)
                }
                Some(t) => {
                    self.last_anim_t = t;
                    0.033
                }
                None => 0.033,
            };
            let dt_f = dt as f32;
            self.draw_bg.phase = (self.draw_bg.phase + dt_f * self.speed) % 6283.18;
            if self.draw_bg.accum < 1.85 {
                self.draw_bg.accum = (self.draw_bg.accum + dt_f * 0.025 * self.speed).min(1.85);
            }
            if self.draw_bg.brush_amt > 0.0 {
                self.draw_bg.brush_amt = (self.draw_bg.brush_amt - dt_f * 0.14).max(0.0);
            }
            self.draw_bg.redraw(cx);
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        if !self.active || self.draw_bg.effect_id < 0.5 || self.draw_bg.intensity <= 0.01 {
            return DrawStep::done();
        }
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

pub struct SeasonalOverlayParams<'a> {
    pub active: bool,
    pub paused: bool,
    pub effect_key: &'a str,
    pub intensity: f32,
    pub speed: f32,
    pub light_mode: bool,
    pub accent: Vec4,
}

impl FerricSeasonalOverlayRef {
    pub fn set_config(&self, cx: &mut Cx, params: SeasonalOverlayParams<'_>) {
        let next_id = match params.effect_key {
            "snow" => 1.0_f32,
            "sakura" => 2.0_f32,
            "autumn_maple" => 3.0_f32,
            "shooting_stars" => 4.0_f32,
            "fireflies" => 5.0_f32,
            "rain" => 6.0_f32,
            "bokeh" => 7.0_f32,
            _ => 0.0_f32,
        };
        if let Some(mut inner) = self.borrow_mut() {
            let next_int = params.intensity.clamp(0.0, 1.0);
            let next_spd = params.speed.clamp(0.4, 1.8);
            let next_lm = if params.light_mode { 1.0_f32 } else { 0.0_f32 };
            let accent = params.accent;
            let changed = inner.active != params.active
                || inner.paused != params.paused
                || (inner.draw_bg.effect_id - next_id).abs() > 0.1
                || (inner.draw_bg.intensity - next_int).abs() > 0.005
                || (inner.speed - next_spd).abs() > 0.005
                || (inner.draw_bg.light_mode - next_lm).abs() > 0.01
                || (inner.draw_bg.accent.x - accent.x).abs() > 0.01
                || (inner.draw_bg.accent.y - accent.y).abs() > 0.01
                || (inner.draw_bg.accent.z - accent.z).abs() > 0.01;
            let effect_switched = (inner.draw_bg.effect_id - next_id).abs() > 0.1;
            inner.active = params.active;
            inner.paused = params.paused;
            inner.speed = next_spd;
            inner.draw_bg.effect_id = next_id;
            inner.draw_bg.intensity = next_int;
            inner.draw_bg.light_mode = next_lm;
            inner.draw_bg.accent = accent;
            if effect_switched {
                inner.draw_bg.accum = 0.35;
                inner.draw_bg.brush_amt = 0.0;
            }
            inner.sync_frame(cx);
            if changed {
                inner.draw_bg.redraw(cx);
            }
        }
    }

    pub fn set_ledges(&self, cx: &mut Cx, ledges: [Vec4; 4]) {
        if let Some(mut inner) = self.borrow_mut() {
            let diff_one = |a: Vec4, b: Vec4| -> f32 {
                (a.x - b.x).abs() + (a.y - b.y).abs() + (a.z - b.z).abs() + (a.w - b.w).abs()
            };
            let diff = diff_one(inner.draw_bg.ledge0, ledges[0])
                + diff_one(inner.draw_bg.ledge1, ledges[1])
                + diff_one(inner.draw_bg.ledge2, ledges[2])
                + diff_one(inner.draw_bg.ledge3, ledges[3]);
            if diff > 0.5 {
                inner.draw_bg.ledge0 = ledges[0];
                inner.draw_bg.ledge1 = ledges[1];
                inner.draw_bg.ledge2 = ledges[2];
                inner.draw_bg.ledge3 = ledges[3];
                if inner.active && inner.draw_bg.effect_id >= 0.5 {
                    inner.draw_bg.redraw(cx);
                }
            }
        }
    }

    pub fn overlay_rect(&self, cx: &Cx) -> Rect {
        if let Some(inner) = self.borrow() {
            return inner.draw_bg.area().rect(cx);
        }
        Rect::default()
    }
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawStreakFlame {
    #[deref]
    draw_super: DrawQuad,
    #[live]
    anim_t: f32,
    #[live]
    tier: f32,
    #[live]
    burst: f32,
    #[live]
    shockwave: f32,
    #[live]
    intro: f32,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricStreakFlame {
    #[redraw]
    #[live]
    draw_bg: DrawStreakFlame,
    #[walk]
    walk: Walk,
    #[rust]
    anim_frame: NextFrame,
    #[rust]
    drift_timer: Timer,
    #[rust]
    frame_scheduled: bool,
    #[rust]
    timer_running: bool,
    #[rust]
    last_width: f64,
    #[rust]
    missed_draws: u8,
    #[rust]
    last_t: f64,
    #[rust]
    paused: bool,
    #[rust]
    celebrating: bool,
}

impl FerricStreakFlame {
    fn is_high_motion(&self) -> bool {
        self.last_width > 48.0
            || self.draw_bg.burst > 0.01
            || self.draw_bg.intro < 0.999
            || self.celebrating
    }

    fn stop_all_clocks(&mut self, cx: &mut Cx) {
        self.frame_scheduled = false;
        self.last_t = 0.0;
        self.anim_frame = NextFrame::default();
        if self.timer_running {
            cx.stop_timer(self.drift_timer);
            self.drift_timer = Timer::default();
            self.timer_running = false;
        }
    }

    fn sync_frame(&mut self, cx: &mut Cx) {
        let want = !self.paused
            && (self.draw_bg.tier >= 0.5
                || self.draw_bg.burst > 0.01
                || self.draw_bg.intro < 0.999
                || self.celebrating);
        if !want {
            self.stop_all_clocks(cx);
            return;
        }
        if self.is_high_motion() {
            if self.timer_running {
                cx.stop_timer(self.drift_timer);
                self.drift_timer = Timer::default();
                self.timer_running = false;
            }
            if !self.frame_scheduled {
                self.frame_scheduled = true;
                self.last_t = 0.0;
                self.anim_frame = cx.new_next_frame();
            }
        } else {
            // Steady-state compact top-bar icon: 60 FPS Timer (FerricGlassStage dirty gate skips
            // full-window Liquid Glass 3-pass blur repaints so living flame motion stays silky).
            self.frame_scheduled = false;
            self.anim_frame = NextFrame::default();
            if !self.timer_running {
                self.last_t = 0.0;
                self.drift_timer = cx.start_interval(0.016);
                self.timer_running = true;
            }
        }
    }

    fn step_flame(&mut self, cx: &mut Cx, dt: f32) {
        self.draw_bg.anim_t = (self.draw_bg.anim_t + dt) % 628.3185;
        if self.draw_bg.intro < 0.999 {
            self.draw_bg.intro = (self.draw_bg.intro + dt * 2.15).min(1.0);
        }
        if self.draw_bg.burst > 0.0 {
            self.draw_bg.burst = (self.draw_bg.burst - dt * 1.65).max(0.0);
        }
        if self.celebrating {
            self.draw_bg.shockwave = (self.draw_bg.shockwave + dt * 1.08).min(1.0);
            if self.draw_bg.shockwave >= 0.999 {
                self.celebrating = false;
                self.draw_bg.shockwave = 0.0;
            }
        }
        self.draw_bg.redraw(cx);
    }
}

impl Widget for FerricStreakFlame {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, _scope: &mut Scope) {
        if let Some(nf) = self.anim_frame.is_event(event) {
            let want = !self.paused
                && (self.draw_bg.tier >= 0.5
                    || self.draw_bg.burst > 0.01
                    || self.draw_bg.intro < 0.999
                    || self.celebrating);
            self.missed_draws = self.missed_draws.saturating_add(1);
            if !want || self.missed_draws > 2 {
                self.stop_all_clocks(cx);
                return;
            }
            let dt = if self.last_t > 0.0 {
                (nf.time - self.last_t).clamp(0.008, 0.05) as f32
            } else {
                0.016
            };
            self.last_t = nf.time;
            self.step_flame(cx, dt);
            if self.is_high_motion() {
                self.anim_frame = cx.new_next_frame();
            } else {
                self.sync_frame(cx);
            }
        } else if self.timer_running && self.drift_timer.is_event(event).is_some() {
            let want = !self.paused && self.draw_bg.tier >= 0.5;
            self.missed_draws = self.missed_draws.saturating_add(1);
            if !want || self.missed_draws > 2 {
                self.stop_all_clocks(cx);
                return;
            }
            self.step_flame(cx, 0.016);
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        self.missed_draws = 0;
        self.draw_bg.draw_walk(cx, walk);
        let w = self.draw_bg.area().rect(cx).size.x;
        if w > 1.0 {
            self.last_width = w;
        }
        self.sync_frame(cx);
        DrawStep::done()
    }
}

impl FerricStreakFlameRef {
    pub fn set_state(&self, cx: &mut Cx, tier: f32, paused: bool) {
        if let Some(mut inner) = self.borrow_mut() {
            let changed = (inner.draw_bg.tier - tier).abs() > 0.05 || inner.paused != paused;
            inner.draw_bg.tier = tier;
            inner.paused = paused;
            inner.missed_draws = 0;
            inner.sync_frame(cx);
            if changed {
                inner.draw_bg.redraw(cx);
            }
        }
    }

    pub fn trigger_burst(&self, cx: &mut Cx) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.draw_bg.burst = 1.0;
            inner.missed_draws = 0;
            inner.sync_frame(cx);
            inner.draw_bg.redraw(cx);
        }
    }

    pub fn trigger_celebration(&self, cx: &mut Cx, tier: f32) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.draw_bg.tier = tier;
            inner.draw_bg.burst = 1.0;
            inner.draw_bg.shockwave = 0.01;
            inner.draw_bg.intro = 0.02;
            inner.celebrating = true;
            inner.paused = false;
            inner.missed_draws = 0;
            inner.sync_frame(cx);
            inner.draw_bg.redraw(cx);
        }
    }
}

#[derive(Clone, Debug, DefaultNone)]
pub enum FerricRecapStageAction {
    JumpSlide(usize),
    AutoAdvance,
    None,
}

#[derive(Clone, Debug, DefaultNone)]
pub enum FerricRecapChartAction {
    Hovered(i32),
    Clicked(i32),
    HoverCleared,
    None,
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawRecapStage {
    #[deref]
    draw_super: DrawQuad,
    #[live]
    bg_top: Vec4,
    #[live]
    bg_bot: Vec4,
    #[live]
    pop_col: Vec4,
    #[live]
    sec_col: Vec4,
    #[live]
    ink_col: Vec4,
    #[live(0.0_f32)]
    light_mode: f32,
    #[live(0.0_f32)]
    slide_id: f32,
    #[live(0.0_f32)]
    phase: f32,
    #[live(0.2_f32)]
    audio_level: f32,
    #[live(0.0_f32)]
    story_prog: f32,
    #[live(0.0_f32)]
    confetti_t: f32,
    #[live(0.0_f32)]
    wipe_t: f32,
    #[live(0.0_f32)]
    has_cover: f32,
    #[live(1.0_f32)]
    cover_aspect: f32,
    #[live(0.5_f32)]
    cursor_x: f32,
    #[live(0.5_f32)]
    cursor_y: f32,
    #[live(0.0_f32)]
    cursor_active: f32,
    #[live(-1.0_f32)]
    hover_seg: f32,
}

#[derive(Clone, Copy, Debug)]
pub struct RecapChapterPalette {
    pub bg_top: Vec4,
    pub bg_bot: Vec4,
    pub silk_a: Vec4,
    pub silk_c: Vec4,
    pub pop: Vec4,
    pub sec: Vec4,
    pub ink: Vec4,
    pub muted: Vec4,
    pub is_light: bool,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricRecapStage {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawRecapStage,
    #[rust]
    cover_texture: Option<Texture>,
    #[rust]
    active: bool,
    #[rust]
    auto_play: bool,
    #[rust]
    anim_frame: NextFrame,
    #[rust]
    drift_timer: Timer,
    #[rust]
    frame_scheduled: bool,
    #[rust]
    last_anim_t: f64,
    #[rust]
    target_bg_top: Vec4,
    #[rust]
    target_bg_bot: Vec4,
    #[rust]
    target_pop: Vec4,
    #[rust]
    target_sec: Vec4,
    #[rust]
    target_ink: Vec4,
    #[rust]
    target_light: f32,
    #[rust]
    target_audio: f32,
    #[rust]
    cursor_tx: f32,
    #[rust]
    cursor_ty: f32,
    #[rust]
    cursor_target_active: f32,
}

impl FerricRecapStage {
    pub fn palette_for_slide(slide: usize) -> RecapChapterPalette {
        let ink = vec4(0.973, 0.980, 0.988, 1.0);
        let muted = vec4(0.722, 0.753, 0.831, 1.0);
        match slide {
            0 => RecapChapterPalette {
                // Overture: Obsidian Indigo + Warm Amber
                bg_top: vec4(0.027, 0.031, 0.059, 1.0),
                bg_bot: vec4(0.118, 0.227, 0.541, 1.0),
                silk_a: vec4(0.310, 0.275, 0.898, 1.0),
                silk_c: vec4(0.851, 0.467, 0.024, 1.0),
                pop: vec4(0.984, 0.749, 0.141, 1.0),
                sec: vec4(0.506, 0.549, 0.973, 1.0),
                ink,
                muted,
                is_light: false,
            },
            1 => RecapChapterPalette {
                // #1 Track: Smoked Burgundy + High-Contrast Champagne Gold
                bg_top: vec4(0.063, 0.027, 0.043, 1.0),
                bg_bot: vec4(0.298, 0.020, 0.098, 1.0),
                silk_a: vec4(0.745, 0.071, 0.235, 1.0),
                silk_c: vec4(0.851, 0.467, 0.024, 1.0),
                pop: vec4(0.992, 0.902, 0.541, 1.0),
                sec: vec4(0.996, 0.804, 0.827, 1.0),
                ink,
                muted,
                is_light: false,
            },
            2 => RecapChapterPalette {
                // Top 5 Songs: Deep Sapphire + Ice Cyan
                bg_top: vec4(0.024, 0.047, 0.102, 1.0),
                bg_bot: vec4(0.118, 0.106, 0.294, 1.0),
                silk_a: vec4(0.008, 0.518, 0.780, 1.0),
                silk_c: vec4(0.388, 0.400, 0.945, 1.0),
                pop: vec4(0.220, 0.741, 0.973, 1.0),
                sec: vec4(0.647, 0.706, 0.988, 1.0),
                ink,
                muted,
                is_light: false,
            },
            3 => RecapChapterPalette {
                // Top Artists: Abyssal Emerald + Crisp Luminous Mint
                bg_top: vec4(0.020, 0.059, 0.051, 1.0),
                bg_bot: vec4(0.024, 0.306, 0.231, 1.0),
                silk_a: vec4(0.020, 0.588, 0.412, 1.0),
                silk_c: vec4(0.051, 0.580, 0.533, 1.0),
                pop: vec4(0.655, 0.953, 0.816, 1.0),
                sec: vec4(0.863, 0.988, 0.906, 1.0),
                ink,
                muted,
                is_light: false,
            },
            4 => RecapChapterPalette {
                // 12-Month Artist Evolution: Deep Slate Carbon + Sky Blue
                bg_top: vec4(0.031, 0.039, 0.067, 1.0),
                bg_bot: vec4(0.118, 0.161, 0.231, 1.0),
                silk_a: vec4(0.145, 0.388, 0.922, 1.0),
                silk_c: vec4(0.486, 0.227, 0.929, 1.0),
                pop: vec4(0.220, 0.741, 0.973, 1.0),
                sec: vec4(0.769, 0.710, 0.992, 1.0),
                ink,
                muted,
                is_light: false,
            },
            5 => RecapChapterPalette {
                // Top Albums: Velvet Espresso + Luminous Warm Gold
                bg_top: vec4(0.067, 0.039, 0.027, 1.0),
                bg_bot: vec4(0.271, 0.102, 0.012, 1.0),
                silk_a: vec4(0.761, 0.255, 0.047, 1.0),
                silk_c: vec4(0.851, 0.467, 0.024, 1.0),
                pop: vec4(0.992, 0.902, 0.541, 1.0),
                sec: vec4(0.996, 0.843, 0.667, 1.0),
                ink,
                muted,
                is_light: false,
            },
            6 => RecapChapterPalette {
                // 24-Hour Rhythm: Midnight Ultramarine + Dawn Gold
                bg_top: vec4(0.024, 0.035, 0.094, 1.0),
                bg_bot: vec4(0.059, 0.090, 0.165, 1.0),
                silk_a: vec4(0.114, 0.306, 0.847, 1.0),
                silk_c: vec4(0.051, 0.580, 0.533, 1.0),
                pop: vec4(0.984, 0.749, 0.141, 1.0),
                sec: vec4(0.176, 0.831, 0.749, 1.0),
                ink,
                muted,
                is_light: false,
            },
            7 => RecapChapterPalette {
                // Sound Chapters: Smoked Plum + Soft Coral
                bg_top: vec4(0.059, 0.027, 0.078, 1.0),
                bg_bot: vec4(0.231, 0.027, 0.392, 1.0),
                silk_a: vec4(0.576, 0.200, 0.918, 1.0),
                silk_c: vec4(0.882, 0.114, 0.282, 1.0),
                pop: vec4(0.984, 0.443, 0.522, 1.0),
                sec: vec4(0.847, 0.706, 0.996, 1.0),
                ink,
                muted,
                is_light: false,
            },
            8 => RecapChapterPalette {
                // Taste Profile: Deep Petrol + Aqua
                bg_top: vec4(0.020, 0.055, 0.078, 1.0),
                bg_bot: vec4(0.047, 0.290, 0.431, 1.0),
                silk_a: vec4(0.031, 0.569, 0.698, 1.0),
                silk_c: vec4(0.851, 0.467, 0.024, 1.0),
                pop: vec4(0.133, 0.827, 0.933, 1.0),
                sec: vec4(0.984, 0.749, 0.141, 1.0),
                ink,
                muted,
                is_light: false,
            },
            _ => RecapChapterPalette {
                // Finale: Obsidian Gold + Warm Ember
                bg_top: vec4(0.035, 0.031, 0.055, 1.0),
                bg_bot: vec4(0.118, 0.106, 0.294, 1.0),
                silk_a: vec4(0.706, 0.325, 0.035, 1.0),
                silk_c: vec4(0.918, 0.345, 0.047, 1.0),
                pop: vec4(0.984, 0.749, 0.141, 1.0),
                sec: vec4(0.984, 0.573, 0.235, 1.0),
                ink,
                muted,
                is_light: false,
            },
        }
    }

    fn lerp_v4(a: Vec4, b: Vec4, t: f32) -> Vec4 {
        vec4(
            a.x + (b.x - a.x) * t,
            a.y + (b.y - a.y) * t,
            a.z + (b.z - a.z) * t,
            a.w + (b.w - a.w) * t,
        )
    }

    fn is_high_motion(&self) -> bool {
        self.draw_bg.wipe_t > 0.005
            || self.auto_play
            || self.cursor_target_active > 0.5
            || (self.draw_bg.cursor_x - self.cursor_tx).abs() > 0.004
            || (self.draw_bg.cursor_y - self.cursor_ty).abs() > 0.004
    }

    fn sync_frame(&mut self, cx: &mut Cx) {
        if !self.active {
            if self.frame_scheduled {
                self.frame_scheduled = false;
                self.anim_frame = NextFrame::default();
            }
            if !self.drift_timer.is_empty() {
                cx.stop_timer(self.drift_timer);
                self.drift_timer = Timer::empty();
            }
            self.last_anim_t = 0.0;
            return;
        }
        if self.is_high_motion() {
            if !self.drift_timer.is_empty() {
                cx.stop_timer(self.drift_timer);
                self.drift_timer = Timer::empty();
            }
            if !self.frame_scheduled {
                self.frame_scheduled = true;
                self.last_anim_t = 0.0;
                self.anim_frame = cx.new_next_frame();
            }
        } else {
            if self.frame_scheduled {
                self.frame_scheduled = false;
                self.anim_frame = NextFrame::default();
            }
            if self.drift_timer.is_empty() {
                self.last_anim_t = 0.0;
                self.drift_timer = cx.start_interval(0.033);
            }
        }
    }
}

impl Widget for FerricRecapStage {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        let uid = self.widget_uid();
        let step_time = if let Some(nf) = self.anim_frame.is_event(event) {
            Some((nf.time, true))
        } else if let Some(te) = self.drift_timer.is_event(event) {
            Some((te.time.unwrap_or(self.last_anim_t + 0.033), false))
        } else {
            None
        };
        if let Some((now_t, from_vsync)) = step_time {
            if !self.active {
                self.sync_frame(cx);
                return;
            }
            let dt = if self.last_anim_t > 0.0 {
                (now_t - self.last_anim_t).clamp(0.004, 0.05) as f32
            } else if from_vsync {
                0.016
            } else {
                0.033
            };
            self.last_anim_t = now_t;
            self.draw_bg.phase = (self.draw_bg.phase + dt) % 6283.18;
            if self.auto_play {
                self.draw_bg.story_prog += dt * 0.105;
                if self.draw_bg.story_prog >= 1.0 {
                    self.draw_bg.story_prog = 0.06;
                    cx.widget_action(uid, &scope.path, FerricRecapStageAction::AutoAdvance);
                }
            } else {
                self.draw_bg.story_prog = (self.draw_bg.story_prog + dt * 1.35).min(1.0);
            }
            if self.draw_bg.wipe_t > 0.0 {
                self.draw_bg.wipe_t = (self.draw_bg.wipe_t - dt * 1.75).max(0.0);
            }
            let synth_beat = (0.5 + 0.5 * (self.draw_bg.phase * 3.4).sin()).powi(2) * 0.30;
            let eff_audio = if self.target_audio > 0.04 {
                self.target_audio
            } else {
                synth_beat
            };
            self.draw_bg.audio_level +=
                (eff_audio - self.draw_bg.audio_level) * (dt * 9.0).min(1.0);
            let k = (dt * 7.2).min(1.0);
            self.draw_bg.bg_top = Self::lerp_v4(self.draw_bg.bg_top, self.target_bg_top, k);
            self.draw_bg.bg_bot = Self::lerp_v4(self.draw_bg.bg_bot, self.target_bg_bot, k);
            self.draw_bg.pop_col = Self::lerp_v4(self.draw_bg.pop_col, self.target_pop, k);
            self.draw_bg.sec_col = Self::lerp_v4(self.draw_bg.sec_col, self.target_sec, k);
            self.draw_bg.ink_col = Self::lerp_v4(self.draw_bg.ink_col, self.target_ink, k);
            self.draw_bg.light_mode += (self.target_light - self.draw_bg.light_mode) * k;
            let ck = (dt * 9.5).min(1.0);
            self.draw_bg.cursor_x += (self.cursor_tx - self.draw_bg.cursor_x) * ck;
            self.draw_bg.cursor_y += (self.cursor_ty - self.draw_bg.cursor_y) * ck;
            self.draw_bg.cursor_active +=
                (self.cursor_target_active - self.draw_bg.cursor_active) * ck;
            if self.is_high_motion() {
                if !self.drift_timer.is_empty() {
                    cx.stop_timer(self.drift_timer);
                    self.drift_timer = Timer::empty();
                }
                self.frame_scheduled = true;
                self.anim_frame = cx.new_next_frame();
            } else {
                self.frame_scheduled = false;
                self.anim_frame = NextFrame::default();
                if self.drift_timer.is_empty() {
                    self.drift_timer = cx.start_interval(0.033);
                }
            }
            self.draw_bg.redraw(cx);
        }

        if self.active {
            let rect = self.draw_bg.area().rect(cx);
            if rect.size.x > 64.0 && rect.size.y > 40.0 {
                match event {
                    Event::MouseMove(mm) => {
                        if rect.contains(mm.abs) {
                            self.cursor_tx =
                                ((mm.abs.x - rect.pos.x) / rect.size.x).clamp(0.0, 1.0) as f32;
                            self.cursor_ty =
                                ((mm.abs.y - rect.pos.y) / rect.size.y).clamp(0.0, 1.0) as f32;
                            self.cursor_target_active = 1.0;
                            let ly = mm.abs.y - rect.pos.y;
                            let lx = mm.abs.x - rect.pos.x;
                            if (0.0..=26.0).contains(&ly) && lx >= 28.0 && lx <= rect.size.x - 28.0
                            {
                                let span = (rect.size.x - 56.0).max(1.0);
                                let seg = (((lx - 28.0) / span) * 10.0).floor().clamp(0.0, 9.0);
                                self.draw_bg.hover_seg = seg as f32;
                                cx.set_cursor(MouseCursor::Hand);
                            } else {
                                self.draw_bg.hover_seg = -1.0;
                            }
                        } else {
                            self.cursor_target_active = 0.0;
                            self.draw_bg.hover_seg = -1.0;
                        }
                        self.sync_frame(cx);
                    }
                    Event::MouseDown(md) => {
                        let ly = md.abs.y - rect.pos.y;
                        let lx = md.abs.x - rect.pos.x;
                        if rect.contains(md.abs)
                            && (0.0..=26.0).contains(&ly)
                            && lx >= 28.0
                            && lx <= rect.size.x - 28.0
                        {
                            let span = (rect.size.x - 56.0).max(1.0);
                            let seg =
                                (((lx - 28.0) / span) * 10.0).floor().clamp(0.0, 9.0) as usize;
                            cx.widget_action(
                                uid,
                                &scope.path,
                                FerricRecapStageAction::JumpSlide(seg),
                            );
                        }
                    }
                    _ => {}
                }
            }
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        // Prevent overlays above Recap (e.g. Toasts / FerricGlassPanel) from refracting hidden Home/Beranda behind it.
        LIQUID_GLASS_BACKDROP.with(|cell| *cell.borrow_mut() = None);
        LIQUID_GLASS_BG_BLUR.with(|cell| *cell.borrow_mut() = None);
        makepad_draw::shader::draw_color::set_global_glass_backdrop(None);
        if let Some(tex) = &self.cover_texture {
            self.draw_bg.draw_vars.set_texture(0, tex);
            self.draw_bg.has_cover = 1.0;
        } else {
            self.draw_bg.draw_vars.empty_texture(0);
            self.draw_bg.has_cover = 0.0;
        }
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

impl FerricRecapStageRef {
    pub fn set_state(&self, cx: &mut Cx, active: bool, slide: usize, trigger_sweep: bool) {
        if let Some(mut inner) = self.borrow_mut() {
            let pal = FerricRecapStage::palette_for_slide(slide);
            let was_active = inner.active;
            let slide_changed = (inner.draw_bg.slide_id - slide as f32).abs() > 0.1;
            inner.active = active;
            inner.target_bg_top = pal.bg_top;
            inner.target_bg_bot = pal.bg_bot;
            inner.target_pop = pal.silk_a;
            inner.target_sec = pal.silk_c;
            inner.target_ink = pal.pop;
            inner.target_light = if pal.is_light { 1.0 } else { 0.0 };
            if !was_active && active {
                inner.draw_bg.bg_top = pal.bg_top;
                inner.draw_bg.bg_bot = pal.bg_bot;
                inner.draw_bg.pop_col = pal.silk_a;
                inner.draw_bg.sec_col = pal.silk_c;
                inner.draw_bg.ink_col = pal.pop;
                inner.draw_bg.light_mode = inner.target_light;
                inner.cursor_tx = 0.5;
                inner.cursor_ty = 0.5;
                inner.cursor_target_active = 0.0;
            }
            if slide_changed || !was_active {
                inner.draw_bg.story_prog = 0.06;
                inner.draw_bg.wipe_t = 1.0;
            } else if trigger_sweep {
                inner.draw_bg.wipe_t = 0.85;
            }
            inner.draw_bg.slide_id = slide as f32;
            inner.draw_bg.confetti_t = 0.0;
            inner.sync_frame(cx);
            inner.draw_bg.redraw(cx);
        }
    }

    pub fn set_cover_texture(&self, cx: &mut Cx, texture: Option<Texture>, aspect: f32) {
        if let Some(mut inner) = self.borrow_mut() {
            let clamped = aspect.clamp(0.25, 4.0);
            let same_tex = inner.cover_texture.as_ref().map(|t| t.texture_id())
                == texture.as_ref().map(|t| t.texture_id());
            if same_tex && (inner.draw_bg.cover_aspect - clamped).abs() < 0.001 {
                return;
            }
            inner.cover_texture = texture;
            inner.draw_bg.cover_aspect = clamped;
            inner.draw_bg.has_cover = if inner.cover_texture.is_some() {
                1.0
            } else {
                0.0
            };
            inner.draw_bg.redraw(cx);
        }
    }

    pub fn set_auto_play(&self, auto_play: bool) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.auto_play = auto_play;
        }
    }

    pub fn jump_slide(&self, actions: &Actions) -> Option<usize> {
        match actions.find_widget_action(self.widget_uid()).cast() {
            FerricRecapStageAction::JumpSlide(idx) => Some(idx),
            _ => None,
        }
    }

    pub fn auto_advanced(&self, actions: &Actions) -> bool {
        matches!(
            actions.find_widget_action(self.widget_uid()).cast(),
            FerricRecapStageAction::AutoAdvance
        )
    }

    pub fn set_audio_level(&self, level: f32) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.target_audio = level.clamp(0.0, 1.0);
        }
    }

    pub fn chapter_palette(slide: usize) -> RecapChapterPalette {
        FerricRecapStage::palette_for_slide(slide)
    }
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawRecapChart {
    #[deref]
    draw_super: DrawQuad,
    #[live(0.0_f32)]
    mode: f32,
    #[live(1.0_f32)]
    reveal: f32,
    #[live(-1.0_f32)]
    peak_idx: f32,
    #[live(-1.0_f32)]
    hover_idx: f32,
    #[live(0.0_f32)]
    light_mode: f32,
    #[live(0.0_f32)]
    phase: f32,
    #[live]
    pop_col: Vec4,
    #[live]
    sec_col: Vec4,
    #[live]
    ink_col: Vec4,
    #[live]
    v0: Vec4,
    #[live]
    v1: Vec4,
    #[live]
    v2: Vec4,
    #[live]
    v3: Vec4,
    #[live]
    v4: Vec4,
    #[live]
    v5: Vec4,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricRecapChart {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawRecapChart,
    #[rust]
    anim_frame: NextFrame,
    #[rust]
    animating: bool,
    #[rust]
    last_t: f64,
    #[rust]
    last_hover_idx: i32,
}

impl FerricRecapChart {
    fn hit_index(&self, rect: Rect, abs: DVec2) -> i32 {
        if rect.size.x < 40.0 || rect.size.y < 40.0 || self.draw_bg.mode < 0.5 {
            return -1;
        }
        let pad_x = 18.0;
        let pad_y = 18.0;
        let iw = (rect.size.x - pad_x * 2.0).max(1.0);
        let ih = (rect.size.y - pad_y * 2.0).max(1.0);
        let lx = (abs.x - rect.pos.x - pad_x) / iw;
        let ly = (abs.y - rect.pos.y - pad_y) / ih;
        if !(0.0..=1.0).contains(&lx) || !(0.0..=1.0).contains(&ly) {
            return -1;
        }
        if self.draw_bg.mode < 1.5 {
            (lx * 12.0).floor().clamp(0.0, 11.0) as i32
        } else if self.draw_bg.mode < 2.5 {
            (ly * 5.0).floor().clamp(0.0, 4.0) as i32
        } else if self.draw_bg.mode < 3.5 {
            let cx = rect.pos.x + rect.size.x * 0.5;
            let cy = rect.pos.y + rect.size.y * 0.5;
            let dx = abs.x - cx;
            let dy = abs.y - cy;
            let mut deg = dy.atan2(dx).to_degrees() + 90.0;
            if deg < 0.0 {
                deg += 360.0;
            }
            ((deg / 15.0).round() as i32).rem_euclid(24)
        } else {
            -1
        }
    }
}

impl Widget for FerricRecapChart {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        let uid = self.widget_uid();
        if let Some(nf) = self.anim_frame.is_event(event) {
            let dt = if self.last_t > 0.0 {
                (nf.time - self.last_t).clamp(0.001, 0.05) as f32
            } else {
                0.016
            };
            self.last_t = nf.time;
            self.draw_bg.phase = (self.draw_bg.phase + dt) % 6283.18;
            if self.animating {
                self.draw_bg.reveal = (self.draw_bg.reveal + dt * 1.65).min(1.0);
                if self.draw_bg.reveal >= 0.999 {
                    self.draw_bg.reveal = 1.0;
                    self.animating = false;
                }
            }
            let keep_breathing = self.draw_bg.mode > 2.5 && self.draw_bg.mode < 3.5;
            if self.animating || keep_breathing {
                self.anim_frame = cx.new_next_frame();
            } else {
                self.anim_frame = NextFrame::default();
            }
            self.draw_bg.redraw(cx);
        }

        if self.draw_bg.mode < 0.5 {
            return;
        }
        let rect = self.draw_bg.area().rect(cx);
        match event.hits(cx, self.draw_bg.area()) {
            Hit::FingerHoverIn(fh) | Hit::FingerHoverOver(fh) => {
                let idx = self.hit_index(rect, fh.abs);
                if idx >= 0 {
                    cx.set_cursor(MouseCursor::Hand);
                }
                if idx != self.last_hover_idx {
                    self.last_hover_idx = idx;
                    self.draw_bg.hover_idx = idx as f32;
                    self.draw_bg.redraw(cx);
                    if idx >= 0 {
                        cx.widget_action(uid, &scope.path, FerricRecapChartAction::Hovered(idx));
                    } else {
                        cx.widget_action(uid, &scope.path, FerricRecapChartAction::HoverCleared);
                    }
                }
            }
            Hit::FingerHoverOut(_) => {
                if self.last_hover_idx >= 0 {
                    self.last_hover_idx = -1;
                    self.draw_bg.hover_idx = -1.0;
                    self.draw_bg.redraw(cx);
                    cx.widget_action(uid, &scope.path, FerricRecapChartAction::HoverCleared);
                }
            }
            Hit::FingerUp(fe) if fe.is_over => {
                let idx = self.hit_index(rect, fe.abs);
                if idx >= 0 {
                    self.last_hover_idx = idx;
                    self.draw_bg.hover_idx = idx as f32;
                    self.draw_bg.redraw(cx);
                    cx.widget_action(uid, &scope.path, FerricRecapChartAction::Clicked(idx));
                }
            }
            _ => {}
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        if self.draw_bg.mode < 0.5 {
            return DrawStep::done();
        }
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

impl FerricRecapChartRef {
    pub fn set_chart_24(
        &self,
        cx: &mut Cx,
        mode: u8,
        values: &[f32; 24],
        peak_idx: i32,
        pal: RecapChapterPalette,
        animate: bool,
    ) {
        if let Some(mut inner) = self.borrow_mut() {
            let mode_changed = (inner.draw_bg.mode - f32::from(mode)).abs() > 0.1;
            inner.draw_bg.mode = f32::from(mode);
            inner.draw_bg.peak_idx = peak_idx as f32;
            if mode_changed || animate {
                inner.last_hover_idx = -1;
                inner.draw_bg.hover_idx = -1.0;
            }
            inner.draw_bg.light_mode = if pal.is_light { 1.0 } else { 0.0 };
            inner.draw_bg.pop_col = pal.pop;
            inner.draw_bg.sec_col = pal.sec;
            inner.draw_bg.ink_col = pal.ink;
            inner.draw_bg.v0 = vec4(values[0], values[1], values[2], values[3]);
            inner.draw_bg.v1 = vec4(values[4], values[5], values[6], values[7]);
            inner.draw_bg.v2 = vec4(values[8], values[9], values[10], values[11]);
            inner.draw_bg.v3 = vec4(values[12], values[13], values[14], values[15]);
            inner.draw_bg.v4 = vec4(values[16], values[17], values[18], values[19]);
            inner.draw_bg.v5 = vec4(values[20], values[21], values[22], values[23]);
            if mode > 0 && animate {
                inner.draw_bg.reveal = 0.04;
                inner.animating = true;
                inner.last_t = 0.0;
                inner.anim_frame = cx.new_next_frame();
            } else if mode == 3 {
                inner.draw_bg.reveal = 1.0;
                inner.animating = false;
                inner.anim_frame = cx.new_next_frame();
            } else {
                inner.draw_bg.reveal = 1.0;
                inner.animating = false;
                inner.anim_frame = NextFrame::default();
            }
            inner.draw_bg.redraw(cx);
        }
    }

    pub fn stop(&self) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.draw_bg.mode = 0.0;
            inner.animating = false;
            inner.last_t = 0.0;
            inner.anim_frame = NextFrame::default();
        }
    }

    pub fn hovered(&self, actions: &Actions) -> Option<i32> {
        match actions.find_widget_action(self.widget_uid()).cast() {
            FerricRecapChartAction::Hovered(i) => Some(i),
            _ => None,
        }
    }

    pub fn clicked_idx(&self, actions: &Actions) -> Option<i32> {
        match actions.find_widget_action(self.widget_uid()).cast() {
            FerricRecapChartAction::Clicked(i) => Some(i),
            _ => None,
        }
    }

    pub fn hover_cleared(&self, actions: &Actions) -> bool {
        matches!(
            actions.find_widget_action(self.widget_uid()).cast(),
            FerricRecapChartAction::HoverCleared
        )
    }
}

#[derive(Clone, Debug, DefaultNone)]
pub enum FerricLyricsAction {
    SeekMs(u64),
    None,
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawLyricsPill {
    #[deref]
    draw_super: DrawQuad,
    #[live]
    accent: Vec4,
    #[live(0.0_f32)]
    alpha: f32,
    #[live(0.0_f32)]
    hover_mode: f32,
    #[live(0.5_f32)]
    mouse_x: f32,
    #[live(0.0_f32)]
    light_mode: f32,
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawLyricsText {
    #[deref]
    draw_super: DrawText,
    #[live(0.0_f32)]
    blur_amt: f32,
    #[live(0.0_f32)]
    glow_amt: f32,
    #[live]
    accent_col: Vec4,
}

/// Smooth GPU interactive synced lyrics stage:
/// - Unified C1-continuous critically-damped glide (zero bounce, zero stutter, native VSync)
/// - Pre-measured invariant line heights so lines never jump or clip mid-scroll
/// - Smooth uniform full-line active illumination across all wrapped rows (zero broken half-row splits)
/// - Smooth optical SDF depth-of-field softening on inactive lines, un-blurring on hover
/// - Frosted cursor-tracked glass hover pill + timestamp hint + click-any-line-to-seek
#[derive(Live, LiveHook, Widget)]
pub struct FerricLyricsView {
    #[walk]
    walk: Walk,
    #[live(false)]
    compact: bool,
    #[redraw]
    #[live]
    draw_pill: DrawLyricsPill,
    #[redraw]
    #[live]
    draw_line: DrawLyricsText,
    #[redraw]
    #[live]
    draw_active: DrawLyricsText,
    #[redraw]
    #[live]
    draw_ts: DrawText,
    #[rust]
    area: Area,
    #[rust]
    lines: Vec<(u64, String)>,
    #[rust]
    empty_msg: String,
    #[rust]
    active_idx: usize,
    #[rust]
    focus_vals: Vec<f32>,
    #[rust]
    hover_vals: Vec<f32>,
    #[rust]
    scroll_y: f64,
    #[rust]
    scroll_vel: f64,
    #[rust]
    target_scroll_y: f64,
    #[rust]
    manual_scroll_until: f64,
    #[rust]
    accent: Vec4,
    #[rust]
    ui_zoom: f32,
    #[rust]
    light_mode: bool,
    #[rust]
    reveal_alpha_set: bool,
    #[rust]
    reveal_alpha: f32,
    #[rust]
    anim_frame: NextFrame,
    #[rust]
    manual_timer: Timer,
    #[rust]
    is_playing: bool,
    #[rust]
    last_time: f64,
    #[rust]
    hovered_idx: Option<usize>,
    #[rust]
    pressed_idx: Option<usize>,
    #[rust]
    mouse_abs: DVec2,
    #[rust]
    line_rects: Vec<(usize, Rect)>,
    #[rust]
    line_heights: Vec<f64>,
    #[rust]
    heights_measured_w: f32,
    #[rust]
    heights_measured_fs: f32,
    #[rust]
    last_viewport_h: f64,
}

impl FerricLyricsView {
    fn base_step(&self) -> f64 {
        let z = if self.ui_zoom > 0.4 {
            self.ui_zoom as f64
        } else {
            1.0
        };
        if self.compact { 34.0 * z } else { 64.0 * z }
    }

    fn line_gap(&self) -> f64 {
        let z = if self.ui_zoom > 0.4 {
            self.ui_zoom as f64
        } else {
            1.0
        };
        if self.compact { 12.0 * z } else { 24.0 * z }
    }

    fn cumulative_y_of(&self, target_idx: usize) -> f64 {
        let step = self.base_step();
        let gap = self.line_gap();
        let mut y = 0.0_f64;
        for i in 0..target_idx.min(self.lines.len()) {
            let h = self.line_heights.get(i).copied().unwrap_or(0.0);
            y += if h > 1.0 { h + gap } else { step };
        }
        y
    }

    fn total_content_h(&self) -> f64 {
        self.cumulative_y_of(self.lines.len())
    }

    fn recompute_target_scroll(&mut self) {
        if self.lines.is_empty() {
            self.target_scroll_y = 0.0;
            return;
        }
        let vh = self
            .last_viewport_h
            .max(if self.compact { 220.0 } else { 420.0 });
        let anchor_y = if self.compact { vh * 0.34 } else { vh * 0.39 };
        let active_y = self.cumulative_y_of(self.active_idx);
        let desired = (active_y - anchor_y).max(0.0);
        let max_scroll = (self.total_content_h() - vh * 0.42).max(0.0);
        self.target_scroll_y = desired.min(max_scroll);
    }

    fn wake_anim(&mut self, cx: &mut Cx) {
        self.anim_frame = cx.new_next_frame();
        self.area.redraw(cx);
    }
}

fn format_lyric_ts(ms: u64) -> String {
    let total_s = ms / 1000;
    format!("{}:{:02}", total_s / 60, total_s % 60)
}

impl Widget for FerricLyricsView {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        if self.manual_timer.is_event(event).is_some() {
            self.manual_timer = Timer::empty();
            self.manual_scroll_until = 0.0;
            self.recompute_target_scroll();
            self.wake_anim(cx);
            return;
        }
        if let Some(nf) = self.anim_frame.is_event(event) {
            let dt = if self.last_time > 0.0 {
                (nf.time - self.last_time).clamp(0.002, 0.033)
            } else {
                0.016
            };
            self.last_time = nf.time;

            // Pure analytical critically-damped glide (C1-continuous, monotonic, zero overshoot/bounce)
            let omega = if self.compact { 8.8_f64 } else { 6.4_f64 };
            let exp_k = (-omega * dt).exp();
            {
                let x = self.scroll_y - self.target_scroll_y;
                let v = self.scroll_vel;
                let next_x = (x + (v + omega * x) * dt) * exp_k;
                let next_v = (v - omega * (v + omega * x) * dt) * exp_k;
                self.scroll_y = self.target_scroll_y + next_x;
                self.scroll_vel = next_v;
            }

            let focus_k = (1.0 - (-6.8 * dt).exp()) as f32;
            let hover_k = (1.0 - (-8.2 * dt).exp()) as f32;
            let mut max_err = 0.0_f32;
            for (i, fv) in self.focus_vals.iter_mut().enumerate() {
                let target = if i == self.active_idx { 1.0 } else { 0.0 };
                let diff = target - *fv;
                *fv += diff * focus_k;
                if diff.abs() < 0.002 {
                    *fv = target;
                } else {
                    max_err = max_err.max(diff.abs());
                }
            }
            for (i, hv) in self.hover_vals.iter_mut().enumerate() {
                let target = if self.hovered_idx == Some(i) {
                    1.0
                } else {
                    0.0
                };
                let diff = target - *hv;
                *hv += diff * hover_k;
                if diff.abs() < 0.002 {
                    *hv = target;
                } else {
                    max_err = max_err.max(diff.abs());
                }
            }

            let scroll_err = (self.target_scroll_y - self.scroll_y).abs();
            let in_transition =
                scroll_err >= 0.12 || self.scroll_vel.abs() >= 0.4 || max_err >= 0.003;
            if !in_transition {
                self.scroll_y = self.target_scroll_y;
                self.scroll_vel = 0.0;
            } else {
                self.anim_frame = cx.new_next_frame();
            }
            // Native VSync redraw during active transitions; drops immediately to 0 FPS once settled.
            self.area.redraw(cx);
        }

        let uid = self.widget_uid();
        match event.hits(cx, self.area) {
            Hit::FingerScroll(fs) => {
                let max_s = (self.total_content_h() - self.last_viewport_h * 0.35).max(0.0);
                self.target_scroll_y =
                    (self.target_scroll_y + fs.scroll.y * 1.15).clamp(0.0, max_s);
                self.manual_scroll_until = fs.time + 3.6;
                if !self.manual_timer.is_empty() {
                    cx.stop_timer(self.manual_timer);
                }
                self.manual_timer = cx.start_timeout(3.6);
                self.wake_anim(cx);
            }
            Hit::FingerHoverIn(fh) | Hit::FingerHoverOver(fh) => {
                let moved_x = (self.mouse_abs.x - fh.abs.x).abs() > 1.0;
                self.mouse_abs = fh.abs;
                let hit_i = self
                    .line_rects
                    .iter()
                    .find(|(_, r)| r.contains(fh.abs))
                    .map(|(i, _)| *i);
                if hit_i.is_some() {
                    cx.set_cursor(MouseCursor::Hand);
                } else {
                    cx.set_cursor(MouseCursor::Default);
                }
                let hover_changed = hit_i != self.hovered_idx;
                if hover_changed {
                    self.hovered_idx = hit_i;
                    self.wake_anim(cx);
                } else if !self.compact && hit_i.is_some() && moved_x {
                    // Only repaint pointer sheen in fullscreen while actively moving over a lyric pill.
                    self.area.redraw(cx);
                }
            }
            Hit::FingerHoverOut(_) => {
                self.pressed_idx = None;
                if self.hovered_idx.is_some() {
                    self.hovered_idx = None;
                    self.wake_anim(cx);
                }
            }
            Hit::FingerDown(fe) => {
                self.pressed_idx = self
                    .line_rects
                    .iter()
                    .find(|(_, r)| r.contains(fe.abs))
                    .map(|(i, _)| *i);
                if self.pressed_idx.is_some() {
                    self.area.redraw(cx);
                }
            }
            Hit::FingerUp(fe) if fe.is_over && (fe.abs - fe.abs_start).length() < 16.0 => {
                self.pressed_idx = None;
                let clicked = self
                    .line_rects
                    .iter()
                    .find(|(_, r)| r.contains(fe.abs))
                    .and_then(|(idx, _)| self.lines.get(*idx).map(|(ts_ms, _)| (*idx, *ts_ms)));
                if let Some((idx, ts_ms)) = clicked {
                    self.active_idx = idx;
                    self.manual_scroll_until = 0.0;
                    self.recompute_target_scroll();
                    self.wake_anim(cx);
                    cx.widget_action(uid, &scope.path, FerricLyricsAction::SeekMs(ts_ms));
                }
            }
            Hit::FingerUp(_) if self.pressed_idx.is_some() => {
                self.pressed_idx = None;
                self.area.redraw(cx);
            }
            _ => {}
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        cx.begin_turtle(
            walk,
            Layout {
                clip_x: true,
                clip_y: true,
                ..Default::default()
            },
        );
        let rect = cx.turtle().rect();
        self.last_viewport_h = rect.size.y.max(120.0);
        self.line_rects.clear();

        let z = if self.ui_zoom > 0.4 {
            self.ui_zoom
        } else {
            1.0
        };
        let accent = if self.accent.w > 0.5 {
            self.accent
        } else {
            vec4(0.910, 0.416, 0.173, 1.0)
        };

        let reveal_mul = if self.reveal_alpha_set {
            self.reveal_alpha.clamp(0.0, 1.0)
        } else {
            1.0
        };
        if reveal_mul <= 0.005 {
            cx.end_turtle_with_area(&mut self.area);
            return DrawStep::done();
        }

        if self.lines.is_empty() {
            let msg = if self.empty_msg.is_empty() {
                "Play a song to view synced lyrics"
            } else {
                self.empty_msg.as_str()
            };
            let fs = if self.compact { 10.0 * z } else { 15.0 * z };
            self.draw_line.text_style.font_size = fs;
            self.draw_line.font_scale = 1.0;
            self.draw_line.blur_amt = 0.0;
            self.draw_line.glow_amt = 0.0;
            self.draw_line.color = if self.compact && self.light_mode {
                vec4(0.14, 0.17, 0.24, 0.78 * reveal_mul)
            } else {
                vec4(0.72, 0.74, 0.80, 0.65 * reveal_mul)
            };
            let max_w = (rect.size.x - 24.0).max(80.0) as f32;
            let laid =
                self.draw_line
                    .layout(cx, 0.0, 0.0, Some(max_w), true, Align::default(), msg);
            let lh = laid.size_in_lpxs.height as f64;
            let y = rect.pos.y + (rect.size.y - lh) * 0.44;
            let _ = self.draw_line.draw_walk_laidout(
                cx,
                Walk {
                    abs_pos: Some(dvec2(rect.pos.x + 12.0, y)),
                    width: Size::Fixed(max_w as f64),
                    height: Size::Fixed(lh),
                    margin: Margin::default(),
                },
                &laid,
            );
            cx.end_turtle_with_area(&mut self.area);
            return DrawStep::done();
        }

        let top_pad = if self.compact { 12.0 } else { 44.0 };
        let base_fs = if self.compact { 9.5 * z } else { 19.2 * z };
        let max_scale = if self.compact { 1.07_f32 } else { 1.08_f32 };
        let base_step = self.base_step();
        let gap = self.line_gap();
        let pad_x = if self.compact { 11.0 } else { 20.0 };
        let right_margin = if self.compact { 18.0 } else { 40.0 };
        let max_w = (rect.size.x - pad_x - right_margin).max(72.0) as f32;
        let max_x_shift = 6.0_f32;
        // Divide wrapping width by max_scale so scaled active text NEVER overflows pill/panel right edge!
        let stable_wrap_w = ((max_w - max_x_shift) / max_scale).max(52.0);
        let line_count = self.lines.len();
        let needs_measure = self.line_heights.len() != line_count
            || (self.heights_measured_w - stable_wrap_w).abs() > 1.5
            || (self.heights_measured_fs - base_fs).abs() > 0.1;
        if needs_measure {
            let was_empty = self.heights_measured_w <= 1.0;
            self.line_heights.resize(line_count, 0.0);
            self.draw_line.text_style.font_size = base_fs;
            self.draw_line.font_scale = 1.0;
            for ((_, raw), slot) in self.lines.iter().zip(self.line_heights.iter_mut()) {
                let txt = raw.trim();
                let s = if txt.is_empty() { "···" } else { txt };
                let laid = self.draw_line.layout(
                    cx,
                    0.0,
                    0.0,
                    Some(stable_wrap_w),
                    true,
                    Align::default(),
                    s,
                );
                *slot = (laid.size_in_lpxs.height * max_scale) as f64;
            }
            self.heights_measured_w = stable_wrap_w;
            self.heights_measured_fs = base_fs;
            if self.manual_scroll_until == 0.0 {
                self.recompute_target_scroll();
                if was_empty {
                    self.scroll_y = self.target_scroll_y;
                    self.scroll_vel = 0.0;
                }
            }
        }

        let mut base_y = 0.0_f64;

        for i in 0..line_count {
            let (ts_ms, ref text) = self.lines[i];
            let focus = self.focus_vals.get(i).copied().unwrap_or(0.0);
            let hover_v = self.hover_vals.get(i).copied().unwrap_or(0.0);
            let is_pressed = self.pressed_idx == Some(i);

            let cached_h = self.line_heights[i];
            let est_h = if cached_h > 1.0 {
                cached_h
            } else {
                base_step - gap
            };
            let draw_y = rect.pos.y + top_pad + base_y - self.scroll_y;

            // Cull lines far outside viewport while preserving exact cumulative height
            if draw_y + est_h < rect.pos.y - 120.0 {
                base_y += est_h + gap;
                continue;
            }
            if draw_y > rect.pos.y + rect.size.y + 120.0 {
                break;
            }

            // Smooth wide feathered edge fade for inactive lines; NEVER dim the currently sung active line!
            let rel_y = (draw_y + est_h * 0.5 - rect.pos.y) / rect.size.y.max(1.0);
            let fade_zone = if self.compact { 0.14 } else { 0.19 };
            let raw_edge_fade = if rel_y < fade_zone {
                let t = (rel_y / fade_zone).clamp(0.0, 1.0) as f32;
                t * t * (3.0 - 2.0 * t)
            } else if rel_y > 1.0 - fade_zone {
                let t = ((1.0 - rel_y) / fade_zone).clamp(0.0, 1.0) as f32;
                t * t * (3.0 - 2.0 * t)
            } else {
                1.0
            };
            let edge_fade = raw_edge_fade + (1.0 - raw_edge_fade) * focus;

            let dist = i.abs_diff(self.active_idx) as f32;
            let press_scale = if is_pressed { 0.985_f32 } else { 1.0_f32 };
            let scale =
                (1.0 + focus * (max_scale - 1.0) + hover_v * (1.0 - focus) * 0.02) * press_scale;

            // Gentle optical depth-of-field softening on inactive lines (zero boxy glyph edges)
            let base_blur = if self.compact {
                0.0
            } else {
                ((dist - 0.35).max(0.0) * 0.24).clamp(0.0, 0.72)
            };
            let blur_amt = base_blur * (1.0 - focus) * (1.0 - hover_v);

            // High-contrast spotlight hierarchy: active 100% pure white + subtle glow, hover 90%, nearby 34%, distant 16%
            let base_alpha = if self.compact {
                (0.70 - dist * 0.10).clamp(0.28, 0.70)
            } else {
                (0.36 - dist * 0.055).clamp(0.15, 0.36)
            };
            let target_alpha = base_alpha
                + (1.0 - base_alpha) * focus
                + (0.90 - base_alpha).max(0.0) * hover_v * (1.0 - focus);
            let alpha = target_alpha.clamp(0.0, 1.0) * edge_fade * reveal_mul;

            let x_shift = if self.compact {
                (focus as f64) * 5.0 + (hover_v as f64) * 2.5
            } else {
                (hover_v as f64) * 5.0 * (1.0 - focus as f64)
            };
            let draw_x = rect.pos.x + pad_x + x_shift;

            let display_str = if text.trim().is_empty() {
                "···"
            } else {
                text.as_str()
            };

            // Layout with invariant scale-safe wrap width so lines NEVER clip right edge OR jump height mid-transition!
            let use_active_draw = focus > 0.35;
            let laid = if use_active_draw {
                self.draw_active.text_style.font_size = base_fs;
                self.draw_active.font_scale = scale;
                self.draw_active.layout(
                    cx,
                    0.0,
                    0.0,
                    Some(stable_wrap_w),
                    true,
                    Align::default(),
                    display_str,
                )
            } else {
                self.draw_line.text_style.font_size = base_fs;
                self.draw_line.font_scale = scale;
                self.draw_line.layout(
                    cx,
                    0.0,
                    0.0,
                    Some(stable_wrap_w),
                    true,
                    Align::default(),
                    display_str,
                )
            };

            let stable_h = if cached_h > 1.0 {
                cached_h
            } else {
                (laid.size_in_lpxs.height * max_scale) as f64
            };
            let actual_h = (laid.size_in_lpxs.height * scale) as f64;
            let text_y = draw_y + (stable_h - actual_h) * 0.5;

            let pill_pad_y = if self.compact { 5.0 } else { 12.0 };
            let pill_rect = Rect {
                pos: dvec2(rect.pos.x + 2.0, text_y - pill_pad_y),
                size: dvec2((rect.size.x - 10.0).max(24.0), actual_h + pill_pad_y * 2.0),
            };

            // 1. Frosted interactive glass hover pill (fullscreen) OR subtle active accent pill (compact)
            let pill_lm = if self.compact && self.light_mode {
                1.0_f32
            } else {
                0.0_f32
            };
            if !self.compact && hover_v > 0.015 {
                let mx_norm = ((self.mouse_abs.x - pill_rect.pos.x) / pill_rect.size.x.max(1.0))
                    .clamp(0.0, 1.0) as f32;
                self.draw_pill.accent = accent;
                self.draw_pill.hover_mode = 1.0;
                self.draw_pill.mouse_x = mx_norm;
                self.draw_pill.light_mode = 0.0;
                self.draw_pill.alpha = hover_v * edge_fade * reveal_mul;
                self.draw_pill.draw_abs(cx, pill_rect);
            } else if self.compact && (focus > 0.03 || hover_v > 0.03) {
                self.draw_pill.accent = accent;
                self.draw_pill.hover_mode = if focus > 0.25 { 0.0 } else { 1.0 };
                self.draw_pill.mouse_x = 0.5;
                self.draw_pill.light_mode = pill_lm;
                self.draw_pill.alpha = focus.max(hover_v * 0.7) * edge_fade * reveal_mul;
                self.draw_pill.draw_abs(cx, pill_rect);
            }

            // 2. Smooth uniform full-line illumination across ALL wrapped rows (zero broken half-row karaoke splits)
            let use_dark_ink = self.compact && self.light_mode;
            let bright_col = if use_dark_ink {
                vec4(0.055, 0.067, 0.098, alpha)
            } else {
                vec4(1.0, 1.0, 1.0, alpha)
            };

            let draw_rect = if use_active_draw {
                self.draw_active.blur_amt = 0.0;
                self.draw_active.glow_amt = if self.compact || use_dark_ink {
                    0.0
                } else {
                    focus * edge_fade
                };
                self.draw_active.accent_col = accent;
                self.draw_active.color = bright_col;
                self.draw_active.draw_walk_laidout(
                    cx,
                    Walk {
                        abs_pos: Some(dvec2(draw_x, text_y)),
                        width: Size::Fixed((max_w - x_shift as f32).max(60.0) as f64),
                        height: Size::Fixed(actual_h),
                        margin: Margin::default(),
                    },
                    &laid,
                )
            } else {
                self.draw_line.blur_amt = blur_amt;
                self.draw_line.glow_amt = 0.0;
                self.draw_line.color = if use_dark_ink {
                    if hover_v > 0.05 {
                        vec4(0.04, 0.05, 0.08, alpha)
                    } else {
                        vec4(0.14, 0.17, 0.24, alpha)
                    }
                } else if hover_v > 0.05 {
                    vec4(0.96, 0.97, 1.0, alpha)
                } else {
                    vec4(0.88, 0.90, 0.94, alpha)
                };
                self.draw_line.draw_walk_laidout(
                    cx,
                    Walk {
                        abs_pos: Some(dvec2(draw_x, text_y)),
                        width: Size::Fixed((max_w - x_shift as f32).max(60.0) as f64),
                        height: Size::Fixed(actual_h),
                        margin: Margin::default(),
                    },
                    &laid,
                )
            };

            // 3. Subtle timestamp badge on hover in fullscreen mode so users can seek precisely
            if !self.compact && hover_v > 0.05 {
                let ts_txt = format_lyric_ts(ts_ms);
                self.draw_ts.text_style.font_size = 8.4 * z;
                self.draw_ts.color = vec4(1.0, 1.0, 1.0, 0.48 * hover_v * edge_fade);
                self.draw_ts.draw_abs(
                    cx,
                    dvec2(
                        (pill_rect.pos.x + pill_rect.size.x - 42.0).max(draw_x + 20.0),
                        text_y + (actual_h * 0.5) - 6.0,
                    ),
                    &ts_txt,
                );
            }

            self.line_rects.push((
                i,
                Rect {
                    pos: pill_rect.pos,
                    size: dvec2(
                        pill_rect.size.x,
                        pill_rect.size.y.max(draw_rect.size.y + pill_pad_y),
                    ),
                },
            ));

            base_y += stable_h + gap;
        }

        cx.end_turtle_with_area(&mut self.area);
        DrawStep::done()
    }
}

impl FerricLyricsViewRef {
    pub fn seek_ms(&self, actions: &Actions) -> Option<u64> {
        if let FerricLyricsAction::SeekMs(ms) = actions.find_widget_action(self.widget_uid()).cast()
        {
            return Some(ms);
        }
        None
    }

    pub fn set_empty_message(&self, cx: &mut Cx, msg: &str) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.lines.clear();
            inner.focus_vals.clear();
            inner.hover_vals.clear();
            inner.line_heights.clear();
            inner.heights_measured_w = 0.0;
            inner.heights_measured_fs = 0.0;
            inner.empty_msg = msg.to_string();
            inner.active_idx = 0;
            inner.scroll_y = 0.0;
            inner.scroll_vel = 0.0;
            inner.target_scroll_y = 0.0;
            inner.area.redraw(cx);
        }
    }

    pub fn set_lyrics(&self, cx: &mut Cx, items: Vec<(u64, String)>) {
        if let Some(mut inner) = self.borrow_mut() {
            let n = items.len();
            inner.lines = items;
            inner.focus_vals = vec![0.0; n];
            inner.hover_vals = vec![0.0; n];
            inner.line_heights.clear();
            inner.heights_measured_w = 0.0;
            inner.heights_measured_fs = 0.0;
            if n > 0 {
                inner.focus_vals[0] = 1.0;
            }
            inner.active_idx = 0;
            inner.scroll_y = 0.0;
            inner.scroll_vel = 0.0;
            inner.target_scroll_y = 0.0;
            inner.manual_scroll_until = 0.0;
            inner.wake_anim(cx);
        }
    }

    pub fn set_active_index(&self, cx: &mut Cx, idx: usize) {
        if let Some(mut inner) = self.borrow_mut() {
            if inner.lines.is_empty() {
                return;
            }
            let clamped = idx.min(inner.lines.len() - 1);
            if clamped != inner.active_idx {
                inner.active_idx = clamped;
                if inner.last_time >= inner.manual_scroll_until {
                    inner.recompute_target_scroll();
                }
                inner.wake_anim(cx);
            }
        }
    }

    pub fn set_playback_state(&self, cx: &mut Cx, _pos_ms: u64, is_playing: bool) {
        if let Some(mut inner) = self.borrow_mut() {
            let was_playing = inner.is_playing;
            inner.is_playing = is_playing;
            if was_playing && !is_playing {
                if !inner.manual_timer.is_empty() {
                    cx.stop_timer(inner.manual_timer);
                    inner.manual_timer = Timer::empty();
                    inner.manual_scroll_until = 0.0;
                }
                if (inner.target_scroll_y - inner.scroll_y).abs() < 0.25 {
                    inner.anim_frame = NextFrame::default();
                }
            }
        }
    }

    pub fn set_style(&self, cx: &mut Cx, accent: Vec4, ui_zoom: f32, light_mode: bool) {
        if let Some(mut inner) = self.borrow_mut() {
            let next_zoom = ui_zoom.clamp(0.65, 1.40);
            let zoom_changed = (inner.ui_zoom - next_zoom).abs() > 0.005;
            let color_changed = (inner.accent.x - accent.x).abs() > 0.005
                || (inner.accent.y - accent.y).abs() > 0.005
                || (inner.accent.z - accent.z).abs() > 0.005
                || inner.light_mode != light_mode;
            inner.accent = accent;
            inner.ui_zoom = next_zoom;
            inner.light_mode = light_mode;
            if zoom_changed {
                inner.heights_measured_fs = 0.0;
            }
            if zoom_changed || color_changed {
                inner.area.redraw(cx);
            }
        }
    }

    pub fn set_reveal_alpha(&self, cx: &mut Cx, alpha: f32) {
        if let Some(mut inner) = self.borrow_mut() {
            let next = alpha.clamp(0.0, 1.0);
            if inner.reveal_alpha_set && (inner.reveal_alpha - next).abs() < 0.004 {
                return;
            }
            inner.reveal_alpha_set = true;
            inner.reveal_alpha = next;
            inner.area.redraw(cx);
        }
    }
}

#[derive(Clone, Debug, DefaultNone)]
pub enum FerricColorPickerAction {
    None,
    Changed(String),
    Committed(String),
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawColorPicker {
    #[deref]
    draw_super: DrawQuad,
    #[live(0.62_f32)]
    hue: f32,
    #[live(0.45_f32)]
    sat: f32,
    #[live(0.08_f32)]
    val: f32,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum PickerDragZone {
    None,
    SvPad,
    HueBar,
}

/// Interactive 2D HSV Saturation-Value pad + 360-degree Hue rainbow bar for custom Acrylic glass tinting.
#[derive(Live, LiveHook, Widget)]
pub struct FerricColorPicker {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawColorPicker,
    #[rust(PickerDragZone::None)]
    drag_zone: PickerDragZone,
}

fn hsv_to_rgb_u8(h: f32, s: f32, v: f32) -> (u8, u8, u8) {
    let h = h.rem_euclid(1.0);
    let s = s.clamp(0.0, 1.0);
    let v = v.clamp(0.0, 1.0);
    let c = v * s;
    let hp = h * 6.0;
    let x = c * (1.0 - ((hp % 2.0) - 1.0).abs());
    let (r1, g1, b1) = if hp < 1.0 {
        (c, x, 0.0)
    } else if hp < 2.0 {
        (x, c, 0.0)
    } else if hp < 3.0 {
        (0.0, c, x)
    } else if hp < 4.0 {
        (0.0, x, c)
    } else if hp < 5.0 {
        (x, 0.0, c)
    } else {
        (c, 0.0, x)
    };
    let m = v - c;
    (
        ((r1 + m).clamp(0.0, 1.0) * 255.0).round() as u8,
        ((g1 + m).clamp(0.0, 1.0) * 255.0).round() as u8,
        ((b1 + m).clamp(0.0, 1.0) * 255.0).round() as u8,
    )
}

fn rgb_u8_to_hsv(r: u8, g: u8, b: u8) -> (f32, f32, f32) {
    let rf = r as f32 / 255.0;
    let gf = g as f32 / 255.0;
    let bf = b as f32 / 255.0;
    let max_c = rf.max(gf).max(bf);
    let min_c = rf.min(gf).min(bf);
    let delta = max_c - min_c;
    let h = if delta < 1e-5 {
        0.0
    } else if (max_c - rf).abs() < 1e-5 {
        (((gf - bf) / delta).rem_euclid(6.0)) / 6.0
    } else if (max_c - gf).abs() < 1e-5 {
        (((bf - rf) / delta) + 2.0) / 6.0
    } else {
        (((rf - gf) / delta) + 4.0) / 6.0
    };
    let s = if max_c < 1e-5 { 0.0 } else { delta / max_c };
    (h.clamp(0.0, 1.0), s.clamp(0.0, 1.0), max_c.clamp(0.0, 1.0))
}

impl FerricColorPicker {
    fn current_hex(&self) -> String {
        let (r, g, b) = hsv_to_rgb_u8(self.draw_bg.hue, self.draw_bg.sat, self.draw_bg.val);
        format!("#{r:02X}{g:02X}{b:02X}")
    }

    fn update_from_abs(&mut self, cx: &mut Cx, abs: DVec2, zone: PickerDragZone) -> bool {
        let rect = self.draw_bg.area().rect(cx);
        if rect.size.x < 10.0 || rect.size.y < 30.0 {
            return false;
        }
        let hue_h = 16.0;
        let gap = 10.0;
        let sv_h = (rect.size.y - hue_h - gap).max(24.0);
        match zone {
            PickerDragZone::SvPad => {
                let s = ((abs.x - rect.pos.x) / rect.size.x).clamp(0.0, 1.0) as f32;
                let v = (1.0 - (abs.y - rect.pos.y) / sv_h).clamp(0.0, 1.0) as f32;
                self.draw_bg.sat = s;
                self.draw_bg.val = v;
                self.draw_bg.redraw(cx);
                true
            }
            PickerDragZone::HueBar => {
                let h = ((abs.x - rect.pos.x) / rect.size.x).clamp(0.0, 0.999) as f32;
                self.draw_bg.hue = h;
                self.draw_bg.redraw(cx);
                true
            }
            PickerDragZone::None => false,
        }
    }

    fn hit_zone(&self, cx: &Cx, abs: DVec2) -> PickerDragZone {
        let rect = self.draw_bg.area().rect(cx);
        let hue_h = 16.0;
        let gap = 10.0;
        let sv_h = (rect.size.y - hue_h - gap).max(24.0);
        let local_y = abs.y - rect.pos.y;
        if local_y >= sv_h + gap * 0.5 {
            PickerDragZone::HueBar
        } else {
            PickerDragZone::SvPad
        }
    }
}

impl Widget for FerricColorPicker {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        let uid = self.widget_uid();
        match event.hits(cx, self.draw_bg.area()) {
            Hit::FingerHoverIn(_) | Hit::FingerHoverOver(_) => {
                cx.set_cursor(MouseCursor::Hand);
            }
            Hit::FingerDown(fe) => {
                cx.set_cursor(MouseCursor::Hand);
                let z = self.hit_zone(cx, fe.abs);
                self.drag_zone = z;
                if self.update_from_abs(cx, fe.abs, z) {
                    cx.widget_action(
                        uid,
                        &scope.path,
                        FerricColorPickerAction::Changed(self.current_hex()),
                    );
                }
            }
            Hit::FingerMove(fe) if self.drag_zone != PickerDragZone::None => {
                let z = self.drag_zone;
                if self.update_from_abs(cx, fe.abs, z) {
                    cx.widget_action(
                        uid,
                        &scope.path,
                        FerricColorPickerAction::Changed(self.current_hex()),
                    );
                }
            }
            Hit::FingerUp(fe) if self.drag_zone != PickerDragZone::None => {
                let z = self.drag_zone;
                let _ = self.update_from_abs(cx, fe.abs, z);
                self.drag_zone = PickerDragZone::None;
                cx.widget_action(
                    uid,
                    &scope.path,
                    FerricColorPickerAction::Committed(self.current_hex()),
                );
            }
            _ => {}
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

impl FerricColorPickerRef {
    pub fn set_hex(&self, cx: &mut Cx, hex: &str) {
        let Ok((r, g, b)) = ferric_core::theme::parse_hex_rgb(hex) else {
            return;
        };
        if let Some(mut inner) = self.borrow_mut() {
            if inner.drag_zone != PickerDragZone::None {
                return;
            }
            let (h, s, v) = rgb_u8_to_hsv(r, g, b);
            // Preserve previous hue when color is achromatic (e.g. pure black/smoke gray)
            if s > 0.02 {
                inner.draw_bg.hue = h;
            }
            inner.draw_bg.sat = s;
            inner.draw_bg.val = v;
            inner.draw_bg.redraw(cx);
        }
    }

    pub fn changed(&self, actions: &Actions) -> Option<String> {
        let mut last = None;
        for action in actions.filter_widget_actions(self.widget_uid()) {
            if let FerricColorPickerAction::Changed(hex) = action.cast() {
                last = Some(hex);
            }
        }
        last
    }

    pub fn committed(&self, actions: &Actions) -> Option<String> {
        let mut last = None;
        for action in actions.filter_widget_actions(self.widget_uid()) {
            if let FerricColorPickerAction::Committed(hex) = action.cast() {
                last = Some(hex);
            }
        }
        last
    }
}

#[cfg(test)]
mod color_picker_tests {
    use super::*;

    #[test]
    fn hsv_rgb_roundtrip_matches_known_colors() {
        for (r, g, b) in [
            (232, 106, 44),
            (11, 13, 20),
            (43, 20, 10),
            (12, 24, 46),
            (11, 33, 24),
        ] {
            let (h, s, v) = rgb_u8_to_hsv(r, g, b);
            let (r2, g2, b2) = hsv_to_rgb_u8(h, s, v);
            assert!((r as i32 - r2 as i32).abs() <= 1);
            assert!((g as i32 - g2 as i32).abs() <= 1);
            assert!((b as i32 - b2 as i32).abs() <= 1);
        }
    }
}

// ============================================================================
// REAL-TIME DX11 LIQUID GLASS BACKDROP CAPTURE & SNELL REFRACTION WIDGETS
// ============================================================================

thread_local! {
    static LIQUID_GLASS_BACKDROP: std::cell::RefCell<Option<(Texture, Rect)>> =
        const { std::cell::RefCell::new(None) };
    static LIQUID_GLASS_OCCLUDERS: std::cell::RefCell<Vec<Area>> =
        const { std::cell::RefCell::new(Vec::new()) };
}

fn point_hits_glass_occluder(cx: &Cx, abs: DVec2) -> bool {
    LIQUID_GLASS_OCCLUDERS.with(|cell| {
        cell.borrow().iter().any(|area| {
            if !area.is_valid(cx) {
                return false;
            }
            // Query clipped_rect at event time (AFTER parent align passes such as bottom_bar_wrap's
            // align: { y: 1.0 } have shifted the floating bar to its final screen coordinates).
            let r = area.clipped_rect(cx);
            r.size.x > 10.0 && r.size.y > 10.0 && r.size.y < 160.0 && r.contains(abs)
        })
    })
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawGlassStageAurora {
    #[deref]
    draw_super: DrawQuad,
    #[live]
    accent_col: Vec4,
    #[live]
    tint_col: Vec4,
    #[live]
    zone0: Vec4,
    #[live]
    zone1: Vec4,
    #[live]
    zone2: Vec4,
    #[live]
    zone3: Vec4,
    #[live]
    canvas_col: Vec4,
    #[live]
    stage_flags: Vec4,
    #[live]
    bg_params0: Vec4,
    #[live]
    bg_params1: Vec4,
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawBgPreview {
    #[deref]
    draw_super: DrawQuad,
    #[live]
    params0: Vec4,
    #[live]
    params1: Vec4,
    #[live]
    border_col: Vec4,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricBgPreview {
    #[walk]
    walk: Walk,
    #[redraw]
    #[live]
    draw_bg: DrawBgPreview,
}

impl Widget for FerricBgPreview {
    fn handle_event(&mut self, _cx: &mut Cx, _event: &Event, _scope: &mut Scope) {}

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        let _ = self.draw_bg.draw_walk(cx, walk);
        DrawStep::done()
    }
}

impl FerricBgPreviewRef {
    #[allow(clippy::too_many_arguments)]
    pub fn set_preview(
        &self,
        cx: &mut Cx,
        tex: Option<(Texture, f32)>,
        dim: f32,
        blur: f32,
        scale: f32,
        offset_x: f32,
        offset_y: f32,
        light_mode: f32,
    ) {
        if let Some(mut inner) = self.borrow_mut() {
            let (has_tex, aspect) = if let Some((t, asp)) = tex {
                inner.draw_bg.draw_vars.set_texture(0, &t);
                (1.0_f32, asp.clamp(0.25, 4.0))
            } else {
                inner.draw_bg.draw_vars.empty_texture(0);
                (0.0_f32, 1.7777_f32)
            };
            inner.draw_bg.params0 =
                vec4(has_tex, aspect, dim.clamp(0.0, 0.85), blur.clamp(0.0, 1.0));
            inner.draw_bg.params1 = vec4(
                scale.clamp(0.5, 3.0),
                offset_x.clamp(-1.0, 1.0),
                offset_y.clamp(-1.0, 1.0),
                light_mode,
            );
            inner.draw_bg.redraw(cx);
        }
    }
}

thread_local! {
    static LIQUID_GLASS_BG_BLUR: std::cell::RefCell<Option<(Texture, Vec2)>> = const { std::cell::RefCell::new(None) };
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricCustomBackdrop {
    #[walk]
    walk: Walk,
    #[live(false)]
    lg_enabled: bool,
    #[redraw]
    #[live]
    draw_bg: DrawGlassStageAurora,
    #[redraw]
    #[live]
    draw_blur_h: DrawGlassStageBlur,
    #[redraw]
    #[live]
    draw_blur_v: DrawGlassStageBlur,
    #[redraw]
    #[live]
    draw_blit: DrawGlassStageBlit,
    #[rust]
    raw_pass: Option<Pass>,
    #[rust]
    raw_draw_list: Option<DrawList2d>,
    #[rust]
    raw_texture: Option<Texture>,
    #[rust]
    blur_h_pass: Option<Pass>,
    #[rust]
    blur_h_draw_list: Option<DrawList2d>,
    #[rust]
    blur_h_texture: Option<Texture>,
    #[rust]
    blur_v_pass: Option<Pass>,
    #[rust]
    blur_v_draw_list: Option<DrawList2d>,
    #[rust]
    blur_v_texture: Option<Texture>,
    #[rust]
    area: Area,
    #[rust]
    last_rect_size: DVec2,
    #[rust]
    dirty_frames: u8,
    #[rust]
    cur_zones: [[f32; 3]; 4],
    #[rust]
    target_zones: [[f32; 3]; 4],
    #[rust]
    cur_has_zones: f32,
    #[rust]
    target_has_zones: f32,
    #[rust]
    zones_inited: bool,
    #[rust]
    lerp_frame: NextFrame,
    #[rust]
    dirty_next_frame: NextFrame,
    #[rust]
    vram_free_frame: NextFrame,
    #[rust]
    last_time: f64,
}

impl Widget for FerricCustomBackdrop {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, _scope: &mut Scope) {
        if self.vram_free_frame.is_event(event).is_some() && !self.lg_enabled {
            cx.textures.free_unused_textures();
        }
        if self.dirty_next_frame.is_event(event).is_some()
            && self.lg_enabled
            && self.dirty_frames > 0
        {
            self.draw_bg.redraw(cx);
            self.draw_blit.redraw(cx);
        }
        if let Some(nf) = self.lerp_frame.is_event(event) {
            let dt = if self.last_time > 0.0 {
                (nf.time - self.last_time).clamp(0.004, 0.05) as f32
            } else {
                0.016
            };
            self.last_time = nf.time;
            let k = 1.0 - (-5.2 * dt).exp();
            let mut max_diff = (self.target_has_zones - self.cur_has_zones).abs();
            self.cur_has_zones += (self.target_has_zones - self.cur_has_zones) * k;
            for i in 0..4 {
                for c in 0..3 {
                    let d = self.target_zones[i][c] - self.cur_zones[i][c];
                    max_diff = max_diff.max(d.abs());
                    self.cur_zones[i][c] += d * k;
                }
            }
            if max_diff <= 0.0025 {
                self.cur_zones = self.target_zones;
                self.cur_has_zones = self.target_has_zones;
                self.last_time = 0.0;
            } else {
                self.lerp_frame = cx.new_next_frame();
            }
            self.draw_bg.zone0 = vec4(
                self.cur_zones[0][0],
                self.cur_zones[0][1],
                self.cur_zones[0][2],
                1.0,
            );
            self.draw_bg.zone1 = vec4(
                self.cur_zones[1][0],
                self.cur_zones[1][1],
                self.cur_zones[1][2],
                1.0,
            );
            self.draw_bg.zone2 = vec4(
                self.cur_zones[2][0],
                self.cur_zones[2][1],
                self.cur_zones[2][2],
                1.0,
            );
            self.draw_bg.zone3 = vec4(
                self.cur_zones[3][0],
                self.cur_zones[3][1],
                self.cur_zones[3][2],
                1.0,
            );
            self.draw_bg.stage_flags.x = self.cur_has_zones;
            if self.lg_enabled {
                self.dirty_frames = self.dirty_frames.max(2);
                self.draw_bg.redraw(cx);
                self.draw_blit.redraw(cx);
            }
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, _scope: &mut Scope, walk: Walk) -> DrawStep {
        let rect = cx.walk_turtle(walk);
        if !self.lg_enabled {
            makepad_draw::shader::draw_color::set_global_glass_backdrop(None);
            LIQUID_GLASS_BG_BLUR.with(|cell| *cell.borrow_mut() = None);
            if self.draw_bg.bg_params0.x > 0.5 && rect.size.x >= 2.0 && rect.size.y >= 2.0 {
                self.draw_bg.stage_flags.z = 0.0;
                self.draw_bg.bg_params1.w = 1.0;
                self.draw_bg.draw_abs(cx, rect);
            }
            return DrawStep::done();
        }

        if rect.size.x < 2.0 || rect.size.y < 2.0 {
            makepad_draw::shader::draw_color::set_global_glass_backdrop(None);
            LIQUID_GLASS_BG_BLUR.with(|cell| *cell.borrow_mut() = None);
            return DrawStep::done();
        }

        let size_changed = (rect.size.x - self.last_rect_size.x).abs() > 0.5
            || (rect.size.y - self.last_rect_size.y).abs() > 0.5;
        if size_changed || self.raw_texture.is_none() {
            self.last_rect_size = rect.size;
            self.dirty_frames = self.dirty_frames.max(2);
        }

        let native_dpi = cx.current_dpi_factor().max(1.0);
        // Half-resolution blur pass: 75% less VRAM & GPU fill rate, creamier optical blur!
        let blur_dpi = (native_dpi * 0.50).clamp(0.45, 0.75);

        let blur_v_pass = self.blur_v_pass.get_or_insert_with(|| Pass::new(cx));
        let blur_v_draw_list = self
            .blur_v_draw_list
            .get_or_insert_with(|| DrawList2d::new(cx));
        let blur_v_tex = self.blur_v_texture.get_or_insert_with(|| {
            let tex = Texture::new_with_format(
                cx,
                TextureFormat::RenderBGRAu8 {
                    size: TextureSize::Auto,
                    initial: true,
                },
            );
            blur_v_pass.set_color_texture(
                cx,
                &tex,
                PassClearColor::ClearWith(vec4(0.0, 0.0, 0.0, 0.0)),
            );
            tex
        });

        let blur_h_pass = self.blur_h_pass.get_or_insert_with(|| Pass::new(cx));
        let blur_h_draw_list = self
            .blur_h_draw_list
            .get_or_insert_with(|| DrawList2d::new(cx));
        let blur_h_tex = self.blur_h_texture.get_or_insert_with(|| {
            let tex = Texture::new_with_format(
                cx,
                TextureFormat::RenderBGRAu8 {
                    size: TextureSize::Auto,
                    initial: true,
                },
            );
            blur_h_pass.set_color_texture(
                cx,
                &tex,
                PassClearColor::ClearWith(vec4(0.0, 0.0, 0.0, 0.0)),
            );
            tex
        });

        let raw_pass = self.raw_pass.get_or_insert_with(|| Pass::new(cx));
        let raw_draw_list = self
            .raw_draw_list
            .get_or_insert_with(|| DrawList2d::new(cx));
        let raw_tex = self.raw_texture.get_or_insert_with(|| {
            let tex = Texture::new_with_format(
                cx,
                TextureFormat::RenderBGRAu8 {
                    size: TextureSize::Auto,
                    initial: true,
                },
            );
            raw_pass.set_color_texture(
                cx,
                &tex,
                PassClearColor::ClearWith(vec4(0.0, 0.0, 0.0, 0.0)),
            );
            tex
        });

        // Dirty-flagged pre-blur: ONLY executes GPU passes when backdrop photo/aurora/size changed
        // (0.00 ms GPU blur cost during steady scrolling, hovering, typing, or music playback!)
        if self.dirty_frames > 0 {
            makepad_draw::shader::draw_color::set_global_glass_backdrop(None);
            self.dirty_frames -= 1;
            self.draw_bg.stage_flags.z = 0.0;
            self.draw_bg.bg_params1.w = 0.0;

            cx.make_child_pass(blur_v_pass);
            cx.begin_pass(blur_v_pass, Some(blur_dpi));

            cx.make_child_pass(blur_h_pass);
            cx.begin_pass(blur_h_pass, Some(blur_dpi));

            cx.make_child_pass(raw_pass);
            cx.begin_pass(raw_pass, Some(native_dpi));
            raw_draw_list.begin_always(cx);
            self.draw_bg.draw_abs(
                cx,
                Rect {
                    pos: dvec2(0.0, 0.0),
                    size: rect.size,
                },
            );
            raw_draw_list.end(cx);
            cx.end_pass(raw_pass);

            blur_h_draw_list.begin_always(cx);
            self.draw_blur_h.draw_vars.set_texture(0, raw_tex);
            self.draw_blur_h.tex_step = vec2(1.10 / rect.size.x as f32, 0.0);
            self.draw_blur_h.draw_abs(
                cx,
                Rect {
                    pos: dvec2(0.0, 0.0),
                    size: rect.size,
                },
            );
            blur_h_draw_list.end(cx);
            cx.end_pass(blur_h_pass);

            blur_v_draw_list.begin_always(cx);
            self.draw_blur_v.draw_vars.set_texture(0, blur_h_tex);
            self.draw_blur_v.tex_step = vec2(0.0, 1.10 / rect.size.y as f32);
            self.draw_blur_v.draw_abs(
                cx,
                Rect {
                    pos: dvec2(0.0, 0.0),
                    size: rect.size,
                },
            );
            blur_v_draw_list.end(cx);
            cx.end_pass(blur_v_pass);

            if self.dirty_frames > 0 {
                self.dirty_next_frame = cx.new_next_frame();
            }
        }

        self.draw_blit.draw_vars.set_texture(0, raw_tex);
        self.draw_blit.draw_abs(cx, rect);
        self.area = self.draw_blit.area();
        cx.set_pass_area(raw_pass, self.area);
        cx.set_pass_area(blur_h_pass, self.area);
        cx.set_pass_area(blur_v_pass, self.area);

        let win_sz = vec2(rect.size.x as f32, rect.size.y as f32);
        let blur_clone = blur_v_tex.clone();
        LIQUID_GLASS_BG_BLUR.with(|cell| {
            *cell.borrow_mut() = Some((blur_clone.clone(), win_sz));
        });
        makepad_draw::shader::draw_color::set_global_glass_backdrop(Some((
            blur_clone,
            vec2(rect.pos.x as f32, rect.pos.y as f32),
            win_sz,
        )));

        DrawStep::done()
    }
}

impl FerricCustomBackdropRef {
    #[allow(clippy::too_many_arguments)]
    pub fn set_backdrop_state(
        &self,
        cx: &mut Cx,
        lg_enabled: bool,
        accent: Vec4,
        tint: Vec4,
        _opacity: f32,
        light_mode: f32,
        adaptive_bg: bool,
    ) {
        if let Some(mut inner) = self.borrow_mut() {
            let was_lg = inner.lg_enabled;
            inner.lg_enabled = lg_enabled;
            inner.draw_bg.accent_col = accent;
            inner.draw_bg.tint_col = tint;
            inner.draw_bg.stage_flags.y = if adaptive_bg { 1.0 } else { 0.0 };
            inner.draw_bg.stage_flags.z = 0.0;
            inner.draw_bg.stage_flags.w = light_mode;
            if !lg_enabled && was_lg {
                inner.draw_blur_h.draw_vars.empty_texture(0);
                inner.draw_blur_v.draw_vars.empty_texture(0);
                inner.draw_blit.draw_vars.empty_texture(0);
                // Keep Pass/DrawList2d handles allocated so monotonic PassId ordering
                // (Backdrop < Stage) is never inverted by IdPool LIFO reuse on re-entry;
                // detach passes and drop Texture handles so D3D11 RTV/SRVs actually free.
                if let Some(p) = &inner.raw_pass {
                    p.detach_and_clear_color_textures(cx);
                }
                if let Some(p) = &inner.blur_h_pass {
                    p.detach_and_clear_color_textures(cx);
                }
                if let Some(p) = &inner.blur_v_pass {
                    p.detach_and_clear_color_textures(cx);
                }
                inner.raw_texture = None;
                inner.blur_h_texture = None;
                inner.blur_v_texture = None;
                LIQUID_GLASS_BG_BLUR.with(|cell| *cell.borrow_mut() = None);
                makepad_draw::shader::draw_color::set_global_glass_backdrop(None);
                cx.textures.free_unused_textures();
                inner.vram_free_frame = cx.new_next_frame();
            }
            inner.dirty_frames = inner.dirty_frames.max(2);
            inner.draw_bg.redraw(cx);
            inner.draw_blit.redraw(cx);
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn set_custom_bg_texture(
        &self,
        cx: &mut Cx,
        tex: Option<(Texture, f32)>,
        dim: f32,
        blur: f32,
        scale: f32,
        offset_x: f32,
        offset_y: f32,
        light_mode: f32,
    ) {
        if let Some(mut inner) = self.borrow_mut() {
            let (has_tex, aspect) = if let Some((t, asp)) = tex {
                inner.draw_bg.draw_vars.set_texture(0, &t);
                (1.0_f32, asp.clamp(0.25, 4.0))
            } else {
                inner.draw_bg.draw_vars.empty_texture(0);
                (0.0_f32, 1.7777_f32)
            };
            inner.draw_bg.bg_params0 =
                vec4(has_tex, aspect, dim.clamp(0.0, 0.85), blur.clamp(0.0, 1.0));
            inner.draw_bg.bg_params1 = vec4(
                scale.clamp(0.5, 3.0),
                offset_x.clamp(-1.0, 1.0),
                offset_y.clamp(-1.0, 1.0),
                inner.draw_bg.bg_params1.w,
            );
            inner.draw_bg.stage_flags.w = light_mode;
            inner.dirty_frames = inner.dirty_frames.max(2);
            inner.draw_bg.redraw(cx);
            inner.draw_blit.redraw(cx);
        }
    }

    pub fn set_aurora_zones(&self, cx: &mut Cx, zones: Option<[[f32; 3]; 4]>) {
        if let Some(mut inner) = self.borrow_mut() {
            let (next_z, next_has) = match zones {
                Some(z) => (z, 1.0_f32),
                None => (inner.target_zones, 0.0_f32),
            };
            if !inner.zones_inited {
                inner.zones_inited = true;
                inner.cur_zones = next_z;
                inner.target_zones = next_z;
                inner.cur_has_zones = next_has;
                inner.target_has_zones = next_has;
                inner.draw_bg.zone0 = vec4(next_z[0][0], next_z[0][1], next_z[0][2], 1.0);
                inner.draw_bg.zone1 = vec4(next_z[1][0], next_z[1][1], next_z[1][2], 1.0);
                inner.draw_bg.zone2 = vec4(next_z[2][0], next_z[2][1], next_z[2][2], 1.0);
                inner.draw_bg.zone3 = vec4(next_z[3][0], next_z[3][1], next_z[3][2], 1.0);
                inner.draw_bg.stage_flags.x = next_has;
                inner.dirty_frames = inner.dirty_frames.max(2);
                inner.draw_bg.redraw(cx);
                inner.draw_blit.redraw(cx);
                return;
            }
            let mut diff = (next_has - inner.target_has_zones).abs();
            for i in 0..4 {
                for c in 0..3 {
                    diff = diff.max((next_z[i][c] - inner.target_zones[i][c]).abs());
                }
            }
            if diff > 0.004 {
                inner.target_zones = next_z;
                inner.target_has_zones = next_has;
                inner.last_time = 0.0;
                inner.lerp_frame = cx.new_next_frame();
            }
        }
    }
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawGlassStageBlur {
    #[deref]
    draw_super: DrawQuad,
    #[live]
    tex_step: Vec2,
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawGlassStageBlit {
    #[deref]
    draw_super: DrawQuad,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricGlassStage {
    #[deref]
    view: View,
    #[live(false)]
    capture_enabled: bool,
    #[redraw]
    #[live]
    draw_aurora: DrawGlassStageAurora,
    #[redraw]
    #[live]
    draw_blur_h: DrawGlassStageBlur,
    #[redraw]
    #[live]
    draw_blur_v: DrawGlassStageBlur,
    #[redraw]
    #[live]
    draw_blit: DrawGlassStageBlit,
    #[rust]
    blur_v_pass: Option<Pass>,
    #[rust]
    blur_v_draw_list: Option<DrawList2d>,
    #[rust]
    blur_v_texture: Option<Texture>,
    #[rust]
    blur_h_pass: Option<Pass>,
    #[rust]
    blur_h_draw_list: Option<DrawList2d>,
    #[rust]
    blur_h_texture: Option<Texture>,
    #[rust]
    pass: Option<Pass>,
    #[rust]
    draw_list: Option<DrawList2d>,
    #[rust]
    color_texture: Option<Texture>,
    #[rust]
    area: Area,
    #[rust]
    cur_zones: [[f32; 3]; 4],
    #[rust]
    target_zones: [[f32; 3]; 4],
    #[rust]
    cur_has_zones: f32,
    #[rust]
    target_has_zones: f32,
    #[rust]
    zones_inited: bool,
    #[rust]
    lerp_frame: NextFrame,
    #[rust]
    last_time: f64,
    #[rust]
    stage_dirty_frames: u8,
    #[rust]
    last_parent_rect: Rect,
}

impl Widget for FerricGlassStage {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        if let Some(nf) = self.lerp_frame.is_event(event) {
            let dt = if self.last_time > 0.0 {
                (nf.time - self.last_time).clamp(0.004, 0.05) as f32
            } else {
                0.016
            };
            self.last_time = nf.time;
            let k = 1.0 - (-5.2 * dt).exp();
            let mut max_diff = (self.target_has_zones - self.cur_has_zones).abs();
            self.cur_has_zones += (self.target_has_zones - self.cur_has_zones) * k;
            for i in 0..4 {
                for c in 0..3 {
                    let d = self.target_zones[i][c] - self.cur_zones[i][c];
                    max_diff = max_diff.max(d.abs());
                    self.cur_zones[i][c] += d * k;
                }
            }
            if max_diff <= 0.0025 {
                self.cur_zones = self.target_zones;
                self.cur_has_zones = self.target_has_zones;
                self.last_time = 0.0;
            } else {
                self.lerp_frame = cx.new_next_frame();
            }
            self.draw_aurora.zone0 = vec4(
                self.cur_zones[0][0],
                self.cur_zones[0][1],
                self.cur_zones[0][2],
                1.0,
            );
            self.draw_aurora.zone1 = vec4(
                self.cur_zones[1][0],
                self.cur_zones[1][1],
                self.cur_zones[1][2],
                1.0,
            );
            self.draw_aurora.zone2 = vec4(
                self.cur_zones[2][0],
                self.cur_zones[2][1],
                self.cur_zones[2][2],
                1.0,
            );
            self.draw_aurora.zone3 = vec4(
                self.cur_zones[3][0],
                self.cur_zones[3][1],
                self.cur_zones[3][2],
                1.0,
            );
            self.draw_aurora.stage_flags.x = self.cur_has_zones;
            if self.capture_enabled {
                self.stage_dirty_frames = self.stage_dirty_frames.max(2);
                self.draw_aurora.redraw(cx);
                self.draw_blur_h.redraw(cx);
                self.draw_blur_v.redraw(cx);
                self.draw_blit.redraw(cx);
            }
        }
        if self.capture_enabled {
            match event {
                Event::MouseDown(e) if point_hits_glass_occluder(cx, e.abs) => return,
                Event::Scroll(e) if point_hits_glass_occluder(cx, e.abs) => return,
                Event::TouchUpdate(e)
                    if e.touches.iter().any(|t| {
                        matches!(
                            t.state,
                            makepad_draw::makepad_platform::event::TouchState::Start
                        ) && point_hits_glass_occluder(cx, t.abs)
                    }) =>
                {
                    return;
                }
                _ => {}
            }
        }
        self.view.handle_event(cx, event, scope);
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, scope: &mut Scope, walk: Walk) -> DrawStep {
        // Always clear glass occluders once per frame BEFORE any overlay FerricGlassPanel draws,
        // even when FerricGlassStage reuses its cached scene texture (prevents unbounded 60 Hz leak).
        LIQUID_GLASS_OCCLUDERS.with(|cell| cell.borrow_mut().clear());
        if !self.capture_enabled {
            LIQUID_GLASS_BACKDROP.with(|cell| *cell.borrow_mut() = None);
            return self.view.draw_walk(cx, scope, walk);
        }

        let native_dpi = cx.current_dpi_factor().max(1.0);
        // Half-resolution separable Gaussian blur: 50%+ lower GPU fill rate & VRAM, smoother blur
        let blur_dpi = (native_dpi * 0.50).clamp(0.45, 0.75);

        let had_all_textures = self.color_texture.is_some()
            && self.blur_h_texture.is_some()
            && self.blur_v_texture.is_some();

        // Allocate passes in exact parent->child ID order so Makepad executes:
        // stage_pass (sharp native DPI) -> blur_h_pass (11-tap H) -> blur_v_pass (11-tap V) -> window pass.
        let blur_v_pass = self.blur_v_pass.get_or_insert_with(|| Pass::new(cx));
        let blur_v_draw_list = self
            .blur_v_draw_list
            .get_or_insert_with(|| DrawList2d::new(cx));
        let blur_v_tex = self.blur_v_texture.get_or_insert_with(|| {
            let tex = Texture::new_with_format(
                cx,
                TextureFormat::RenderBGRAu8 {
                    size: TextureSize::Auto,
                    initial: true,
                },
            );
            blur_v_pass.set_color_texture(
                cx,
                &tex,
                PassClearColor::ClearWith(vec4(0.0, 0.0, 0.0, 0.0)),
            );
            tex
        });

        let blur_h_pass = self.blur_h_pass.get_or_insert_with(|| Pass::new(cx));
        let blur_h_draw_list = self
            .blur_h_draw_list
            .get_or_insert_with(|| DrawList2d::new(cx));
        let blur_h_tex = self.blur_h_texture.get_or_insert_with(|| {
            let tex = Texture::new_with_format(
                cx,
                TextureFormat::RenderBGRAu8 {
                    size: TextureSize::Auto,
                    initial: true,
                },
            );
            blur_h_pass.set_color_texture(
                cx,
                &tex,
                PassClearColor::ClearWith(vec4(0.0, 0.0, 0.0, 0.0)),
            );
            tex
        });

        let pass = self.pass.get_or_insert_with(|| Pass::new(cx));
        let draw_list = self.draw_list.get_or_insert_with(|| DrawList2d::new(cx));
        let color_tex = self.color_texture.get_or_insert_with(|| {
            let tex = Texture::new_with_format(
                cx,
                TextureFormat::RenderBGRAu8 {
                    size: TextureSize::Auto,
                    initial: true,
                },
            );
            pass.set_color_texture(
                cx,
                &tex,
                PassClearColor::ClearWith(vec4(0.0, 0.0, 0.0, 0.0)),
            );
            tex
        });

        // Skip redundant 3-pass full-window scene + Gaussian blur re-renders when only widgets
        // outside `FerricGlassStage` (e.g., 60 Hz `top_streak_flame` or `seasonal_overlay`) redrew.
        // Always evaluate `cx.will_redraw` unconditionally so `dirty_check_rect` stays synced.
        let walked_rect = cx.peek_walk_turtle(walk);
        let will_redraw = cx.will_redraw(draw_list, walk);
        let rect_changed = (walked_rect.pos.x - self.last_parent_rect.pos.x).abs() > 0.5
            || (walked_rect.pos.y - self.last_parent_rect.pos.y).abs() > 0.5
            || (walked_rect.size.x - self.last_parent_rect.size.x).abs() > 0.5
            || (walked_rect.size.y - self.last_parent_rect.size.y).abs() > 0.5;
        let need_stage_redraw = !had_all_textures
            || self.stage_dirty_frames > 0
            || self.last_parent_rect.size.x < 2.0
            || self.last_parent_rect.size.y < 2.0
            || rect_changed
            || will_redraw;

        let parent_rect = if need_stage_redraw {
            if self.stage_dirty_frames > 0 {
                self.stage_dirty_frames -= 1;
            }

            cx.make_child_pass(blur_v_pass);
            cx.begin_pass(blur_v_pass, Some(blur_dpi));

            cx.make_child_pass(blur_h_pass);
            cx.begin_pass(blur_h_pass, Some(blur_dpi));

            cx.make_child_pass(pass);
            cx.begin_pass(pass, Some(native_dpi));
            draw_list.begin_always(cx);
            cx.begin_turtle(walk, Layout::default());
            let stage_rect = cx.turtle().rect();
            if stage_rect.size.x >= 2.0 && stage_rect.size.y >= 2.0 {
                let full_h = (stage_rect.pos.y + stage_rect.size.y).max(1.0);
                self.draw_aurora.stage_flags.z =
                    (stage_rect.pos.y / full_h).clamp(0.0, 0.25) as f32;
                self.draw_aurora.bg_params1.w = 0.0;
                self.draw_aurora.draw_abs(cx, stage_rect);
            }
            // `stage_rect` inherits window-space turtle origin `(0, 36)` directly, so `GLOBAL_GLASS_BACKDROP`
            // at `(0, 0, win_w, win_h)` aligns 1:1 with every card/pill inside `pass` without any shift.
            while self.view.draw_walk(cx, scope, Walk::fill()).is_step() {}
            cx.end_turtle_with_area(&mut self.area);
            let pr = self.area.rect(cx);
            draw_list.end(cx);
            cx.end_pass(pass);

            // Pass H: separable horizontal Gaussian blur at half DPI
            blur_h_draw_list.begin_always(cx);
            if pr.size.x >= 2.0 && pr.size.y >= 2.0 {
                self.draw_blur_h.draw_vars.set_texture(0, color_tex);
                self.draw_blur_h.tex_step = vec2(1.10 / pr.size.x as f32, 0.0);
                self.draw_blur_h.draw_abs(cx, pr);
            }
            blur_h_draw_list.end(cx);
            cx.end_pass(blur_h_pass);

            // Pass V: separable vertical Gaussian blur -> buttery smooth 2D Gaussian texture
            blur_v_draw_list.begin_always(cx);
            if pr.size.x >= 2.0 && pr.size.y >= 2.0 {
                self.draw_blur_v.draw_vars.set_texture(0, blur_h_tex);
                self.draw_blur_v.tex_step = vec2(0.0, 1.10 / pr.size.y as f32);
                self.draw_blur_v.draw_abs(cx, pr);
            }
            blur_v_draw_list.end(cx);
            cx.end_pass(blur_v_pass);

            self.last_parent_rect = pr;
            pr
        } else {
            let _ = cx.walk_turtle(walk);
            self.last_parent_rect
        };

        if parent_rect.size.x >= 2.0 && parent_rect.size.y >= 2.0 {
            self.draw_blit.draw_vars.set_texture(0, color_tex);
            self.draw_blit.draw_abs(cx, parent_rect);
            self.area = self.draw_blit.area();
            cx.set_pass_area(pass, self.area);
            cx.set_pass_area(blur_h_pass, self.area);
            cx.set_pass_area(blur_v_pass, self.area);

            let tex_clone = blur_v_tex.clone();
            LIQUID_GLASS_BACKDROP.with(|cell| {
                *cell.borrow_mut() = Some((tex_clone.clone(), parent_rect));
            });
            // Switch global glass backdrop to the live blurred scene so floating controls inside
            // the bottom bar, toasts, and modals refract the actual content behind them (not the
            // dark bottom edge of the static wallpaper).
            makepad_draw::shader::draw_color::set_global_glass_backdrop(Some((
                tex_clone,
                vec2(parent_rect.pos.x as f32, parent_rect.pos.y as f32),
                vec2(parent_rect.size.x as f32, parent_rect.size.y as f32),
            )));
        } else {
            LIQUID_GLASS_BACKDROP.with(|cell| *cell.borrow_mut() = None);
        }
        DrawStep::done()
    }
}

impl FerricGlassStageRef {
    #[allow(clippy::too_many_arguments)]
    pub fn set_capture_state(
        &self,
        cx: &mut Cx,
        enabled: bool,
        accent: Vec4,
        tint: Vec4,
        _opacity: f32,
        light_mode: f32,
        adaptive_bg: bool,
    ) {
        if let Some(mut inner) = self.borrow_mut() {
            let was_enabled = inner.capture_enabled;
            inner.capture_enabled = enabled;
            inner.draw_aurora.accent_col = accent;
            inner.draw_aurora.tint_col = tint;
            inner.draw_aurora.stage_flags.y = if adaptive_bg { 1.0 } else { 0.0 };
            inner.draw_aurora.stage_flags.w = light_mode;
            inner.draw_aurora.bg_params1.w = 0.0;
            if !enabled && was_enabled {
                inner.draw_blur_h.draw_vars.empty_texture(0);
                inner.draw_blur_v.draw_vars.empty_texture(0);
                inner.draw_blit.draw_vars.empty_texture(0);
                // Keep Pass/DrawList2d handles allocated so monotonic PassId ordering
                // (Backdrop < Stage) is never inverted on Liquid Glass toggle; detach passes
                // and drop Texture handles so D3D11 RTV/SRVs are reclaimed cleanly.
                if let Some(p) = &inner.pass {
                    p.detach_and_clear_color_textures(cx);
                }
                if let Some(p) = &inner.blur_h_pass {
                    p.detach_and_clear_color_textures(cx);
                }
                if let Some(p) = &inner.blur_v_pass {
                    p.detach_and_clear_color_textures(cx);
                }
                inner.color_texture = None;
                inner.blur_h_texture = None;
                inner.blur_v_texture = None;
                LIQUID_GLASS_BACKDROP.with(|cell| *cell.borrow_mut() = None);
                makepad_draw::shader::draw_color::set_global_glass_backdrop(None);
                cx.textures.free_unused_textures();
            }
            inner.stage_dirty_frames = inner.stage_dirty_frames.max(2);
            inner.draw_aurora.redraw(cx);
            inner.draw_blur_h.redraw(cx);
            inner.draw_blur_v.redraw(cx);
            inner.draw_blit.redraw(cx);
            inner.view.redraw(cx);
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn set_custom_bg_texture(
        &self,
        cx: &mut Cx,
        tex: Option<(Texture, f32)>,
        dim: f32,
        blur: f32,
        scale: f32,
        offset_x: f32,
        offset_y: f32,
    ) {
        if let Some(mut inner) = self.borrow_mut() {
            let (has_tex, aspect) = if let Some((t, asp)) = tex {
                inner.draw_aurora.draw_vars.set_texture(0, &t);
                (1.0_f32, asp.clamp(0.25, 4.0))
            } else {
                inner.draw_aurora.draw_vars.empty_texture(0);
                (0.0_f32, 1.7777_f32)
            };
            inner.draw_aurora.bg_params0 =
                vec4(has_tex, aspect, dim.clamp(0.0, 0.85), blur.clamp(0.0, 1.0));
            inner.draw_aurora.bg_params1 = vec4(
                scale.clamp(0.5, 3.0),
                offset_x.clamp(-1.0, 1.0),
                offset_y.clamp(-1.0, 1.0),
                0.0,
            );
            if inner.capture_enabled {
                inner.stage_dirty_frames = inner.stage_dirty_frames.max(2);
                inner.draw_aurora.redraw(cx);
                inner.draw_blur_h.redraw(cx);
                inner.draw_blur_v.redraw(cx);
                inner.draw_blit.redraw(cx);
            }
        }
    }

    pub fn set_aurora_zones(&self, cx: &mut Cx, zones: Option<[[f32; 3]; 4]>) {
        if let Some(mut inner) = self.borrow_mut() {
            let (next_z, next_has) = match zones {
                Some(z) => (z, 1.0_f32),
                None => (inner.target_zones, 0.0_f32),
            };
            if !inner.zones_inited {
                inner.zones_inited = true;
                inner.cur_zones = next_z;
                inner.target_zones = next_z;
                inner.cur_has_zones = next_has;
                inner.target_has_zones = next_has;
                inner.draw_aurora.zone0 = vec4(next_z[0][0], next_z[0][1], next_z[0][2], 1.0);
                inner.draw_aurora.zone1 = vec4(next_z[1][0], next_z[1][1], next_z[1][2], 1.0);
                inner.draw_aurora.zone2 = vec4(next_z[2][0], next_z[2][1], next_z[2][2], 1.0);
                inner.draw_aurora.zone3 = vec4(next_z[3][0], next_z[3][1], next_z[3][2], 1.0);
                inner.draw_aurora.stage_flags.x = next_has;
                if inner.capture_enabled {
                    inner.stage_dirty_frames = inner.stage_dirty_frames.max(2);
                    inner.draw_aurora.redraw(cx);
                    inner.draw_blur_h.redraw(cx);
                    inner.draw_blur_v.redraw(cx);
                    inner.draw_blit.redraw(cx);
                }
                return;
            }
            let mut diff = (next_has - inner.target_has_zones).abs();
            for i in 0..4 {
                for c in 0..3 {
                    diff = diff.max((next_z[i][c] - inner.target_zones[i][c]).abs());
                }
            }
            if diff > 0.004 {
                inner.target_zones = next_z;
                inner.target_has_zones = next_has;
                inner.last_time = 0.0;
                inner.lerp_frame = cx.new_next_frame();
            }
        }
    }
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawLiquidGlass {
    #[deref]
    draw_super: DrawQuad,
    #[live(0.0_f32)]
    has_backdrop: f32,
    #[live]
    stage_pos: Vec2,
    #[live]
    stage_size: Vec2,
    #[live(24.0_f32)]
    radius: f32,
    #[live(16.0_f32)]
    bevel_width: f32,
    #[live(6.0_f32)]
    extrusion: f32,
    #[live(76.0_f32)]
    strength: f32,
    #[live(24.0_f32)]
    aberration: f32,
    #[live(0.0_f32)]
    is_pill: f32,
    #[live(0.30_f32)]
    tint_alpha: f32,
    #[live]
    tint_col: Vec4,
    #[live]
    accent_col: Vec4,
    #[live(0.0_f32)]
    light_mode: f32,
}

#[derive(Live, LiveHook, Widget)]
pub struct FerricGlassPanel {
    #[deref]
    view: View,
    #[live(false)]
    glass_on: bool,
    #[redraw]
    #[live]
    draw_glass: DrawLiquidGlass,
}

impl Widget for FerricGlassPanel {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        self.view.handle_event(cx, event, scope);
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, scope: &mut Scope, walk: Walk) -> DrawStep {
        if !self.glass_on {
            self.draw_glass.draw_vars.empty_texture(0);
            self.draw_glass.has_backdrop = 0.0;
            return self.view.draw_walk(cx, scope, walk);
        }
        let snap = LIQUID_GLASS_BACKDROP.with(|cell| cell.borrow().clone());
        if let Some((tex, stage_rect)) = snap {
            self.draw_glass.draw_vars.set_texture(0, &tex);
            self.draw_glass.has_backdrop = 1.0;
            self.draw_glass.stage_pos = stage_rect.pos.into();
            self.draw_glass.stage_size = stage_rect.size.into();
        } else {
            self.draw_glass.draw_vars.empty_texture(0);
            self.draw_glass.has_backdrop = 0.0;
        }
        self.draw_glass.begin(cx, walk, Layout::default());
        let inner_walk = Walk {
            width: walk.width,
            height: walk.height,
            ..Walk::default()
        };
        while self.view.draw_walk(cx, scope, inner_walk).is_step() {}
        self.draw_glass.end(cx);
        // Store the Area (not pre-alignment rect) so point_hits_glass_occluder resolves the final
        // post-align screen bounds of floating compact chrome (bottom player bar / toast).
        let glass_area = self.draw_glass.area();
        if glass_area != Area::Empty {
            LIQUID_GLASS_OCCLUDERS.with(|cell| cell.borrow_mut().push(glass_area));
        }
        DrawStep::done()
    }
}

impl FerricGlassPanelRef {
    pub fn set_glass_style(
        &self,
        cx: &mut Cx,
        enabled: bool,
        accent: Vec4,
        tint: Vec4,
        tint_alpha: f32,
        light_mode: f32,
    ) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.glass_on = enabled;
            if !enabled {
                inner.draw_glass.draw_vars.empty_texture(0);
                inner.draw_glass.has_backdrop = 0.0;
            }
            inner.draw_glass.accent_col = accent;
            inner.draw_glass.tint_col = tint;
            inner.draw_glass.tint_alpha = tint_alpha;
            inner.draw_glass.light_mode = light_mode;
            inner.draw_glass.redraw(cx);
            inner.view.redraw(cx);
        }
    }
}
