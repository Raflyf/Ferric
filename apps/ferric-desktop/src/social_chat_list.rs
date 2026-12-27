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
        padding: { left: 2, right: 6, top: 3, bottom: 3 }

        lpad = <View> {
            visible: false,
            width: 112,
            height: 1
        }

        bubble_btn = <Button> {
            width: Fill,
            height: Fit,
            padding: { left: 13, right: 13, top: 9, bottom: 9 }
            align: { x: 0.0, y: 0.5 }
            draw_text: {
                color: #F4F4F7,
                color_hover: #FFFFFF,
                color_focus: #FFFFFF,
                color_down: #FFFFFF,
                wrap: Word,
                text_style: <THEME_FONT_REGULAR> { font_size: 9.0, line_spacing: 1.38 }
            }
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
                    let sdf = Sdf2d::viewport(self.pos * self.rect_size);
                    let bw = self.rect_size.x - 1.0;
                    let bh = self.rect_size.y - 1.0;
                    let br = min(13.0, min(bw, bh) * 0.34);
                    sdf.box(0.5, 0.5, bw, bh, br);

                    let ink = mix(vec3(1.0, 1.0, 1.0), vec3(0.05, 0.06, 0.10), self.light_mode);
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
                    let peer_acr = vec4(peer_acr_rgb, 0.62 + 0.10 * self.hover + 0.18 * self.light_mode);
                    let mine_acr_rgb = mix(
                        mix(self.tint_col.xyz * 0.55 + vec3(0.07, 0.06, 0.07), self.accent_col.xyz, 0.34),
                        mix(vec3(0.97, 0.95, 0.91), self.accent_col.xyz, 0.26),
                        self.light_mode
                    );
                    let mine_acr = vec4(mine_acr_rgb, 0.72 + 0.10 * self.hover + 0.14 * self.light_mode);
                    let acr = mix(peer_acr, mine_acr, self.is_mine);

                    let bg = mix(solid, acr, self.acrylic_on);
                    let pressed = mix(bg, vec4(ink, 0.20), self.down * 0.16);
                    sdf.fill_keep(pressed);

                    let base_b = mix(
                        mix(self.border_col, vec4(ink, 0.16 + 0.08 * self.light_mode), self.acrylic_on),
                        vec4(self.accent_col.xyz, 0.52),
                        self.is_mine
                    );
                    let sel_b = vec4(self.accent_col.xyz, 0.95);
                    sdf.stroke(mix(base_b, sel_b, self.selected), 1.0 + 0.6 * self.selected);
                    return sdf.result;
                }
            }
            animator: {
                hover = {
                    default: off,
                    off = { from: { all: Forward { duration: 0.16 } } apply: { draw_bg: { down: 0.0, hover: 0.0 } } }
                    on = { from: { all: Forward { duration: 0.10 } } apply: { draw_bg: { down: 0.0, hover: 1.0 } } }
                    down = { from: { all: Forward { duration: 0.06 } } apply: { draw_bg: { down: 1.0, hover: 1.0 } } }
                }
            }
            text: ""
        }

        rpad = <View> {
            visible: false,
            width: 112,
            height: 1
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
                wrap: Word,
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
    pending_scroll_to_end: bool,
    #[rust]
    last_thread_key: String,
    #[rust]
    last_count: usize,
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
            let grew = messages.len() > inner.last_count;
            if thread_changed || grew {
                inner.pending_scroll_to_end = true;
            }
            inner.last_thread_key.clear();
            inner.last_thread_key.push_str(thread_key);
            inner.last_count = messages.len();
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

fn format_chat_bubble_text(m: &SocialMessageItem) -> String {
    let who = if m.is_mine {
        "You".to_string()
    } else {
        format!("@{}", m.sender_handle)
    };
    let mut lines = Vec::with_capacity(4);
    lines.push(who);
    if !m.body.trim().is_empty() {
        lines.push(m.body.trim().to_string());
    }
    if let Some(t) = m.track_title.as_deref().filter(|s| !s.is_empty()) {
        let artist = m.track_artist.as_deref().unwrap_or("");
        if artist.is_empty() {
            lines.push(format!("Song Drop · {t}"));
        } else {
            lines.push(format!("Song Drop · {t} — {artist}"));
        }
    }
    if let Some(pl) = m.playlist_title.as_deref().filter(|s| !s.is_empty()) {
        lines.push(format!("Playlist · {pl}"));
    }
    if m.blend_friend_handle
        .as_deref()
        .is_some_and(|s| !s.is_empty())
    {
        lines.push(format!("Ferric Blend · {}% match", m.blend_score));
    }
    if let Some(c) = m.jam_room_code.as_deref().filter(|s| s.len() == 6) {
        lines.push(format!("Jam Invite · Code {c}"));
    }
    let rx: Vec<String> = m
        .reactions
        .iter()
        .map(|r| format!("{} {}", reaction_short_label(&r.key), r.count))
        .collect();
    if !rx.is_empty() {
        lines.push(rx.join("  ·  "));
    }
    lines.join("\n")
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
            if item.button(id!(bubble_btn)).clicked(&actions) {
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

        while let Some(item) = self.view.draw_walk(cx, scope, walk).step() {
            if let Some(mut list) = item.as_portal_list().borrow_mut() {
                if count == 0 {
                    self.pending_scroll_to_end = false;
                    self.drawn_item_ids.clear();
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
                } else {
                    self.drawn_item_ids.clear();
                    list.set_item_range(cx, 0, count);
                    if self.pending_scroll_to_end {
                        self.pending_scroll_to_end = false;
                        list.smooth_scroll_to_end(cx, 120.0, Some(20));
                    }
                    while let Some(item_id) = list.next_visible_item(cx) {
                        let Some(m) = messages.get(item_id) else {
                            continue;
                        };
                        self.drawn_item_ids.push((item_id, m.id));
                        let row = list.item(cx, item_id, live_id!(Bubble));
                        let is_sel = selected_msg_id == Some(m.id);
                        row.view(id!(lpad)).set_visible(cx, m.is_mine);
                        row.view(id!(rpad)).set_visible(cx, !m.is_mine);
                        let btn = row.button(id!(bubble_btn));
                        btn.set_text(cx, &format_chat_bubble_text(m));
                        btn.apply_over(
                            cx,
                            live! {
                                draw_text: {
                                    color: (theme.text_primary),
                                    color_hover: (theme.text_primary),
                                    color_focus: (theme.text_primary),
                                    color_down: (theme.text_primary)
                                }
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
                        row.draw_all(cx, scope);
                    }
                }
            }
        }
        DrawStep::done()
    }
}
