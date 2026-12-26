# 3XO Cast

A simple Android local-video player with an experimental local-network browser receiver.

## Current features
- Select and play a local video using Android's system document picker.
- Start a lightweight HTTP receiver on the phone's local Wi-Fi network.
- Open the displayed receiver URL in a browser on another device connected to the same network.
- Stream video with HTTP byte-range support for browser seeking.
- No broad storage permission is requested.

## Important vehicle compatibility limits
The browser receiver is for a separate compatible passenger device. It does not add a video app to Android Auto, does not mirror the phone into the XUV 3XO, and does not bypass vehicle motion restrictions. Whether the XUV 3XO's built-in infotainment browser can reach and play this local stream is unverified and must be tested while parked. Android Auto parked-video support is limited to compatible vehicle models; do not assume the XUV 3XO is supported.

Mahindra's owner documentation describes USB video playback through the infotainment system subject to vehicle safety restrictions. Follow the vehicle manual and keep the driver-facing display free of video while driving.

## How to test the passenger receiver
1. Select a local video in 3XO Cast.
2. Connect the phone and the passenger device to the same Wi-Fi network or phone hotspot.
3. Tap **Start passenger receiver**.
4. Enter the shown local URL in the passenger device's browser.
5. Tap play in the browser.

The phone must remain on and connected to the same network while streaming. Some Wi-Fi networks isolate connected devices and will block this connection.

## Build
Open this repository in Android Studio, allow Gradle sync, then run the app on an Android device.
Requirements: Android Studio with Android SDK 35 and JDK 17.

## Roadmap
1. Improve receiver discovery and connection diagnostics.
2. Test browser compatibility on the XUV 3XO infotainment system while parked.
3. Add supported external receiver integrations where the target hardware and protocols allow them.
4. Keep Android Auto integration within Google's supported app categories and vehicle safety requirements.


Build status: the receiver dependency is now included in the app module's compile dependencies; verify the latest CI run before installing.
