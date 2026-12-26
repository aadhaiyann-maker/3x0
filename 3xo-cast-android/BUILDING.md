# Building 3XO Cast

The repository includes a GitHub Actions workflow at `.github/workflows/build-3xo-cast.yml`.

A push affecting this project starts a debug APK build. When successful, download the `3xo-cast-debug-apk` artifact from the workflow run. The APK is an unsigned debug build intended for personal testing, not Play Store release.

The first app milestone supports selecting and playing local video files. Wireless passenger-display support is not implemented yet and depends on compatible receiver hardware.