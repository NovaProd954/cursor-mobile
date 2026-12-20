# Hybrid Cursor

Offline Android app that replaces the mouse pointer with a custom arrow (see `cursor.svg`).
Rust core (`rust/`): vector arrow rasterizer and smooth-motion spring. Thin Kotlin shell: plain screen, overlay, built-in input server. **No other app needs to be installed.**

## How it works (no root, no Shizuku)
1. A full-screen overlay (accessibility overlay window) sits above everything and sets a *null pointer icon*, which hides the real cursor.
2. The Rust core draws the arrow at the pointer position, smoothed frame by frame.
3. Every mouse and touch event the overlay receives is passed on to the app underneath. For that the app needs shell privileges, which it gets itself:
   - an in-app ADB client ([libadb-android](https://github.com/MuntashirAkon/libadb-android)) pairs with this device's *Wireless debugging* and connects to its own adbd over loopback;
   - through that connection it starts its own small server (`com.nova.cursor.server.InputServer`, run with `app_process` as the shell user, like Shizuku does);
   - the app sends each event to the server over a token-protected socket on `127.0.0.1`, and the server injects it into the window of the target app (UID targeting, so the overlay is skipped).

The overlay is only shown when: the switch is ON, a mouse is connected, the input server is running, and this app is not in front.

## Setup
1. Open the app > "1. Open accessibility settings" > enable *Hybrid Cursor*.
2. Connect to Wi-Fi (internet is not needed). Developer options > *Wireless debugging* ON.
3. First time only: in Wireless debugging tap *Pair device with pairing code*, show this app next to it (split screen or floating window), enter the 6-digit code, tap **Pair**. The port fills in by itself.
4. Tap **Connect and start input server**. The connection port is also filled in automatically. After each reboot repeat this step (the server does not survive a reboot).
5. Connect the mouse and tap the big button to turn the custom cursor ON.

**Stop at any time: press volume up and volume down together.** The overlay also removes itself if injection fails repeatedly, if the server stops, or if Android loops injected events back to it.

### Without the in-app pairing (from a computer)
```
adb shell "CLASSPATH=$(pm path com.nova.cursor | cut -d: -f2) setsid nohup app_process /system/bin --nice-name=hybridcursor_server com.nova.cursor.server.InputServer <port> <token> >/data/local/tmp/hybridcursor.log 2>&1 </dev/null &"
```
`<port>` and `<token>` are stored in the app's private preferences; the in-app flow is simpler.

## Permissions
`INTERNET` (loopback only: this device's adbd and the app's own server; nothing leaves the device), `ACCESS_WIFI_STATE` / `CHANGE_WIFI_MULTICAST_STATE` (finding the wireless-debugging ports), Bluetooth (mouse connection status), `QUERY_ALL_PACKAGES` (map a window to its app UID), accessibility service (overlay and window lookup).

## Known limits
- Cursor shape requests from apps (text I-beam, hand, resize) are not shown: it is always your arrow.
- Android's own gesture/edge handling may differ for touch while the overlay is up.
- Wireless debugging needs a Wi-Fi connection. The ADB key pair is stored in the app's private storage and lets this app reach adbd while Wireless debugging is on; turn Wireless debugging off when you do not need it, and remove the paired device under Developer options > Wireless debugging if you uninstall.
- Not yet verified on real hardware: UID-targeted injection is the part most likely to need adjustment per ROM.

## Build
GitHub Actions (`.github/workflows/build.yml`) tests the Rust core, builds it for `aarch64-linux-android`, builds the APK and publishes it as the `latest` release.
Locally: `cd rust && cargo test`; `tools/trace.py` regenerates `rust/src/shape.rs` from a PNG.

## Third-party
libadb-android (Apache-2.0 option of its GPL-3.0-or-later / Apache-2.0 dual license) with Conscrypt (Apache-2.0), spake2-android and Bouncy Castle (MIT-style).
The in-app ADB pairing and the app_process server approach follow the same ideas as [Shizuku](https://github.com/RikkaApps/Shizuku) (Apache-2.0).
