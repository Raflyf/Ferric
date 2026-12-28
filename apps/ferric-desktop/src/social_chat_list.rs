use ferric_providers::social::SocialMessageItem;
use makepad_widgets::*;
use std::rc::Rc;

live_design! {
    use link::theme::*;
    use link::shaders::*;
    use link::widgets::*;

    ChatBubbleRow = <View> {
        width: Fill,
        height: Fit,
        flow: Right,
        align: { x: 0.0 }
        padding: { left: 8, right: 18, top: 3, bottom: 3 }

        bubble_box = <View> {
            width: 220,
            height: Fit,
            flow: Down,
            spacing: 2,
            padding: { left: 12, right: 12, top: 7, bottom: 7 }
            show_bg: true,
            cursor: Hand,
            draw_bg: {
                instance hover: 0.0
                instance down: 0.0
                uniform is_mine: 0.0
                uniform selected: 0.0
                uniform acrylic_on: 0.0
                uniform accent_col: #E86A2C
                uniform surface_col: #171A24
                uniform border_col: #2A2E3E
                uniform tint_col: #0B0D14
                uniform light_mode: 0.0
                fn pixel(self) -> vec4 {
                    if (self.acrylic_on > 1.4) {
                        let peer_tint = mix(vec3(0.048, 0.060, 0.088), vec3(0.96, 0.96, 0.98), self.light_mode);
                        let mine_tint = mix(
                            mix(vec3(0.075, 0.092, 0.132), self.accent_col.xyz, 0.42),
                            mix(vec3(0.95, 0.97, 1.0), self.accent_col.xyz, 0.36),
                            self.light_mode
                        );
                        let tint = mix(peer_tint, mine_tint, self.is_mine);
                        let ta = mix(
                            mix(0.34 + 0.08 * self.hover, 0.46 + 0.08 * self.hover, self.light_mode),
                            mix(0.46 + 0.08 * self.hover, 0.44 + 0.08 * self.hover, self.light_mode),
                            self.is_mine
                        );
                        let glass = self.ferric_lg_refract(
                            14.0, 14.0, 5.2, 26.0, 4.2,
                            tint, ta, self.hover * 0.6 + self.selected * 1.0,
                            self.accent_col.xyz, max(self.is_mine * 0.50, self.selected * 0.65), self.light_mode
                        );
                        return mix(glass, vec4(glass.xyz * 0.86, glass.w), self.down * 0.22);
                    }
                    let sdf = Sdf2d::viewport(self.pos * self.rect_size);
                    let bw = self.rect_size.x - 1.0;
                    let bh = self.rect_size.y - 1.0;
                    // `box_all` doubles each radius internally; 7.0 -> 14px round corners, 2.0 -> 4px tail corner
                    let r_big = min(7.0, min(bw, bh) * 0.18);
                    let r_tail = min(2.0, r_big);
                    let r_br = mix(r_big, r_tail, self.is_mine);
                    let r_bl = mix(r_tail, r_big, self.is_mine);
                    sdf.box_all(0.5, 0.5, bw, bh, r_big, r_big, r_br, r_bl);

                    let ink = mix(vec3(1.0, 1.0, 1.0), vec3(0.05, 0.06, 0.10), self.light_mode);
                    let is_lg = smoothstep(1.4, 1.6, self.acrylic_on);
                    let is_acr = clamp(self.acrylic_on, 0.0, 1.0) * (1.0 - is_lg);
                    let peer_solid = mix(
                        vec4(clamp(self.surface_col.xyz + vec3(0.028 * self.hover), 0.0, 1.0), 0.96),
                        vec4(0.925 - 0.03 * self.hover, 0.900 - 0.03 * self.hover, 0.855 - 0.03 * self.hover, 0.96),
                        self.light_mode
                    );
                    let mine_solid_rgb = mix(
                        mix(self.surface_col.xyz, self.accent_col.xyz, 0.24 + 0.06 * self.hover),
                        mix(vec3(0.95, 0.93, 0.89), self.accent_col.xyz, 0.22 + 0.06 * self.hover),
                        self.light_mode
                    );
                    let mine_solid = vec4(mine_solid_rgb, 0.97);
                    let solid = mix(peer_solid, mine_solid, self.is_mine);

                    let peer_acr_rgb = mix(
                        clamp(self.tint_col.xyz * 0.92 + vec3(0.075, 0.082, 0.110), 0.0, 1.0),
                        vec3(0.97, 0.955, 0.925),
                        self.light_mode
                    );
                    let peer_acr = vec4(peer_acr_rgb, 0.66 + 0.10 * self.hover + 0.16 * self.light_mode);
                    let mine_acr_rgb = mix(
                        mix(self.tint_col.xyz * 0.55 + vec3(0.07, 0.06, 0.07), self.accent_col.xyz, 0.34),
                        mix(vec3(0.97, 0.95, 0.91), self.accent_col.xyz, 0.26),
                        self.light_mode
                    );
                    let mine_acr = vec4(mine_acr_rgb, 0.74 + 0.10 * self.hover + 0.12 * self.light_mode);
                    let acr = mix(peer_acr, mine_acr, self.is_mine);

                    let lg_top = 1.0 - smoothstep(0.0, 0.36, self.pos.y);
                    let lg_sheen = lg_top * lg_top * 0.18;
                    let peer_lg = vec4(
                        mix(clamp(vec3(0.055, 0.068, 0.098) + vec3(lg_sheen, lg_sheen, lg_sheen), 0.0, 1.0), vec3(1.0, 1.0, 1.0), self.light_mode),
                        mix(0.54 + 0.08 * self.hover, 0.58 + 0.14 * lg_top, self.light_mode)
                    );
                    let mine_lg = vec4(
                        mix(clamp(mix(vec3(0.075, 0.092, 0.132), self.accent_col.xyz, 0.42) + vec3(lg_sheen, lg_sheen, lg_sheen), 0.0, 1.0), mix(vec3(0.96, 0.98, 1.0), self.accent_col.xyz, 0.42), self.light_mode),
                        mix(0.62 + 0.08 * self.hover, 0.48 + 0.12 * lg_top, self.light_mode)
                    );
                    let lg = mix(peer_lg, mine_lg, self.is_mine);

                    let bg = mix(mix(solid, acr, is_acr), lg, is_lg);
                    let pressed = mix(bg, vec4(ink, 0.20), self.down * 0.16);
                    sdf.fill_keep(pressed);

                    let rim_dir = normalize(self.pos - vec2(0.5, 0.5) + vec2(0.0001, 0.0));
                    let diag = abs(dot(rim_dir, vec2(0.7071068, 0.7071068)));
                    let lg_b = mix(
                        vec4(1.0, 1.0, 1.0, 0.16 + 0.28 * diag * diag * diag),
                        vec4(mix(vec3(1.0, 1.0, 1.0), self.accent_col.xyz, 0.65), 0.42 + 0.30 * diag * diag),
                        self.is_mine
                    );
                    let base_b = mix(
                        mix(
                            mix(self.border_col, vec4(ink, 0.16 + 0.08 * self.light_mode), is_acr),
                            vec4(self.accent_col.xyz, 0.52),
                            self.is_mine
                        ),
                        lg_b,
                        is_lg
                    );
                    let sel_b = vec4(self.accent_col.xyz, 0.95);
                    sdf.stroke(mix(base_b, sel_b, self.selected), 1.0 + 0.6 * self.selected);
                    return sdf.result;
                }
            }
            animator: {
                hover = {
                    default: off,
                    off = { from: { all: Forward { duration: 0.14 } } apply: { draw_bg: { down: 0.0, hover: 0.0 } } }
                    on = { from: { all: Forward { duration: 0.09 } } apply: { draw_bg: { down: 0.0, hover: 1.0 } } }
                }
                down = {
                    default: off,
                    off = { from: { all: Forward { duration: 0.10 } } apply: { draw_bg: { down: 0.0 } } }
                    on = { from: { all: Forward { duration: 0.05 } } apply: { draw_bg: { down: 1.0 } } }
                }
            }

            sender_lbl = <Label> {
                width: Fill,
                height: Fit,
                padding: 0,
                align: { x: 0.0 }
                draw_text: {
                    color: #A0A4B4,
                    text_style: <THEME_FONT_BOLD> { font_size: 8.1, line_spacing: 1.2 }
                }
                text: ""
            }

            body_wrap = <View> {
                visible: true,
                width: Fill,
                height: Fit,
                body_lbl = <Label> {
                    width: Fill,
                    height: Fit,
                    padding: 0,
                    align: { x: 0.0 }
                    draw_text: {
                        color: #F4F4F7,
                        text_style: <THEME_FONT_REGULAR> { font_size: 9.2, line_spacing: 1.36 }
                    }
                    text: ""
                }
            }

            attach_wrap = <View> {
                visible: false,
                width: Fill,
                height: Fit,
                padding: { top: 2 }
                attach_lbl = <Label> {
                    width: Fill,
                    height: Fit,
                    padding: 0,
                    align: { x: 0.0 }
                    draw_text: {
                        color: #F6B98D,
                        text_style: <THEME_FONT_BOLD> { font_size: 8.6, line_spacing: 1.30 }
                    }
                    text: ""
                }
            }

            meta_wrap = <View> {
                visible: false,
                width: Fill,
                height: Fit,
                padding: { top: 2 }
                meta_lbl = <Label> {
                    width: Fill,
                    height: Fit,
                    padding: 0,
                    align: { x: 0.0 }
                    draw_text: {
                        color: #9A9CA8,
                        text_style: <THEME_FONT_REGULAR> { font_size: 7.9, line_spacing: 1.22 }
                    }
                    text: ""
                }
            }
        }
    }

    ChatEmptyRow = <View> {
        width: Fill,
        height: Fit,
        padding: { left: 10, right: 10, top: 28, bottom: 20 }
        empty_lbl = <Label> {
            width: Fill,
            draw_text: {
                color: #9A9CA8,
                text_style: <THEME_FONT_REGULAR> { font_size: 9.1, line_spacing: 1.46 }
            }
            text: "Pick a chat or create a group on the left. Click any bubble to react, edit/delete your own message, or play attached songs and playlists."
        }
    }

    pub SocialChatList = {{SocialChatList}} {
        width: Fill,
        height: Fill,
        list = <PortalList> {
            width: Fill,
            height: Fill,
            flow: Down,
            auto_tail: true,
            grab_key_focus: false,
            scroll_bar: { smoothing: 0.18 }
            Bubble = <ChatBubbleRow> {}
            Empty = <ChatEmptyRow> {}
        }
    }
}

