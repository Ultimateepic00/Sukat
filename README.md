# سُكات | Sukat

![Sukat icon](docs/icon-colored-512.png)

Sukat is a small Android app that quiets notification sounds while you record audio, then puts them back. It was built for one use: recording voice notes without an incoming message beeping into the recording.

**Version 1.0.0 (versionCode 12).** A release-signed APK (Sukat-v1.0.0.apk) exists, built from this exact source; it is not published on any app store. Behavior was tested on one phone, a Samsung Galaxy A35, by its owner, on earlier builds. **Version 1.0.0 itself has only passed the automated tests listed below; its real-phone behavior is not verified.**

The app interface is available in **nine languages** (chosen on first run, changeable later): Arabic, English, Spanish, German, Italian, Portuguese (Brazilian wording), Persian, Chinese (Simplified) and Japanese. Arabic and Persian lay out right-to-left. The Spanish, German, Italian, Portuguese, Persian, Chinese and Japanese texts were machine-written and have not been reviewed by native speakers. The event log (Advanced) is technical text and stays in English. "Sukat" (سُكات) is Arabic for stillness and quiet. The launcher name is "سُكات | Sukat".

[README بالعربي](README.ar.md)

## What it does

- Runs a foreground service that watches Android's "an app started recording audio" signal (`AudioManager.registerAudioRecordingCallback`). It never hears or records audio itself.
- When an app starts recording, Sukat mutes notification sounds, and restores them shortly after the recording ends. Alarms are not muted.
- Recording the system classifies as a call (`VOICE_COMMUNICATION`) is skipped.
- Before muting it saves the audio state, checks the result, rolls back if it did not work, and does not overwrite changes you make yourself. There is a "restore sound now" button.
- Three pages: home (start/stop), advanced (mode, limits, event log), and appearance (light or dark, translucent "glass" buttons, three built-in backgrounds or one photo you pick; the bell picture is the default).

### Modes

| Mode | What it does |
| --- | --- |
| Diagnostic (log only) | Writes what it would do to the on-screen log. Changes no sound. A fresh install starts here. |
| Notifications only | Mutes notification sounds while a recording is active. |

Upgrades keep the mode you saved. There is no "total silence" mode in this version.

## What has and has not been verified

Reported by the owner on the Galaxy A35, on earlier builds (his reports, not automated tests):
- A WhatsApp voice note was detected and notifications stayed silent during it.
- A WhatsApp call was skipped.
- With the old app filter off, an incoming message was silent during a Messenger voice note, and later during another recording.

Not verified or known limits:
- Version 1.0.0 (this source) was not run on a phone, and its battery use has not been measured.
- Messenger calls have not been tested.
- Ordinary SIM calls are not visible to the app, so it does not control their sound.
- Other phones, Android versions and launchers are untested. Samsung One UI is the only one tried.
- Any app that records through the microphone can trigger muting (for example video or dictation). Not all microphone use is guaranteed to be detected.
- If the app is force-stopped, sound may come back late; use the restore button.
- Themed (monochrome) icons need Android 13 or newer, the system's themed-icon setting turned on, and a launcher that supports it. The system picks the colors. Not tested on the target phone's launcher.
- UI images in `docs/` are simulated renders from unit tests, not phone screenshots.

Automated tests (Robolectric and JUnit) are in `app/src/test`. They cover the mute/restore logic, recovery, the permission explanation card, layout reachability at 1.0 and 1.3 font scale, and the background picker's decode path. They do not test a real phone's audio or the real photo picker.

## Install

The release APK is not inside this source package. If you are given one, check its name, version and signer (see the fingerprint below) before installing.

1. Opening an APK from outside a store makes Android ask you to allow installs from the app you used (Chrome, Files, and so on). Android may also show its own install confirmation or a Play Protect message. What appears depends on the phone and the installing app, and has not been tested for Sukat.
2. Open Sukat and tap Start. The home screen explains each permission, shows a button for what is missing, and opens the matching Android settings screen. Nothing is granted automatically.
3. An APK signed with a different key than the installed one cannot update it. Uninstall first in that case.

### What each permission is for

