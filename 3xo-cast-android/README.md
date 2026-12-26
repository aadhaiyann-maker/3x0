# 3XO Cast

A simple Android local-video player for phones and compatible passenger displays.

## Current scope
- Pick a local video using Android's system document picker.
- Play it locally with AndroidX Media3 ExoPlayer.
- No broad storage permission is requested.
- Does not mirror video to Android Auto or bypass vehicle motion restrictions.

## Build
Open this repository in Android Studio, allow Gradle sync, then run the app on an Android device.
Requirements: Android Studio with Android SDK 35 and JDK 17.

## Roadmap
1. Local library and playback controls.
2. Subtitle selection and resume position.
3. Passenger-display discovery and streaming to compatible independent receivers.
4. Supported Android Auto audio controls.

Wireless display support depends on receiver protocol and device. It is not guaranteed for every car head unit.