#[derive(Clone, Debug, DefaultNone)]
pub enum SocialChatListAction {
    None,
    SelectMessage(i64),
}

#[derive(Clone)]
pub struct SocialChatTheme {
    pub accent: Vec4,
    pub acrylic_on: f32,
    pub light_mode: f32,
    pub surface_col: Vec4,
    pub border_col: Vec4,
    pub tint_col: Vec4,
    pub text_primary: Vec4,
    pub text_muted: Vec4,
}

impl Default for SocialChatTheme {
    fn default() -> Self {
        Self {
            accent: vec4(0.910, 0.416, 0.173, 1.0),
            acrylic_on: 0.0,
            light_mode: 0.0,
            surface_col: vec4(0.09, 0.10, 0.14, 1.0),
            border_col: vec4(0.16, 0.18, 0.24, 1.0),
            tint_col: vec4(0.04, 0.05, 0.08, 1.0),
            text_primary: vec4(0.957, 0.957, 0.969, 1.0),
            text_muted: vec4(0.604, 0.612, 0.659, 1.0),
        }
    }
}

#[derive(Live, LiveHook, Widget)]
pub struct SocialChatList {
    #[deref]
    view: View,
    #[rust]
    messages: Rc<Vec<SocialMessageItem>>,
    #[rust]
    selected_msg_id: Option<i64>,
    #[rust]
    has_active_thread: bool,
    #[rust]
    theme: SocialChatTheme,
    #[rust]
    drawn_item_ids: Vec<(usize, i64)>,
    #[rust]
    pending_reset_scroll: bool,
    #[rust]
    pending_tail_new: bool,
    #[rust]
    last_thread_key: String,
    #[rust]
    last_msg_id: Option<i64>,
}