| Permission | Needed? | Why |
| --- | --- | --- |
| Do Not Disturb access (`ACCESS_NOTIFICATION_POLICY`) | Required for muting | Lets Sukat change notification sound and put it back. |
| Foreground service (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`) | Required | Keeps the recording watcher running, with an ongoing notification. |
| Post notifications (`POST_NOTIFICATIONS`) | Android 13+ | Lets that ongoing notification show. This is not notification-listener access: Sukat cannot read your notifications. |
| Modify audio settings (`MODIFY_AUDIO_SETTINGS`) | Required | Changes and restores the notification volume. |
| Receive boot completed (`RECEIVE_BOOT_COMPLETED`) | Useful | After a restart, undoes any mute left over and restarts the watcher if it was running. |
| Ignore battery optimizations (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) | Optional, helps | Asks Android not to stop the watcher in the background. |
| Usage access (`PACKAGE_USAGE_STATS`) | Optional | Only so the event log can name the app that was recording. Muting works without it. |

There is no internet permission, no microphone permission and no analytics.

## Build from source

The package includes a Gradle wrapper pinned to Gradle 8.4 (`gradle/wrapper/gradle-wrapper.properties` has the official distribution SHA-256). You need JDK 17 and the Android SDK (platform and build-tools 34); the first build downloads Gradle and dependencies, so it needs internet. Android Gradle Plugin 8.2.2, Kotlin 1.9.22.

```
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk` (signed with the standard Android debug key). `./gradlew assembleRelease` builds `app-release-unsigned.apk` unless you add your own signing file. `compileSdk` and `targetSdk` are 34, `minSdk` is 26. This project has not been checked against any app store's current target-API rule.

### Signing a release yourself

No private signing file is needed to build. `./gradlew assembleRelease` makes an unsigned APK when no signing file exists. To sign it with your own key, create `keystore.properties` in the project root (it is git-ignored, never commit it) with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`, then run `./gradlew assembleRelease`. Keep your key private and back it up: Android only lets an APK update an installed one if both were signed by the same key.

The release certificate SHA-256 fingerprint is 8C:15:2A:EA:47:8C:01:CB:3F:E8:2B:32:AD:69:05:6B:DE:10:DD:0D:B0:A3:28:78:84:DF:E7:97:72:B7:89:2A. Compare it with `apksigner verify --print-certs` on any APK you are given. The private key will never be published or put in this repository.

### Lint

`./gradlew lintRelease` was run online on a copy of this source that differed only in this lint setting and the README: 0 errors, 22 warnings (for example hardcoded button labels, `commit()` versus `apply()` on preferences, a newer androidx.test version, and a Play Store policy note on the battery-optimization permission, which only matters for Play distribution). The warnings were not fixed. The default release lint check is on.

### Layout

- `app/src/main/java/com/recmute/app` : `MainActivity` (UI), `MuteService` (recording watcher), `MuteController` (snapshot, mute, verify, restore), `EventLog`, `BootReceiver`.
- `app/src/test` : unit tests.
- `design/icon` : icon masters. `icon-sakat-colored-centered-1024.png` is the colored logo, `icon-sakat-mono-1024.png` is the single-color layer for system themed icons (black on transparent, only the alpha matters), plus the adaptive foreground and background.
- `docs/` : images used by this README.
- `THIRD_PARTY_LICENSES.txt` : also shipped inside the app (`app/src/main/assets/licenses.txt`).

The Kotlin package and application id are still `com.recmute.app` from the project's earlier name. Changing them would break updating existing installs, so they were kept.

## Screens (simulated renders, from the unit tests)

![Home](docs/ui-home-light.png) ![Advanced](docs/ui-advanced-light.png) ![Appearance](docs/ui-appearance-light.png) ![Glass dark](docs/ui-home-glass-dark.png)

## Icon

The colored launcher icon is the sleeping bell on navy. The monochrome layer is a single-color silhouette of the same drawing; Android tints it with the system palette, so the actual colors depend on the phone and its theme.

![Themed examples](docs/icon-mono-example.png)

The two tiles above are only examples of how a system palette could tint the layer.

## License and credits

- **Our own code and artwork: no license has been granted yet.** No license file is included, so by default all rights are reserved by the author. This is not yet an open-source project in the licensing sense; the owner needs to choose a license before others may reuse it.
- The app's credit line reads "جميع الحقوق محفوظة لعمر تامر © ٢٠٢٦".
- Fonts: Noto Kufi Arabic, SIL Open Font License 1.1. Libraries: kotlin-stdlib 1.9.22 and JetBrains annotations 13.0, Apache License 2.0. Full texts are in `THIRD_PARTY_LICENSES.txt`.
- The pictures (sleeping bell, two backgrounds, icons) were generated for this project with AI tools. They were not taken from stock sources. Their reuse terms follow whatever the owner chooses.
