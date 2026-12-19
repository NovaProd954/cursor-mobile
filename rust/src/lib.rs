//! Hybrid Cursor core: renders the cursor sprite and smooths its motion.
//! Everything here is plain std Rust. The JNI exports at the bottom take and
//! return only primitives, so no JNI crate is needed.

mod shape;

use shape::{HOTSPOT, POLY, SRC_SIZE};
use std::ffi::c_void;
use std::sync::Mutex;

// ---------------------------------------------------------------- sprite --

pub struct Sprite {
    pub size: usize,
    /// Non-premultiplied ARGB, row-major (the layout Android's Bitmap.setPixels wants).
    pub px: Vec<u32>,
    pub hot: (f32, f32),
}

fn point_in_poly(poly: &[(f32, f32)], x: f32, y: f32) -> bool {
    let mut inside = false;
    let mut j = poly.len() - 1;
    for i in 0..poly.len() {
        let (xi, yi) = poly[i];
        let (xj, yj) = poly[j];
        if (yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi {
            inside = !inside;
        }
        j = i;
    }
    inside
}

fn dist_to_poly_edges(poly: &[(f32, f32)], x: f32, y: f32) -> f32 {
    let mut best = f32::MAX;
    let mut j = poly.len() - 1;
    for i in 0..poly.len() {
        let (ax, ay) = poly[j];
        let (bx, by) = poly[i];
        let (dx, dy) = (bx - ax, by - ay);
        let len2 = dx * dx + dy * dy;
        let t = if len2 > 0.0 {
            (((x - ax) * dx + (y - ay) * dy) / len2).clamp(0.0, 1.0)
        } else {
            0.0
        };
        let (cx, cy) = (ax + t * dx, ay + t * dy);
        let d = ((x - cx) * (x - cx) + (y - cy) * (y - cy)).sqrt();
        if d < best {
            best = d;
        }
        j = i;
    }
    best
}

/// Renders the arrow so its longest side is `size_px` pixels. With `outline`
/// a thin white edge is added so the black arrow stays visible on dark screens.
pub fn render_sprite(size_px: usize, outline: bool) -> Sprite {
    let size_px = size_px.clamp(8, 256);
    let scale = size_px as f32 / SRC_SIZE;
    let ring = if outline { 1.0 + size_px as f32 / 64.0 } else { 0.0 };
    let pad = ring.ceil() as usize + 1;
    let canvas = size_px + 2 * pad;

    // Polygon in canvas pixel space.
    let poly: Vec<(f32, f32)> = POLY
        .iter()
        .map(|&(x, y)| (x * scale + pad as f32, y * scale + pad as f32))
        .collect();

    const N: usize = 4; // 4x4 samples per pixel
    let mut px = vec![0u32; canvas * canvas];
    for py in 0..canvas {
        for pxl in 0..canvas {
            let mut fill = 0u32;
            let mut ring_hits = 0u32;
            for sy in 0..N {
                for sx in 0..N {
                    let x = pxl as f32 + (sx as f32 + 0.5) / N as f32;
                    let y = py as f32 + (sy as f32 + 0.5) / N as f32;
                    let inside = point_in_poly(&poly, x, y);
                    if inside {
                        fill += 1;
                    }
                    if outline && (inside || dist_to_poly_edges(&poly, x, y) <= ring) {
                        ring_hits += 1;
                    }
                }
            }
            let total = (N * N) as f32;
            let cf = fill as f32 / total; // black fill coverage
            let co = ring_hits as f32 / total; // white outline coverage (includes the fill area)
            // Black fill over white outline, composited without premultiplication.
            let out_a = cf + co * (1.0 - cf);
            if out_a <= 0.0 {
                continue;
            }
            let white = 255.0 * co * (1.0 - cf) / out_a;
            let a = (out_a * 255.0).round() as u32;
            let c = white.round() as u32;
            px[py * canvas + pxl] = (a << 24) | (c << 16) | (c << 8) | c;
        }
    }
    Sprite {
        size: canvas,
        px,
        hot: (HOTSPOT.0 * scale + pad as f32, HOTSPOT.1 * scale + pad as f32),
    }
}

// -------------------------------------------------------------- smoothing --

/// Critically damped spring follower. No overshoot, no frame-rate dependence.
pub struct Smoother {
    pub x: f32,
    pub y: f32,
    vx: f32,
    vy: f32,
    tx: f32,
    ty: f32,
    smooth_time: f32, // seconds; 0 disables smoothing
}

fn damp(cur: f32, target: f32, vel: &mut f32, smooth_time: f32, dt: f32) -> f32 {
    let omega = 2.0 / smooth_time;
    let x = omega * dt;
    let e = 1.0 / (1.0 + x + 0.48 * x * x + 0.235 * x * x * x);
    let change = cur - target;
    let temp = (*vel + omega * change) * dt;
    *vel = (*vel - omega * temp) * e;
    let mut out = target + (change + temp) * e;
    // Never pass the target.
    if (target - cur > 0.0) == (out > target) {
        out = target;
        *vel = 0.0;
    }
    out
}

impl Smoother {
    pub const fn new() -> Self {
        Smoother { x: 0.0, y: 0.0, vx: 0.0, vy: 0.0, tx: 0.0, ty: 0.0, smooth_time: 0.025 }
    }
    pub fn set_smooth_ms(&mut self, ms: f32) {
        self.smooth_time = (ms / 1000.0).clamp(0.0, 0.5);
    }
    pub fn snap(&mut self, x: f32, y: f32) {
        self.x = x;
        self.y = y;
        self.tx = x;
        self.ty = y;
        self.vx = 0.0;
        self.vy = 0.0;
    }
    pub fn target(&mut self, x: f32, y: f32) {
        self.tx = x;
        self.ty = y;
    }
    /// Advances by `dt` seconds. Returns true while the cursor is still moving.
    pub fn step(&mut self, dt: f32) -> bool {
        let dt = dt.clamp(0.0, 0.1);
        if self.smooth_time <= 0.0 {
            self.x = self.tx;
            self.y = self.ty;
            self.vx = 0.0;
            self.vy = 0.0;
            return false;
        }
        if dt > 0.0 {
            self.x = damp(self.x, self.tx, &mut self.vx, self.smooth_time, dt);
            self.y = damp(self.y, self.ty, &mut self.vy, self.smooth_time, dt);
        }
        let moving = (self.tx - self.x).abs() > 0.05
            || (self.ty - self.y).abs() > 0.05
            || self.vx.abs() > 0.5
            || self.vy.abs() > 0.5;
        if !moving {
            self.x = self.tx;
            self.y = self.ty;
            self.vx = 0.0;
            self.vy = 0.0;
        }
        moving
    }
}

// ------------------------------------------------------------- JNI exports --

struct State {
    sprite: Option<Sprite>,
    smoother: Smoother,
}

static STATE: Mutex<State> = Mutex::new(State { sprite: None, smoother: Smoother::new() });

fn state() -> std::sync::MutexGuard<'static, State> {
    STATE.lock().unwrap_or_else(|e| e.into_inner())
}

