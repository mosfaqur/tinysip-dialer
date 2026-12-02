# Architecture

TinySip is structured as four decoupled layers using only Android SDK classes (`android.*`, `java.*`, `javax.net.ssl.*`).

## Package Layout

```text
app/src/main/java/com/tinysip/dialer/
├── model/
│   ├── SipAccount.java          # Multi-account config + automatic legacy migration
│   ├── SipContact.java          # Contact model + local SIP contact persistence
│   ├── SmsRecord.java           # Base64-encoded RFC 3428 SMS history store
│   ├── ContactsHelper.java      # ContactsContract Phone/SIP loader (regex-free)
│   └── CallRecord.java          # Lightweight pipe-delimited call log (max 25)
├── sip/
│   ├── SipMessage.java          # RFC 3261 parser/serializer + compact headers
│   ├── SipAuth.java             # MD5 / SHA-256 Digest auth (401 / 407)
│   ├── Sdp.java                 # Offer/answer generator & parser
│   ├── StunClient.java          # Minimal RFC 5389 Binding Request client
│   ├── SipTransport.java        # UDP / TCP / TLS with Content-Length framing
│   └── SipClient.java           # Single-scheduler SIP UA state machine
├── rtp/
│   ├── G711.java                # ITU-T u-law / A-law encoder + 512B decode LUTs
│   └── RtpSession.java          # Full-duplex AudioRecord / AudioTrack RTP loop
├── service/
│   ├── SipService.java          # Multi-slot foreground service, audio/wake/wifi locks
│   ├── TelecomHelper.java       # PhoneAccount registration & Telecom bridge
│   └── SipConnectionService.java# Android ConnectionService for stock InCallUI
└── ui/
    ├── DialpadView.java         # Material You tonal pill T9 keypad
    ├── MainActivity.java        # Recents / Contacts / Messages / Keypad + In-Call screen
    └── SettingsActivity.java    # Multi-account list manager & account editor
```

## Concurrency & Resource Model

1. **SIP Signaling (`SipClient`)**:
   - Uses a single daemon `ScheduledExecutorService` (`TinySip-Timer`) for all state transitions, registration refreshes, and keep-alives.
   - Uses one blocking socket reader thread (`TinySip-UDP`, `TinySip-TCP`, or `TinySip-TLS`) that posts parsed messages back onto the scheduler — zero polling loops.
   - In **Outgoing calls only** mode (`outgoingOnly = true`), no idle socket or keep-alive timer runs between calls.

2. **RTP Media (`RtpSession`)**:
   - Two `THREAD_PRIORITY_URGENT_AUDIO` threads (`TinySip-RTP-TX`, `TinySip-RTP-RX`) operate on reusable `short[160]` and `byte[]` buffers for 20 ms 8 kHz frames to avoid GC pauses.
   - Attaches hardware `AcousticEchoCanceler` and `NoiseSuppressor` to `AudioRecord`'s audio session when available on the device.

3. **Background Lifecycle (`SipService`)**:
   - Runs as a foreground service (`dataSync` when idle, `dataSync|microphone` during active calls on API 30+).
   - Acquires `PARTIAL_WAKE_LOCK` and low-latency `WifiLock` strictly during active calls (`CALLING`, `RINGING_OUT`, `RINGING_IN`, `IN_CALL`) and releases them immediately on `IDLE`.
   - Listens to `ConnectivityManager.NetworkCallback` (API 24+) to re-register automatically on network transitions (skipped in outgoing-only mode).

4. **UI Performance (`MainActivity`)**:
   - Built programmatically with native platform views (no XML inflation overhead or AppCompat inflation).
   - Contacts are queried off the main thread on `ExecutorService` and rendered via a `ListView` + `ViewHolder` adapter (`ContactsAdapter`), pre-computing initials, avatar colors, and lowercase search strings in `SipContact`.

## Android Telecom / Stock Dialer Integration

`TelecomHelper` registers a `PhoneAccount` with `PhoneAccount.CAPABILITY_CALL_PROVIDER` supporting `sip` and `tel` URI schemes backed by `SipConnectionService`.

- **AOSP / Pixel**: Users can toggle **TinySip** on under *Phone → Settings → Calling accounts → All calling accounts*.
- **OEM ROM Note (e.g., ColorOS / Realme)**: Some vendor dialer overlays replace `PhoneAccountSettingsActivity` and hide the third-party `CallProvider` toggle. In that case, TinySip's built-in Phone UI handles calls directly, or the account can be toggled explicitly during development via `adb shell telecom set-phone-account-enabled com.tinysip.dialer/.service.SipConnectionService tinysip_call_provider 0`.