impl SocialChatListRef {
    pub fn set_data(
        &self,
        cx: &mut Cx,
        thread_key: &str,
        messages: Vec<SocialMessageItem>,
        selected_msg_id: Option<i64>,
        has_active_thread: bool,
    ) {
        if let Some(mut inner) = self.borrow_mut() {
            let thread_changed = inner.last_thread_key != thread_key;
            let was_empty = inner.messages.is_empty();
            let newest_id = messages.last().map(|m| m.id);
            if thread_changed || (was_empty && !messages.is_empty()) {
                inner.pending_reset_scroll = true;
                inner.pending_tail_new = false;
            } else if newest_id.is_some() && newest_id != inner.last_msg_id {
                inner.pending_tail_new = true;
            }
            inner.last_thread_key.clear();
            inner.last_thread_key.push_str(thread_key);
            inner.last_msg_id = newest_id;
            inner.messages = Rc::new(messages);
            inner.selected_msg_id = selected_msg_id;
            inner.has_active_thread = has_active_thread;
            inner.view.redraw(cx);
        }
    }

    pub fn set_theme(&self, cx: &mut Cx, theme: SocialChatTheme) {
        if let Some(mut inner) = self.borrow_mut() {
            inner.theme = theme;
            inner.view.redraw(cx);
        }
    }

