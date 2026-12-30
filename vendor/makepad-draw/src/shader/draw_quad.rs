use {
    std::cell::RefCell,
    crate::{
        makepad_platform::*,
        draw_list_2d::ManyInstances,
        geometry::GeometryQuad2D,
        cx_2d::Cx2d,
        turtle::{Walk, Layout}
    },
};

thread_local! {
    static GLOBAL_GLASS_BACKDROP: RefCell<Option<(Texture, Vec2, Vec2)>> = const { RefCell::new(None) };
    static GLOBAL_GLASS_GEN: std::cell::Cell<u64> = const { std::cell::Cell::new(1) };
}

pub fn set_global_glass_backdrop(state: Option<(Texture, Vec2, Vec2)>) {
    GLOBAL_GLASS_BACKDROP.with(|cell| {
        let mut guard = cell.borrow_mut();
        let changed = match (&*guard, &state) {
            (None, None) => false,
            (Some((a, ap, asz)), Some((b, bp, bsz))) => {
                a.texture_id() != b.texture_id() || *ap != *bp || *asz != *bsz
            }
            _ => true,
        };
        if changed {
            *guard = state;
            GLOBAL_GLASS_GEN.with(|g| g.set(g.get().wrapping_add(1).max(1)));
        }
    });
}

live_design!{
    use link::shaders::*;
    pub DrawQuad = {{DrawQuad}} {
        varying pos: vec2
        varying world: vec4,
        fn clip_and_transform_vertex(self, rect_pos:vec2, rect_size:vec2) -> vec4 {
            let clipped: vec2 = clamp(
                clamp(
                    self.geom_pos * rect_size + rect_pos,
                    self.draw_clip.xy,
                    self.draw_clip.zw
                )
                + self.view_shift,
                self.view_clip.xy,
                self.view_clip.zw
            );
            //clipped = self.geom_pos * rect_size + rect_pos;
            self.pos = (clipped - rect_pos) / rect_size
            self.world = self.view_transform * vec4(
                clipped.x,
                clipped.y,
                self.draw_depth + self.draw_zbias,
                1.
            );
            // only pass the clipped position forward
            return self.camera_projection * (self.camera_view * (self.world))
        }
        
        fn transform_vertex(self, rect_pos:vec2, rect_size:vec2) -> vec4 {
            let clipped: vec2 = self.geom_pos * rect_size + rect_pos;
            
            self.pos = (clipped - rect_pos) / rect_size
            // only pass the clipped position forward
            self.world = self.view_transform * vec4(
                clipped.x,
                clipped.y,
                self.draw_depth + self.draw_zbias,
                1.
            );
            return self.camera_projection * (self.camera_view * (self.world ))
        }
        
        fn vertex(self) -> vec4 {
            return self.clip_and_transform_vertex(self.rect_pos, self.rect_size)
        }
        
        fn pixel(self)->vec4{
            return #f00
        }
        
        fn fragment(self) -> vec4 {
            return depth_clip(self.world, self.pixel(), self.depth_clip);
        }
    }
}

#[derive(Live, LiveRegister)]
#[repr(C)]
pub struct DrawQuad {
    #[rust] pub many_instances: Option<ManyInstances>,
    #[rust] pub lg_bound_tex_id: Option<TextureId>,
    #[rust] pub lg_bound_gen: u64,
    #[live] pub geometry: GeometryQuad2D,
    #[deref] pub draw_vars: DrawVars,
    #[calc] pub rect_pos: Vec2,
    #[calc] pub rect_size: Vec2,
    #[calc] pub draw_clip: Vec4,
    #[live(1.0_f32)] pub depth_clip: f32,
    #[live(1.0_f32)] pub draw_depth: f32,
    #[live] pub lg_stage_rect: Vec4,
}

impl LiveHook for DrawQuad{
    fn before_apply(&mut self, cx: &mut Cx, apply: &mut Apply, index: usize, nodes: &[LiveNode]){
        self.draw_vars.before_apply_init_shader(cx, apply, index, nodes, &self.geometry);
    }
    fn after_apply(&mut self, cx: &mut Cx, apply: &mut Apply, index: usize, nodes: &[LiveNode]) {
        self.draw_vars.after_apply_update_self(cx, apply, index, nodes, &self.geometry);
    }
}