type Env = *mut c_void;
type Obj = *mut c_void;

/// Renders the sprite; returns its width/height in pixels (it is square).
#[no_mangle]
pub extern "system" fn Java_com_nova_cursor_NativeCore_nativeRender(
    _env: Env, _this: Obj, size_px: i32, outline: i32,
) -> i32 {
    let s = render_sprite(size_px.max(0) as usize, outline != 0);
    let n = s.size as i32;
    state().sprite = Some(s);
    n
}

/// One ARGB pixel of the current sprite (index = y * size + x); 0 if out of range.
#[no_mangle]
pub extern "system" fn Java_com_nova_cursor_NativeCore_nativePixel(
    _env: Env, _this: Obj, index: i32,
) -> i32 {
    let st = state();
    match &st.sprite {
        Some(s) if index >= 0 && (index as usize) < s.px.len() => s.px[index as usize] as i32,
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_nova_cursor_NativeCore_nativeHotX(_env: Env, _this: Obj) -> f32 {
    state().sprite.as_ref().map_or(0.0, |s| s.hot.0)
}

#[no_mangle]
pub extern "system" fn Java_com_nova_cursor_NativeCore_nativeHotY(_env: Env, _this: Obj) -> f32 {
    state().sprite.as_ref().map_or(0.0, |s| s.hot.1)
}

#[no_mangle]
pub extern "system" fn Java_com_nova_cursor_NativeCore_nativeSetSmoothMs(
    _env: Env, _this: Obj, ms: f32,
) {
    state().smoother.set_smooth_ms(ms);
}

#[no_mangle]
pub extern "system" fn Java_com_nova_cursor_NativeCore_nativeSnap(
    _env: Env, _this: Obj, x: f32, y: f32,
) {
    state().smoother.snap(x, y);
}

#[no_mangle]
pub extern "system" fn Java_com_nova_cursor_NativeCore_nativeTarget(
    _env: Env, _this: Obj, x: f32, y: f32,
) {
    state().smoother.target(x, y);
}

/// Advances the animation by `dt_ms` milliseconds; 1 = still moving, 0 = at rest.
#[no_mangle]
pub extern "system" fn Java_com_nova_cursor_NativeCore_nativeStep(
    _env: Env, _this: Obj, dt_ms: f32,
) -> i32 {
    state().smoother.step(dt_ms / 1000.0) as i32
}

#[no_mangle]
pub extern "system" fn Java_com_nova_cursor_NativeCore_nativeX(_env: Env, _this: Obj) -> f32 {
    state().smoother.x
}

#[no_mangle]
pub extern "system" fn Java_com_nova_cursor_NativeCore_nativeY(_env: Env, _this: Obj) -> f32 {
    state().smoother.y
}

// ------------------------------------------------------------------ tests --

#[cfg(test)]
mod tests {
    use super::*;

    fn poly_area() -> f32 {
        let mut a = 0.0;
        let mut j = POLY.len() - 1;
        for i in 0..POLY.len() {
            a += (POLY[j].0 + POLY[i].0) * (POLY[j].1 - POLY[i].1);
            j = i;
        }
        (a / 2.0).abs()
    }

    #[test]
    fn sprite_area_matches_shape() {
        let s = render_sprite(128, false);
        let scale = 128.0 / SRC_SIZE;
        let expected = poly_area() * scale * scale;
        let covered: f32 = s.px.iter().map(|p| (p >> 24) as f32 / 255.0).sum();
        let err = (covered - expected).abs() / expected;
        assert!(err < 0.01, "coverage {covered} vs expected {expected} (err {err})");
    }

    #[test]
    fn sprite_is_black_without_outline() {
        let s = render_sprite(64, false);
        assert!(s.px.iter().all(|p| p & 0x00ff_ffff == 0), "all visible pixels must be black");
        assert!(s.px.iter().any(|p| p >> 24 == 255), "must have fully opaque pixels");
    }

    #[test]
    fn outline_adds_white_ring() {
        let plain = render_sprite(64, false);
        let ring = render_sprite(64, true);
        let a = |s: &Sprite| s.px.iter().map(|p| (p >> 24) as u64).sum::<u64>();
        assert!(a(&ring) > a(&plain));
        assert!(ring.px.iter().any(|p| p >> 24 > 0 && p & 0xff == 0xff), "needs white pixels");
    }

    #[test]
    fn hotspot_sits_on_the_tip() {
        let s = render_sprite(96, true);
        let (hx, hy) = s.hot;
        assert!(hx > 0.0 && hy > 0.0 && (hx as usize) < s.size && (hy as usize) < s.size);
        // Within a few pixels of the hotspot the sprite must be opaque.
        let mut found = false;
        for dy in 0..6 {
            for dx in 0..6 {
                let (x, y) = (hx as usize + dx, hy as usize + dy);
                if s.px[y * s.size + x] >> 24 > 128 {
                    found = true;
                }
            }
        }
        assert!(found, "no opaque pixel near the hotspot");
    }

    #[test]
    fn smoother_converges_without_overshoot() {
        let mut s = Smoother::new();
        s.snap(0.0, 0.0);
        s.target(500.0, 300.0);
        let mut steps = 0;
        while s.step(0.008) {
            assert!(s.x <= 500.0 && s.y <= 300.0, "overshoot at step {steps}: {} {}", s.x, s.y);
            steps += 1;
            assert!(steps < 500, "did not settle");
        }
        assert_eq!((s.x, s.y), (500.0, 300.0));
    }

    #[test]
    fn smoother_lag_is_small() {
        // Constant motion: the cursor should trail the target by only a few pixels.
        let mut s = Smoother::new();
        s.snap(0.0, 0.0);
        let mut tx = 0.0;
        for _ in 0..120 {
            tx += 16.0; // ~2000 px/s at 120 Hz
            s.target(tx, 0.0);
            s.step(0.008);
        }
        assert!(tx - s.x < 80.0, "lag too large: {}", tx - s.x);
    }

    #[test]
    fn zero_smoothing_snaps() {
        let mut s = Smoother::new();
        s.set_smooth_ms(0.0);
        s.target(10.0, 20.0);
        assert!(!s.step(0.016));
        assert_eq!((s.x, s.y), (10.0, 20.0));
    }

    #[test]
    fn jni_state_round_trip() {
        let n = Java_com_nova_cursor_NativeCore_nativeRender(std::ptr::null_mut(), std::ptr::null_mut(), 48, 1);
        assert!(n >= 48);
        let any = (0..n * n).any(|i| {
            Java_com_nova_cursor_NativeCore_nativePixel(std::ptr::null_mut(), std::ptr::null_mut(), i) != 0
        });
        assert!(any);
        assert_eq!(Java_com_nova_cursor_NativeCore_nativePixel(std::ptr::null_mut(), std::ptr::null_mut(), -1), 0);
    }
}