    pub fn selected_message(&self, actions: &Actions) -> Option<i64> {
        match actions.find_widget_action(self.widget_uid()).cast() {
            SocialChatListAction::SelectMessage(id) => Some(id),
            _ => None,
        }
    }
}

fn reaction_short_label(key: &str) -> &'static str {
    match key {
        "love" => "Love",
        "fire" => "Fire",
        "vibe" => "Vibe",
        "wow" => "Wow",
        "cry" => "Sad",
        "replay" => "Replay",
        _ => "React",
    }
}

fn format_chat_parts(m: &SocialMessageItem) -> (String, String, String, String) {
    let sender = if m.is_mine {
        "You".to_string()
    } else {
        format!("@{}", m.sender_handle)
    };
    let body = m.body.trim().to_string();

    let mut attaches = Vec::new();
    if let Some(t) = m.track_title.as_deref().filter(|s| !s.is_empty()) {
        let artist = m.track_artist.as_deref().unwrap_or("");
        if artist.is_empty() {
            attaches.push(format!("Song Drop · {t}"));
        } else {
            attaches.push(format!("Song Drop · {t} — {artist}"));
        }
    }
    if let Some(pl) = m.playlist_title.as_deref().filter(|s| !s.is_empty()) {
        attaches.push(format!("Playlist · {pl}"));
    }
    if m.blend_friend_handle
        .as_deref()
        .is_some_and(|s| !s.is_empty())
    {
        attaches.push(format!("Ferric Blend · {}% match", m.blend_score));
    }
    if let Some(c) = m.jam_room_code.as_deref().filter(|s| s.len() == 6) {
        attaches.push(format!("Jam Invite · Code {c}"));
    }
    let attach = attaches.join("\n");

    let mut meta_parts: Vec<String> = Vec::new();
    let rx: Vec<String> = m
        .reactions
        .iter()
        .map(|r| format!("{} {}", reaction_short_label(&r.key), r.count))
        .collect();
    if !rx.is_empty() {
        meta_parts.push(rx.join("  ·  "));
    }
    let meta = meta_parts.join("  ·  ");

    (sender, body, attach, meta)
}

fn estimate_bubble_width(
    sender: &str,
    body: &str,
    attach: &str,
    meta: &str,
    viewport_w: f64,
) -> f64 {
    let max_w = (viewport_w * 0.66).clamp(210.0, 440.0);
    let max_chars = sender
        .lines()
        .chain(body.lines())
        .chain(attach.lines())
        .chain(meta.lines())
        .map(|l| l.chars().count())
        .max()
        .unwrap_or(4);
    let est = (max_chars as f64) * 8.2 + 38.0;
    est.clamp(116.0, max_w)
}

impl Widget for SocialChatList {
    fn handle_event(&mut self, cx: &mut Cx, event: &Event, scope: &mut Scope) {
        let uid = self.widget_uid();
        let actions = cx.capture_actions(|cx| self.view.handle_event(cx, event, scope));
        let portal = self.view.portal_list(id!(list));
        for &(item_id, msg_id) in &self.drawn_item_ids {
            let Some((_, item)) = portal.get_item(item_id) else {
                continue;
            };
            if let Some(fe) = item.view(id!(bubble_box)).finger_up(&actions)
                && fe.is_over
                && (fe.abs - fe.abs_start).length() < 14.0
            {
                cx.widget_action(
                    uid,
                    &scope.path,
                    SocialChatListAction::SelectMessage(msg_id),
                );
                break;
            }
        }
    }

