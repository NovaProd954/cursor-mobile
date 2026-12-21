# Hybrid Cursor

Offline Android app that replaces the mouse pointer with a custom arrow (see `cursor.svg`).
Rust core (`rust/`): vector arrow rasterizer and smooth-motion spring. Thin Kotlin shell: plain screen, overlay, built-in input server. **No other app needs to be installed.**

## How it works (no root, no Shizuku)
1. A full-screen accessibility overlay sits above everything and sets a *null pointer icon*, which hides the real cursor. The Rust core draws the arrow at the pointer position, smoothed frame by frame.
2. The overlay therefore receives the clicks, so it passes them on to the app underneath:
   - on a press it becomes non-touchable (Android then routes input past it), waits a few frames, and sends the gesture to the app through the input server;
   - shortly after the release it becomes touchable again and keeps tracking the pointer.
3. The input server (`com.nova.cursor.server.InputServer`) runs as the shell user, started with `app_process` through the app's own *Wireless debugging* connection ([libadb-android](https://github.com/MuntashirAkon/libadb-android)). The app sends it compact events over a token-protected socket on `127.0.0.1`; it builds fresh `MotionEvent`s and injects them normally.
4. Every injected event carries a marker device id. If one ever reaches the overlay (the wait was too short) it is recognised, dropped, the wait grows, and the gesture is sent again. The main screen shows these counters.

The overlay is only shown when: the switch is ON, a mouse is connected, the input server is running, and this app is not in front.

Known behaviour of this approach: apps below do not receive *hover* events (tooltips, hover menus) while the custom cursor is on, and a press is delayed by a few frames. Touchscreen touches also pass through the overlay the same way.

## Setup
1. Open the app > "1. Open accessibility settings" > enable *Hybrid Cursor*.
2. Connect to Wi-Fi (internet is not needed). Developer options > *Wireless debugging* ON.
3. First time only: in Wireless debugging tap *Pair device with pairing code*, show this app next to it (split screen or floating window), enter the 6-digit code, tap **Pair**.
4. Tap **Connect and start input server** (the port fills in by itself).
5. Connect the mouse and tap the big button to turn the custom cursor ON.

After a reboot or an app update the app restarts the input server by itself while Wireless debugging is on. With the signing key above, updates install over the previous build and keep the pairing and settings.

**Stop at any time: press volume up and volume down together.** The overlay also removes itself if injection fails repeatedly or the server stops.

## Permissions
`INTERNET` (loopback only: this device's adbd and the app's own server; nothing leaves the device), `ACCESS_WIFI_STATE` / `CHANGE_WIFI_MULTICAST_STATE` (finding the wireless-debugging port), Bluetooth (mouse connection status), accessibility service (overlay and the volume-key emergency stop; it does not read screen content).

## Signing key (optional, for in-place updates)
Android only installs an APK over an existing one when both are signed with the same key. Without any setup, CI uses the default debug key, which is different on every build (uninstall first, then pair again).
To get updates that install over the previous build and keep the pairing: create a keystore (alias `hybridcursor`, password `hybridcursor`), and save it base64-encoded as the repository secret `HC_KEYSTORE_B64` (Settings > Secrets and variables > Actions). CI then signs every build with it. Keep the key private: whoever has it can build an APK that Android accepts as an update of this app.

## Build
GitHub Actions (`.github/workflows/build.yml`) tests the Rust core, builds it for `aarch64-linux-android`, builds the APK and publishes it as the `latest` release.
Locally: `cd rust && cargo test`; `tools/trace.py` regenerates `rust/src/shape.rs` from a PNG.

## Third-party
libadb-android (Apache-2.0 option of its GPL-3.0-or-later / Apache-2.0 dual license) with Conscrypt (Apache-2.0), spake2-android and Bouncy Castle (MIT-style).
The in-app ADB pairing and the app_process server approach follow the same ideas as [Shizuku](https://github.com/RikkaApps/Shizuku) (Apache-2.0).
