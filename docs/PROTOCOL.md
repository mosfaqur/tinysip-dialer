# SIP, SDP & RTP Protocol Details

## SIP Signaling (`SipClient` / `SipMessage`)

- **Methods Handled**:
  - Outbound: `REGISTER`, `INVITE`, `ACK`, `CANCEL`, `BYE`, `INFO`, `MESSAGE`
  - Inbound: `INVITE`, `re-INVITE`, `ACK`, `CANCEL`, `BYE`, `OPTIONS` (`200 OK`), `NOTIFY` (`200 OK`), `INFO` (`200 OK`), `MESSAGE` (`200 OK`, or `403 Forbidden` in Outgoing Only mode)
- **Compact Headers**: Expands RFC 3261 compact forms (`v`, `f`, `t`, `i`, `m`, `c`, `l`, `k`, `e`, `s`) on parse.
- **TCP/TLS Stream Framing**: Parses header terminator `\r\n\r\n` (ignoring leading `\r\n` keep-alives) and reads exact `Content-Length` bytes for the SDP/message body.
- **Authentication (`SipAuth`)**: Supports `WWW-Authenticate` (`401`) and `Proxy-Authenticate` (`407`) Digest challenges with `MD5`, `MD5-SESS`, `SHA-256`, and `qop=auth`.

## Registration Modes

| Mode | `REGISTER` Sent | Periodic Refresh & CRLF Keep-Alive | Incoming `INVITE` / `MESSAGE` | Idle Socket |
| :--- | :--- | :--- | :--- | :--- |
| Standard | Yes (`Expires` configurable, refreshed at 75%) | Yes | Accepted (`INVITE` rings; `MESSAGE` replies `200 OK`) | Open |
| Outgoing Only | No (`Expires: 0` sent if switching from registered) | Disabled | Rejected (`486 Busy Here` / `403 Forbidden`) | Closed |

## SIP Messaging (RFC 3428)

- **Outbound**: `SipClient.sendSms()` transmits a `MESSAGE` request (`Content-Type: text/plain; charset=utf-8`), handles `401`/`407` Digest authentication challenges, marks delivery success on `2xx` (`10s` transaction timeout otherwise), and closes the temporary socket in Outgoing Only mode once complete.
- **Inbound**: Unsolicited `MESSAGE` requests with `text/*` (or empty `Content-Type` and non-empty body) reply `200 OK` and persist to `SmsRecord` history with a notification on `tinysip_sms`.

## SDP & Media (`Sdp` / `RtpSession` / `G711`)

- **Supported Codecs**:
  - `PCMU/8000` (Payload Type `0`, μ-law)
  - `PCMA/8000` (Payload Type `8`, A-law)
  - `telephone-event/8000` (Payload Type `101`, `fmtp:101 0-16`)
- **Codec Preference**: Ordered in `m=audio` per account setting (`PCMU` or `PCMA` first); media-level `c=IN IP4` overrides session-level `c=`.
- **DTMF**: In-call digits send 6 RFC 4733 RTP event packets (3 tone duration steps + 3 `E`-bit end packets) on the active `RtpSession`, with `SIP INFO` (`application/dtmf-relay`) fallback.
- **Hold**: Local hold sends `re-INVITE` with `a=sendonly` and pauses RTP TX/RX until `a=sendrecv`.

## NAT Traversal

1. **Local Route Discovery**: Probes kernel route selection via UDP `connect()` to resolve the active Wi-Fi/cellular IPv4 address.
2. **STUN (Optional)**: If configured, `StunClient` sends an RFC 5389 Binding Request on the *exact* bound SIP/RTP `DatagramSocket` to discover `XOR-MAPPED-ADDRESS` (falling back to `MAPPED-ADDRESS`).
3. **Symmetric Signaling**: Inspects `Via` `received=` and `rport=` parameters in server responses to update the advertised `Contact` address.