impl DrawQuad {
    #[inline]
    fn sync_global_glass_backdrop(&mut self) {
        let cur_gen = GLOBAL_GLASS_GEN.with(|g| g.get());
        if self.lg_bound_gen == cur_gen {
            return;
        }
        let is_slot0_ours = self.lg_bound_tex_id.is_some()
            && self
                .draw_vars
                .texture_slots[0]
                .as_ref()
                .map(|t| t.texture_id())
                == self.lg_bound_tex_id;
        if self.draw_vars.texture_slots[0].is_none() || is_slot0_ours {
            GLOBAL_GLASS_BACKDROP.with(|cell| {
                if let Some((tex, pos, size)) = cell.borrow().as_ref() {
                    self.draw_vars.set_texture(0, tex);
                    self.lg_bound_tex_id = Some(tex.texture_id());
                    self.lg_stage_rect = vec4(pos.x, pos.y, size.x, size.y);
                } else if is_slot0_ours {
                    self.draw_vars.empty_texture(0);
                    self.lg_bound_tex_id = None;
                    self.lg_stage_rect = Vec4::default();
                }
            });
            self.lg_bound_gen = cur_gen;
        } else {
            self.lg_bound_tex_id = None;
            self.lg_bound_gen = cur_gen;
        }
    }

    pub fn begin(&mut self, cx: &mut Cx2d, walk: Walk, layout: Layout) {
        self.sync_global_glass_backdrop();
        cx.begin_turtle(walk, layout);
        if self.draw_vars.draw_shader.is_some() {
            let new_area = cx.add_aligned_instance(&self.draw_vars);
            self.draw_vars.area = cx.update_area_refs(self.draw_vars.area, new_area);
        }
    }
    
    pub fn end(&mut self, cx: &mut Cx2d) {
        let rect = cx.end_turtle();
        self.draw_vars.area.set_rect(cx, &rect);
    }
    
    pub fn draw_walk(&mut self, cx: &mut Cx2d, walk: Walk) -> Rect {
        self.sync_global_glass_backdrop();
        let rect = cx.walk_turtle(walk);
        self.rect_pos = rect.pos.into();
        self.rect_size = rect.size.into();
        self.draw(cx);
        rect
    }
    
    pub fn draw(&mut self, cx: &mut Cx2d) {
        self.sync_global_glass_backdrop();
        if let Some(mi) = &mut self.many_instances {
            mi.instances.extend_from_slice(self.draw_vars.as_slice());
        }
        else if self.draw_vars.can_instance() {
            let new_area = cx.add_aligned_instance(&self.draw_vars);
            self.draw_vars.area = cx.update_area_refs(self.draw_vars.area, new_area);
        }
    }
    
    pub fn update_abs(&mut self, cx: &mut Cx, rect: Rect) {
        self.rect_pos = rect.pos.into();
        self.rect_size = rect.size.into();
        self.draw_vars.update_rect(cx, rect);
    }
    
    pub fn draw_abs(&mut self, cx: &mut Cx2d, rect: Rect) {
        self.rect_pos = rect.pos.into();
        self.rect_size = rect.size.into();
        self.draw(cx);
    }
    
    pub fn draw_rel(&mut self, cx: &mut Cx2d, rect: Rect) {
        let rect = rect.translate(cx.turtle().origin());
        self.rect_pos = rect.pos.into();
        self.rect_size = rect.size.into();
        self.draw(cx);
    }
    
    pub fn new_draw_call(&self, cx: &mut Cx2d) {
        cx.new_draw_call(&self.draw_vars);
    }
    
    pub fn append_to_draw_call(&self, cx: &mut Cx2d) {
        cx.append_to_draw_call(&self.draw_vars);
    }
    
    pub fn begin_many_instances(&mut self, cx: &mut Cx2d) {
        let mi = cx.begin_many_aligned_instances(&self.draw_vars);
        self.many_instances = mi;
    }
    
    pub fn end_many_instances(&mut self, cx: &mut Cx2d) {
        if let Some(mi) = self.many_instances.take() {
            let new_area = cx.end_many_instances(mi);
            self.draw_vars.area = cx.update_area_refs(self.draw_vars.area, new_area);
        }
    }
}
