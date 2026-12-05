# NF-Skip

Android helper for personal Netflix viewing. The app uses Android Accessibility Service to detect clearly labelled Skip Intro / Skip Recap and Play Next Episode controls in the Netflix app. It can wait for a configurable delay and re-check that the same control is still visible before tapping it.

## Build

The source project is stored in `source.zip`. GitHub Actions decodes the archive, installs the Android SDK, and builds a debug APK. Download the `NF-Skip-debug-apk` artifact from the latest successful **Android APK** workflow run.

## Notes

- Android 8.0 (API 26) or newer.
- Requires manually enabling the app's Accessibility Service.
- Only detects labelled controls exposed by Netflix to Android Accessibility; Netflix UI updates or language variations may prevent detection.
- No screenshot capture, OCR, analytics, ads, or network permission in the app itself.
