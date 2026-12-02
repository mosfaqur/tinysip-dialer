# TinySip

An ultra-lightweight, native Android SIP dialer (~90 KB APK) built purely on Android platform APIs with zero third-party UI, Kotlin, or C/C++ SIP library bloat.

## Snapshots

| Keypad | SIP URI Keyboard | Contacts |
| :---: | :---: | :---: |
| ![Keypad](docs/screenshots/dialpad.png) | ![URI Input](docs/screenshots/keyboard_uri.png) | ![Contacts](docs/screenshots/contacts.png) |

| Recents | SIP Account Settings |
| :---: | :---: |
| ![Recents](docs/screenshots/recents.png) | ![Settings](docs/screenshots/settings.png) |

## Highlights

- **Tiny Footprint**: ~90 KB signed APK, ~2.1–4.8 MB Java heap PSS, zero AndroidX/AppCompat/PJSIP dependencies.
- **RFC 3261 SIP Engine**: Supports `REGISTER`, `INVITE`, `ACK`, `CANCEL`, `BYE`, `OPTIONS`, `INFO`, and `re-INVITE` (hold/unhold) over **UDP**, **TCP**, and **TLS**.
- **Digest Authentication**: `401 Unauthorized` & `407 Proxy Authentication Required` with **MD5** and **SHA-256** (`qop=auth`).
- **Outgoing-Only Mode**: Optional switch in Settings to disable incoming `REGISTER` and idle keep-alives — opens an ephemeral socket only while placing an outgoing call and closes it immediately after hangup.
- **Low-Resource RTP Audio**: Full-duplex 8 kHz G.711 **PCMU** (`0`) and **PCMA** (`8`) via `AudioRecord`/`AudioTrack` with hardware `AcousticEchoCanceler`, `NoiseSuppressor`, and **RFC 4733** DTMF (`telephone-event`).
- **NAT & Network Resilience**: `Via` `received`/`rport` detection, optional RFC 5389 **STUN** discovery, configurable CRLF keep-alive, and `ConnectivityManager.NetworkCallback` auto-registration.
- **Google Pixel Material You UI + Contacts**: Tonal pill T9 dialpad, `sip:`/`sips:` intent support, synced device phonebook (`ContactsContract`) + local SIP contacts (`ListView` with `ViewHolder` recycling), recent call history, and an in-app SIP traffic log viewer.
- **Stock Phone Dialer Bridge**: Optional `TelecomManager` + `ConnectionService` (`CallProvider`) integration for routing calls through Android's native InCallUI.

## Quick Build & Install

### Standalone SDK Build (Recommended — ~3 seconds)

Requires Android SDK Platform 34 (`android.jar`), Build-Tools 34.0.0 (`aapt2`, `d8`, `zipalign`, `apksigner`), JDK 21 (or 17+), and `python3`.

```bash
./build.sh
adb install -r --no-incremental build/tinysip-dialer.apk
```

### Run Host-JVM Protocol & Codec Tests

```bash
mkdir -p build/test-classes
javac -cp "build/classes:/usr/lib/android-sdk/platforms/android-34/android.jar" \
  -d build/test-classes app/src/test/java/com/tinysip/dialer/SipStackTest.java
java -cp "build/test-classes:build/classes:/usr/lib/android-sdk/platforms/android-34/android.jar" \
  com.tinysip.dialer.SipStackTest
```

### Gradle / Android Studio

Standard Gradle files ([settings.gradle](settings.gradle), [build.gradle](build.gradle), [app/build.gradle](app/build.gradle)) are also included (`minSdk 21`, `targetSdk 34`).

## Documentation

- [Architecture & Threading Model](docs/ARCHITECTURE.md)
- [SIP, SDP & RTP Protocol Details](docs/PROTOCOL.md)

## License

[MIT](LICENSE)
