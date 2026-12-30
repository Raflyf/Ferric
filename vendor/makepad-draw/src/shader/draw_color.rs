use {
    crate::{
        makepad_platform::*,
        shader::draw_quad::DrawQuad
    },
};

pub use crate::shader::draw_quad::set_global_glass_backdrop;

live_design!{
    DrawColor= {{DrawColor}} {
        texture lg_backdrop: texture2d

        fn lg_sd_rrect_in(self, p: vec2, hs: vec2, r: float) -> float {
            let cr = clamp(r, 0.0, min(hs.x, hs.y));
            let q = abs(p) - hs + vec2(cr, cr);
            return -(length(max(q, vec2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - cr);
        }

        fn lg_bevel_h(self, p: vec2, hs: vec2, r: float, bw: float, extr: float) -> float {
            let d = self.lg_sd_rrect_in(p, hs, r);
            let t = clamp(d / max(bw, 1.0), 0.0, 1.0);
            let q = 1.0 - t;
            let m = q * q * (2.0 - q);
            return extr * sqrt(max(1.0 - m * m, 0.0));
        }

        fn lg_sample_bg(self, uv: vec2) -> vec3 {
            let c_uv = clamp(uv, vec2(0.002, 0.002), vec2(0.998, 0.998));
            let s = sample2d_rt(self.lg_backdrop, c_uv);
            return s.xyz / max(s.w, 0.001);
        }

        // Unified iOS 26 / Android Home Pill C3-continuous Snell optical Liquid Glass refraction
        // shared by every View card, pill, row, search box, and Social pane.
        fn ferric_lg_refract_interactive(
            self,
            radius_px: float,
            bevel_px: float,
            extr_px: float,
            strength_px: float,
            ab_px: float,
            tint_rgb: vec3,
            tint_a: float,
            rim_boost: float,
            accent_rgb: vec3,
            accent_mix: float,
            light_mode: float,
            hover_amt: float,
            down_amt: float
        ) -> vec4 {
            let hov = clamp(hover_amt, 0.0, 1.0);
            let dn = clamp(down_amt, 0.0, 1.0);
            let sz = max(self.rect_size, vec2(2.0, 2.0));
            let hs = sz * 0.5;
            let inset_px = dn * 1.35;
            let hs_eff = max(hs - vec2(inset_px, inset_px), vec2(2.0, 2.0));
            let p = self.pos * sz;
            let c = p - hs;
            let rad = min(radius_px, min(hs_eff.x, hs_eff.y));
            let d = self.lg_sd_rrect_in(c, hs_eff, rad);
            let mask = smoothstep(-0.85, 0.85, d);
            if (mask <= 0.001) {
                return vec4(0.0, 0.0, 0.0, 0.0);
            }

            let bw = clamp(bevel_px, 6.0, min(hs_eff.x, hs_eff.y) * 0.64);
            let extr = clamp(extr_px, 2.5, 14.0);
            let lg_has = step(0.5, self.lg_stage_rect.z);
            let inv_stage = vec2(1.0 / max(self.lg_stage_rect.z, 1.0), 1.0 / max(self.lg_stage_rect.w, 1.0));
            let uv0 = (self.rect_pos + p - self.lg_stage_rect.xy) * inv_stage;

            // Smooth C-infinity isotropic convex liquid dome magnification across the ENTIRE surface
            // matching Android achromatic crystal Liquid Glass (zero flat center, zero rainbow split).
            let ref_rad = max(min(hs_eff.x, hs_eff.y), 12.0);
            let u_dom = c / (ref_rad * 1.40);
            let dome_px = -(u_dom / (1.0 + 0.42 * dot(u_dom, u_dom))) * min(ref_rad * 0.24, 14.0);

            let eps = 2.0;
            let hL = self.lg_bevel_h(c - vec2(eps, 0.0), hs_eff, rad, bw, extr);
            let hR = self.lg_bevel_h(c + vec2(eps, 0.0), hs_eff, rad, bw, extr);
            let hD = self.lg_bevel_h(c - vec2(0.0, eps), hs_eff, rad, bw, extr);
            let hU = self.lg_bevel_h(c + vec2(0.0, eps), hs_eff, rad, bw, extr);
            let n = normalize(vec3(hL - hR, hD - hU, 2.0 * eps));

            let eta = 0.6666667;
            let cosi = clamp(n.z, 0.0, 1.0);
            let k = max(1.0 - eta * eta * (1.0 - cosi * cosi), 0.0);
            let ref_xy = -n.xy * (eta * cosi + sqrt(k));
            let ref_uv = uv0 + (dome_px + ref_xy * strength_px) * inv_stage;
            let _unused_ab = ab_px * 0.0;

            let mut col = tint_rgb;
            if (lg_has > 0.5) {
                let raw = self.lg_sample_bg(ref_uv);
                let luma = dot(raw, vec3(0.299, 0.587, 0.114));
                let vib = clamp(mix(vec3(luma, luma, luma), raw, 1.18), 0.0, 1.0);
                let bright_guard = smoothstep(0.42, 0.80, luma) * 0.30 * (1.0 - light_mode);
                col = mix(vib, tint_rgb, clamp(tint_a + bright_guard, 0.0, 0.82));
            }

            let top_sheen = pow(1.0 - smoothstep(0.0, 0.20, self.pos.y), 2.0) * (mix(0.09, 0.16, light_mode) + hov * 0.09);
            let bot_bounce = smoothstep(0.80, 1.0, self.pos.y) * mix(0.04, 0.06, light_mode);
            let slope = 1.0 - cosi;
            col = col + vec3(1.0, 1.0, 1.0) * (top_sheen + bot_bounce + slope * 0.15 + _unused_ab);

            // Tactile glass illumination on hover & press (bright lift in dark mode, crisp depth in light mode)
            let dark_col = clamp(
                col + (vec3(0.12, 0.14, 0.18) + accent_rgb * 0.04) * hov
                    + mix(vec3(0.16, 0.19, 0.24), accent_rgb * 0.44, 0.36) * dn,
                0.0,
                1.0
            );
            let light_hov = mix(col, col * 0.84 + accent_rgb * 0.04, hov * 0.72);
            let light_col = clamp(mix(light_hov, light_hov * 0.78 + accent_rgb * 0.12, dn * 0.76), 0.0, 1.0);
            col = mix(dark_col, light_col, light_mode);

            let rim_width = 1.45 + hov * 0.35 + dn * 0.45;
            let rim_band = 1.0 - smoothstep(0.0, rim_width, d);
            let dir = normalize(c + vec2(0.0001, 0.0));
            let diag = abs(dot(dir, vec2(0.7071068, 0.7071068)));
            let diag_pow = diag * diag * diag;
            let rim_ink = mix(vec3(1.0, 1.0, 1.0), accent_rgb, clamp(accent_mix + dn * 0.30, 0.0, 0.75));
            let base_rim_a = rim_band * clamp(0.18 + 0.58 * diag_pow + 0.20 * rim_boost, 0.0, 0.96);
            let active_rim_a = rim_band * clamp(0.18 + 0.58 * diag_pow + 0.20 * rim_boost + 0.34 * hov + 0.44 * dn, 0.0, 0.98);
            let dark_rimmed = clamp(col + rim_ink * active_rim_a, 0.0, 1.0);
            let light_base = clamp(col + rim_ink * base_rim_a, 0.0, 1.0);
            let light_act = clamp(
                mix(light_base, mix(vec3(0.10, 0.14, 0.22), accent_rgb, 0.46), rim_band * clamp(hov * 0.38 + dn * 0.62, 0.0, 0.76)),
                0.0,
                1.0
            );
            col = mix(dark_rimmed, mix(light_base, light_act, clamp(hov + dn, 0.0, 1.0)), light_mode);

            let a = mask * mix(clamp(tint_a + 0.22, 0.35, 0.92), 1.0, lg_has);
            return vec4(col * a, a);
        }

        fn ferric_lg_refract(
            self,
            radius_px: float,
            bevel_px: float,
            extr_px: float,
            strength_px: float,
            ab_px: float,
            tint_rgb: vec3,
            tint_a: float,
            rim_boost: float,
            accent_rgb: vec3,
            accent_mix: float,
            light_mode: float
        ) -> vec4 {
            return self.ferric_lg_refract_interactive(
                radius_px, bevel_px, extr_px, strength_px, ab_px,
                tint_rgb, tint_a, rim_boost, accent_rgb, accent_mix, light_mode,
                0.0, 0.0
            );
        }

        fn pixel(self) -> vec4 {
            return vec4(self.color.rgb*self.color.a, self.color.a);
        }
    }
}

#[derive(Live, LiveHook, LiveRegister)]
#[repr(C)]
pub struct DrawColor {
    #[deref] pub draw_super: DrawQuad,
    #[live] pub color: Vec4,
}
