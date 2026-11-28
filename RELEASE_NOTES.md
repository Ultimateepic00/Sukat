# Sukat 1.0.0

Suggested GitHub tag: `v1.0.0` (matches versionName `1.0.0-sukat`, versionCode 12).

Suggested release assets: the release-signed `Sukat-v1.0.0.apk` (sha256 given with the delivery) and, optionally, the source ZIP with its SHA-256 in the description. Do not attach a debug-signed APK as the release.

## Release description

Sukat (سُكات, Arabic for stillness and quiet) silences notification sounds while another app records audio, then restores them. Release-signed APK available; not on any app store.

- Nine interface languages: Arabic, English, Spanish, German, Italian, Portuguese, Persian, Chinese, Japanese. All except Arabic and English are machine-written and not reviewed by native speakers.
- Dynamic colours: optional, off by default (Appearance).
- Six app icon choices (Appearance). The original bell logo is the default and has a monochrome layer for themed icons.
- Glass theme: five ready-made style presets, a fixed blur and a lighter tint.
- The Android 12+ start screen shows a plain background instead of flashing the logo for a moment when the app opens. Checked in the built APK's theme and in tests; the real start animation was not seen on a phone.
- Notifications-only mode is the default; "Restore sound now" is under Advanced. Alarms are never muted.
- Builds with a pinned Gradle 8.4 wrapper; no private signing file needed to build.

Testing: automated tests pass on this source. This exact build has not been run on a phone. Battery use has not been measured; the code has no polling or wakelocks, but that is a code reading, not a measurement. Messenger calls untested. SIM calls are not visible to the app. Themed icon colours are chosen by the phone.

Signing: release certificate SHA-256 8C:15:2A:EA:47:8C:01:CB:3F:E8:2B:32:AD:69:05:6B:DE:10:DD:0D:B0:A3:28:78:84:DF:E7:97:72:B7:89:2A. Builds from source can be signed with your own key (README, "Signing a release yourself").

License: none granted yet for the project's own code and art.
