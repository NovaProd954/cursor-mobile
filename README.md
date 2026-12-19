# Hybrid Cursor

Offline Android app that replaces the mouse pointer with a custom arrow (see `cursor.svg`).
Rust core (`rust/`): vector arrow rasterizer + smooth-motion spring. Thin Kotlin shell: plain screen, overlay, Shizuku bridge.

## How it works (no root)
1. A full-screen overlay (accessibility overlay window) sits above everything and sets a *null pointer icon*, which hides the real cursor.
2. The Rust core draws the arrow at the pointer position, smoothed frame-by-frame.
3. Every mouse and touch event the overlay receives is re-injected, through Shizuku (shell privileges), into the topmost app window under the pointer, using UID targeting so the overlay itself is skipped.

The overlay is only shown when: the switch is ON, a mouse is connected, Shizuku is working, and this app is not in front.

## Setup
1. Install Shizuku and start it (Developer options > Wireless debugging; Shizuku has a built-in guide). Restart it after each reboot.
2. Open Hybrid Cursor > "1. Open accessibility settings" > enable *Hybrid Cursor*.
3. "2. Ask Shizuku for permission" > allow.
4. Connect the mouse, tap the big button to turn the custom cursor ON.

**Stop at any time: press volume up and volume down together.** The overlay also removes itself if injection fails repeatedly or if Android loops injected events back to it.

## Known limits
- Cursor shape requests from apps (text I-beam, hand, resize) are not shown: it is always your arrow.
- Android's own gesture/edge handling may differ for touch while the overlay is up.
- Untested on real hardware at the time of writing: UID-targeted injection is the part most likely to need adjustment per ROM.

## Build
GitHub Actions (`.github/workflows/build.yml`) tests the Rust core, builds it for `aarch64-linux-android`, builds the APK and publishes it as the `latest` release.
Locally: `cd rust && cargo test`; `tools/trace.py` regenerates `rust/src/shape.rs` from a PNG.