    fn draw_walk(&mut self, cx: &mut Cx2d, scope: &mut Scope, walk: Walk) -> DrawStep {
        let messages = Rc::clone(&self.messages);
        let selected_msg_id = self.selected_msg_id;
        let has_active_thread = self.has_active_thread;
        let theme = self.theme.clone();
        let count = messages.len();
        let viewport_w = {
            let w = self.view.area().rect(cx).size.x;
            if w > 120.0 { w } else { 540.0 }
        };

        while let Some(item) = self.view.draw_walk(cx, scope, walk).step() {
            let portal_ref = item.as_portal_list();
            if count == 0 {
                self.pending_reset_scroll = false;
                self.pending_tail_new = false;
                self.drawn_item_ids.clear();
                portal_ref.set_first_id_and_scroll(0, 0.0);
                portal_ref.set_tail_range(false);
                if let Some(mut list) = portal_ref.borrow_mut() {
                    list.set_item_range(cx, 0, 1);
                    while let Some(item_id) = list.next_visible_item(cx) {
                        if item_id == 0 {
                            let empty = list.item(cx, 0, live_id!(Empty));
                            let msg_txt = if has_active_thread {
                                "No messages yet — say hi, drop a song, or share a playlist below."
                            } else {
                                "Pick a chat or create a group on the left. Click any bubble to react, edit/delete your own message, or play attached songs and playlists."
                            };
                            empty.label(id!(empty_lbl)).set_text(cx, msg_txt);
                            empty
                                .label(id!(empty_lbl))
                                .apply_over(cx, live! { draw_text: { color: (theme.text_muted) } });
                            empty.draw_all(cx, scope);
                        }
                    }
                }
            } else {
                self.drawn_item_ids.clear();
                let newest_mine = messages.last().is_some_and(|m| m.is_mine);
                let needs_snap = self.pending_reset_scroll
                    || portal_ref.first_id() >= count
                    || (self.pending_tail_new
                        && (!portal_ref.further_items_bellow_exist() || newest_mine));
                self.pending_reset_scroll = false;
                self.pending_tail_new = false;
                if needs_snap {
                    portal_ref.set_first_id_and_scroll(count - 1, 0.0);
                    portal_ref.set_tail_range(true);
                }
                if let Some(mut list) = portal_ref.borrow_mut() {
                    list.set_item_range(cx, 0, count);
                    while let Some(item_id) = list.next_visible_item(cx) {
                        let Some(m) = messages.get(item_id) else {
                            continue;
                        };
                        self.drawn_item_ids.push((item_id, m.id));
                        let row = list.item(cx, item_id, live_id!(Bubble));
                        let is_sel = selected_msg_id == Some(m.id);
                        let (sender, body, attach, meta) = format_chat_parts(m);
                        let bubble_w =
                            estimate_bubble_width(&sender, &body, &attach, &meta, viewport_w);
                        let align_x = if m.is_mine { 1.0_f64 } else { 0.0_f64 };
                        let sender_col = if m.is_mine {
                            vec4(
                                theme.text_primary.x * 0.85 + theme.accent.x * 0.15,
                                theme.text_primary.y * 0.85 + theme.accent.y * 0.15,
                                theme.text_primary.z * 0.85 + theme.accent.z * 0.15,
                                0.86,
                            )
                        } else {
                            theme.text_muted
                        };

                        row.apply_over(
                            cx,
                            live! {
                                align: { x: (align_x) }
                            },
                        );

                        let bbox = row.view(id!(bubble_box));
                        bbox.apply_over(
                            cx,
                            live! {
                                width: (bubble_w),
                                draw_bg: {
                                    is_mine: (if m.is_mine { 1.0 } else { 0.0 }),
                                    selected: (if is_sel { 1.0 } else { 0.0 }),
                                    acrylic_on: (theme.acrylic_on),
                                    accent_col: (theme.accent),
                                    surface_col: (theme.surface_col),
                                    border_col: (theme.border_col),
                                    tint_col: (theme.tint_col),
                                    light_mode: (theme.light_mode)
                                }
                            },
                        );

                        let s_lbl = bbox.label(id!(sender_lbl));
                        s_lbl.set_text(cx, &sender);
                        s_lbl.apply_over(
                            cx,
                            live! {
                                align: { x: (align_x) }
                                draw_text: { color: (sender_col) }
                            },
                        );

                        bbox.view(id!(body_wrap)).set_visible(cx, !body.is_empty());
                        let b_lbl = bbox.label(id!(body_lbl));
                        b_lbl.set_text(cx, &body);
                        if !body.is_empty() {
                            b_lbl.apply_over(
                                cx,
                                live! {
                                    align: { x: (align_x) }
                                    draw_text: { color: (theme.text_primary) }
                                },
                            );
                        }

                        bbox.view(id!(attach_wrap))
                            .set_visible(cx, !attach.is_empty());
                        let a_lbl = bbox.label(id!(attach_lbl));
                        a_lbl.set_text(cx, &attach);
                        if !attach.is_empty() {
                            a_lbl.apply_over(
                                cx,
                                live! {
                                    align: { x: (align_x) }
                                    draw_text: { color: (theme.accent) }
                                },
                            );
                        }

                        bbox.view(id!(meta_wrap)).set_visible(cx, !meta.is_empty());
                        let m_lbl = bbox.label(id!(meta_lbl));
                        m_lbl.set_text(cx, &meta);
                        if !meta.is_empty() {
                            m_lbl.apply_over(
                                cx,
                                live! {
                                    align: { x: (align_x) }
                                    draw_text: { color: (theme.text_muted) }
                                },
                            );
                        }

                        row.draw_all(cx, scope);
                    }
                }
            }
        }
        DrawStep::done()
    }
}
