package com.tinysip.dialer.sip;

import com.tinysip.dialer.model.SipAccount;
import com.tinysip.dialer.rtp.RtpSession;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight RFC 3261 SIP UA supporting REGISTER, INVITE, CANCEL, BYE, OPTIONS,
 * Digest auth (MD5/SHA-256), Hold/re-INVITE, and RFC 4733 / SIP INFO DTMF.
 */
public final class SipClient implements SipTransport.Listener {
    public enum RegState {
        UNREGISTERED,
        REGISTERING,
        REGISTERED,
        OUTGOING_ONLY,
        ERROR
    }

    public enum CallState {
        IDLE,
        CALLING,
        RINGING_OUT,
        RINGING_IN,
        IN_CALL
    }

    public interface Listener {
        void onRegistrationChanged(RegState state, String detail);
        void onCallStateChanged(CallState state, String peerDisplay, String peerUri, String detail);
        void onSmsReceived(String peerDisplay, String peerUri, String body);
        void onSmsStatusChanged(long smsId, boolean delivered, String detail);
        void onLog(String line);
    }

    private static final String USER_AGENT = "TinySip/1.0";
    private static final String ALLOW = "INVITE, ACK, CANCEL, BYE, OPTIONS, INFO, MESSAGE";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Listener listener;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "TinySip-Timer");
        t.setDaemon(true);
        return t;
    });

    private SipAccount account;
    private SipTransport transport;
    private volatile boolean closed = false;
    private volatile RegState regState = RegState.UNREGISTERED;
    private volatile CallState callState = CallState.IDLE;

    // Registration state
    private String regCallId;
    private String regLocalTag;
    private int regCSeq = 1;
    private int regAuthRetries = 0;
    private ScheduledFuture<?> regRefreshTask;
    private ScheduledFuture<?> keepAliveTask;

    // Active call dialog state
    private CallDialog call;
    private RtpSession rtpSession;
    private final Map<String, PendingSms> pendingSms = new HashMap<>();

    private static final class PendingSms {
        long smsId;
        String callId;
        String localTag;
        String targetUri;
        String body;
        int cseq = 1;
        int authRetries = 0;
    }

    private static final class CallDialog {
        String callId;
        String localTag;
        String remoteTag;
        String peerDisplay;
        String peerUri;
        String remoteTarget;
        int localCSeq = 1;
        int inviteAuthRetries = 0;
        boolean incoming;
        boolean onHold;
        boolean muted;
        List<String> routeSet = new ArrayList<>();
        SipMessage pendingInvite;       // Outgoing INVITE (for auth retry / CANCEL)
        SipMessage incomingInvite;      // Incoming INVITE (for 200 OK / 486 / 487)
        Sdp remoteSdp;
    }

    public SipClient(Listener listener) {
        this.listener = listener;
    }

    public RegState getRegState() {
        return regState;
    }

    public CallState getCallState() {
        return callState;
    }

    public synchronized void startRegister(SipAccount acc) {
        this.account = acc;
        if (acc == null || !acc.isConfigured()) {
            setRegState(RegState.ERROR, "Account not configured");
            return;
        }
        if (acc.outgoingOnly) {
            setOutgoingOnly(acc);
            return;
        }
        cancelRegTimers();
        regCallId = randomHex(16) + "@" + acc.server;
        regLocalTag = randomHex(8);
        regCSeq = 1;
        regAuthRetries = 0;
        setRegState(RegState.REGISTERING, acc.username + "@" + acc.server);

        postTask(() -> {
            try {
                ensureTransport();
                sendRegister(null, false, acc.registerExpires);
            } catch (Exception e) {
                log("Register error: " + e.getMessage());
                setRegState(RegState.ERROR, e.getMessage());
            }
        });
    }

    public synchronized void unregister() {
        cancelRegTimers();
        String unregLabel = (account != null && account.isConfigured())
                ? (account.username + "@" + account.server) : "Not configured";
        if (transport == null || !transport.isOpen() || account == null || regState == RegState.UNREGISTERED) {
            closeTransport();
            setRegState(RegState.UNREGISTERED, unregLabel);
            return;
        }
        postTask(() -> {
            try {
                sendRegister(null, false, 0);
            } catch (Exception ignored) {
            }
            closeTransport();
            setRegState(RegState.UNREGISTERED, unregLabel);
        });
    }

    public synchronized void setOutgoingOnly(SipAccount acc) {
        this.account = acc;
        cancelRegTimers();
        if (acc == null || !acc.isConfigured()) {
            closeTransport();
            setRegState(RegState.ERROR, "Account not configured");
            return;
        }
        final String label = acc.username + "@" + acc.server;
        if (transport != null && transport.isOpen()
                && (regState == RegState.REGISTERED || regState == RegState.REGISTERING)) {
            postTask(() -> {
                try {
                    sendRegister(null, false, 0);
                } catch (Exception ignored) {
                }
                if (callState == CallState.IDLE) {
                    closeTransport();
                }
                setRegState(RegState.OUTGOING_ONLY, label);
            });
            return;
        }
        if (callState == CallState.IDLE) {
            closeTransport();
        }
        setRegState(RegState.OUTGOING_ONLY, label);
    }

    public synchronized void makeCall(SipAccount acc, String rawTarget) {
        if (callState != CallState.IDLE) {
            log("Already in a call");
            return;
        }
        if (acc == null || !acc.isConfigured()) {
            listener.onCallStateChanged(CallState.IDLE, "", "", "Configure SIP account first");
            return;
        }
        this.account = acc;
        String targetUri = normalizeTargetUri(rawTarget, acc);
        String peerDisp = SipMessage.extractDisplayOrUser(targetUri);

        CallDialog d = new CallDialog();
        d.callId = randomHex(16) + "@" + acc.server;
        d.localTag = randomHex(8);
        d.peerUri = targetUri;
        d.peerDisplay = peerDisp;
        d.remoteTarget = targetUri;
        d.incoming = false;
        this.call = d;
        setCallState(CallState.CALLING, peerDisp, targetUri, "Dialing...");

        postTask(() -> {
            try {
                ensureTransport();
                rtpSession = new RtpSession(transport.getLocalIp(), acc.stunServer, acc.stunPort);
                String sdp = Sdp.buildOffer(
                        rtpSession.getAdvertisedIp(),
                        rtpSession.getAdvertisedPort(),
                        acc.preferredCodec,
                        "sendrecv");
                SipMessage inv = buildInvite(d, sdp, null, false);
                d.pendingInvite = inv;
                sendSip(inv, null);
            } catch (Exception e) {
                log("Call start failed: " + e.getMessage());
                cleanupCall("Call failed: " + e.getMessage());
            }
        });
    }

    public synchronized void answerCall() {
        CallDialog d = this.call;
        if (d == null || callState != CallState.RINGING_IN || d.incomingInvite == null) return;
        postTask(() -> {
            try {
                ensureTransport();
                rtpSession = new RtpSession(transport.getLocalIp(), account.stunServer, account.stunPort);
                String sdpBody;
                int chosenPt = SipAccount.CODEC_PCMA.equalsIgnoreCase(account.preferredCodec) ? 8 : 0;
                int dtmfPt = 101;
                if (d.remoteSdp != null) {
                    chosenPt = d.remoteSdp.chosenPayloadType;
                    dtmfPt = d.remoteSdp.telephoneEventPt;
                    sdpBody = Sdp.buildAnswer(
                            rtpSession.getAdvertisedIp(),
                            rtpSession.getAdvertisedPort(),
                            chosenPt,
                            dtmfPt,
                            "sendrecv");
                    rtpSession.startOrUpdate(
                            d.remoteSdp.remoteIp,
                            d.remoteSdp.remotePort,
                            chosenPt,
                            dtmfPt,
                            true,
                            true);
                } else {
                    sdpBody = Sdp.buildOffer(
                            rtpSession.getAdvertisedIp(),
                            rtpSession.getAdvertisedPort(),
                            account.preferredCodec,
                            "sendrecv");
                }

                SipMessage ok = buildResponseFromRequest(d.incomingInvite, 200, "OK", d.localTag);
                ok.setHeader("Contact", buildContactHeader());
                ok.setHeader("Content-Type", "application/sdp");
                ok.body = sdpBody;
                sendSip(ok, d.incomingInvite);
                setCallState(CallState.IN_CALL, d.peerDisplay, d.peerUri, "Connected");
            } catch (Exception e) {
                log("Answer failed: " + e.getMessage());
                cleanupCall("Answer failed");
            }
        });
    }

    public synchronized void hangup() {
        CallDialog d = this.call;
        if (d == null) return;
        CallState current = callState;
        postTask(() -> {
            try {
                if (current == CallState.RINGING_IN && d.incomingInvite != null) {
                    SipMessage busy = buildResponseFromRequest(d.incomingInvite, 486, "Busy Here", d.localTag);
                    sendSip(busy, d.incomingInvite);
                } else if ((current == CallState.CALLING || current == CallState.RINGING_OUT) && d.pendingInvite != null) {
                    SipMessage cancel = buildCancel(d.pendingInvite);
                    sendSip(cancel, null);
                } else if (current == CallState.IN_CALL) {
                    SipMessage bye = buildInDialogRequest(d, "BYE");
                    sendSip(bye, null);
                }
            } catch (Exception e) {
                log("Hangup error: " + e.getMessage());
            }
            cleanupCall("Call ended");
        });
    }

    public synchronized void setMuted(boolean muted) {
        if (call != null) call.muted = muted;
        if (rtpSession != null) rtpSession.setMuted(muted);
    }

    public synchronized void setHold(boolean hold) {
        CallDialog d = this.call;
        if (d == null || callState != CallState.IN_CALL || rtpSession == null) return;
        d.onHold = hold;
        rtpSession.setDirection(!hold, !hold);
        postTask(() -> {
            try {
                String dir = hold ? "sendonly" : "sendrecv";
                int pt = d.remoteSdp != null ? d.remoteSdp.chosenPayloadType : 0;
                int telPt = d.remoteSdp != null ? d.remoteSdp.telephoneEventPt : 101;
                String sdp = Sdp.buildAnswer(
                        rtpSession.getAdvertisedIp(),
                        rtpSession.getAdvertisedPort(),
                        pt,
                        telPt,
                        dir);
                SipMessage reInvite = buildInDialogRequest(d, "INVITE");
                reInvite.setHeader("Content-Type", "application/sdp");
                reInvite.body = sdp;
                sendSip(reInvite, null);
            } catch (Exception e) {
                log("Hold re-INVITE error: " + e.getMessage());
            }
        });
    }

    public synchronized void sendDtmf(char digit) {
        if (callState != CallState.IN_CALL) return;
        if (rtpSession != null) {
            rtpSession.queueDtmf(digit);
            return;
        }
        CallDialog d = this.call;
        if (d != null) {
            postTask(() -> {
                try {
                    SipMessage info = buildInDialogRequest(d, "INFO");
                    info.setHeader("Content-Type", "application/dtmf-relay");
                    info.body = "Signal=" + digit + "\r\nDuration=160\r\n";
                    sendSip(info, null);
                } catch (Exception ignored) {
                }
            });
        }
    }

    public synchronized void sendSms(SipAccount acc, long smsId, String rawTarget, String body) {
        if (acc == null || !acc.isConfigured()) {
            listener.onSmsStatusChanged(smsId, false, "Configure SIP account first");
            return;
        }
        if (rawTarget == null || rawTarget.trim().isEmpty() || body == null || body.isEmpty()) {
            listener.onSmsStatusChanged(smsId, false, "Empty recipient or message");
            return;
        }
        this.account = acc;
        final PendingSms p = new PendingSms();
        p.smsId = smsId;
        p.callId = randomHex(16) + "@" + acc.server;
        p.localTag = randomHex(8);
        p.targetUri = normalizeTargetUri(rawTarget, acc);
        p.body = body;

        postTask(() -> {
            pendingSms.put(p.callId, p);
            try {
                ensureTransport();
                sendSipSms(p, null, false);
                scheduler.schedule(() -> {
                    PendingSms timedOut = pendingSms.remove(p.callId);
                    if (timedOut != null) {
                        listener.onSmsStatusChanged(timedOut.smsId, false, "Timeout");
                        maybeCloseIdleOutgoingTransport();
                    }
                }, 10, TimeUnit.SECONDS);
            } catch (Exception e) {
                pendingSms.remove(p.callId);
                log("SMS error: " + e.getMessage());
                listener.onSmsStatusChanged(p.smsId, false, e.getMessage());
                maybeCloseIdleOutgoingTransport();
            }
        });
    }

    public synchronized void shutdown() {
        closed = true;
        if (rtpSession != null) {
            rtpSession.stop();
            rtpSession = null;
        }
        cancelRegTimers();
        closeTransport();
        scheduler.shutdownNow();
    }

    private void postTask(Runnable r) {
        if (closed || scheduler.isShutdown()) return;
        try {
            scheduler.execute(r);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
        }
    }

    // --- SipTransport.Listener ---

    @Override
    public void onMessageReceived(SipMessage msg, String remoteIp, int remotePort) {
        postTask(() -> handleIncomingMessage(msg, remoteIp, remotePort));
    }

    @Override
    public void onTransportError(String reason) {
        postTask(() -> {
            log("Transport error: " + reason);
            if (callState != CallState.IDLE) {
                cleanupCall("Connection lost");
            }
            if (regState == RegState.REGISTERED || regState == RegState.REGISTERING) {
                setRegState(RegState.ERROR, reason);
            }
        });
    }

    private void handleIncomingMessage(SipMessage msg, String remoteIp, int remotePort) {
        if (msg.isRequest) {
            handleRequest(msg);
        } else {
            handleResponse(msg);
        }
    }

    private void handleRequest(SipMessage req) {
        String method = req.method;
        log("<< " + method + " " + req.requestUri);

        if ("OPTIONS".equals(method)) {
            SipMessage ok = buildResponseFromRequest(req, 200, "OK", randomHex(6));
            ok.setHeader("Allow", ALLOW);
            ok.setHeader("Accept", "application/sdp");
            sendQuietly(ok, req);
            return;
        }

        if ("INVITE".equals(method)) {
            handleIncomingInvite(req);
            return;
        }

        if ("ACK".equals(method)) {
            CallDialog d = this.call;
            if (d != null && d.callId.equals(req.getCallId()) && d.remoteSdp == null && req.body != null && !req.body.isEmpty()) {
                Sdp parsed = Sdp.parse(req.body, account.preferredCodec);
                if (parsed != null && rtpSession != null) {
                    d.remoteSdp = parsed;
                    rtpSession.startOrUpdate(parsed.remoteIp, parsed.remotePort,
                            parsed.chosenPayloadType, parsed.telephoneEventPt, true, true);
                }
            }
            return;
        }

        if ("CANCEL".equals(method)) {
            CallDialog d = this.call;
            if (d != null && d.callId.equals(req.getCallId())) {
                SipMessage okCancel = buildResponseFromRequest(req, 200, "OK", d.localTag);
                sendQuietly(okCancel, req);
                if (callState == CallState.RINGING_IN && d.incomingInvite != null) {
                    SipMessage term = buildResponseFromRequest(d.incomingInvite, 487, "Request Terminated", d.localTag);
                    sendQuietly(term, d.incomingInvite);
                    cleanupCall("Caller cancelled");
                }
            } else {
                sendQuietly(buildResponseFromRequest(req, 481, "Call/Transaction Does Not Exist", randomHex(6)), req);
            }
            return;
        }

        if ("BYE".equals(method)) {
            CallDialog d = this.call;
            if (d != null && d.callId.equals(req.getCallId())) {
                SipMessage ok = buildResponseFromRequest(req, 200, "OK", d.localTag);
                sendQuietly(ok, req);
                cleanupCall("Remote hangup");
            } else {
                sendQuietly(buildResponseFromRequest(req, 481, "Call/Transaction Does Not Exist", randomHex(6)), req);
            }
            return;
        }

        if ("NOTIFY".equals(method) || "INFO".equals(method)) {
            sendQuietly(buildResponseFromRequest(req, 200, "OK", randomHex(6)), req);
            return;
        }

        if ("MESSAGE".equals(method)) {
            if (account != null && account.outgoingOnly) {
                sendQuietly(buildResponseFromRequest(req, 403, "Forbidden", randomHex(6)), req);
                return;
            }
            sendQuietly(buildResponseFromRequest(req, 200, "OK", randomHex(6)), req);
            String ct = req.getHeader("content-type");
            boolean isText = (ct == null || ct.trim().isEmpty()
                    || ct.toLowerCase(Locale.US).startsWith("text/"));
            if (isText && req.body != null && !req.body.trim().isEmpty()) {
                String disp = SipMessage.extractDisplayOrUser(req.getHeader("from"));
                String uri = SipMessage.extractAngleUri(req.getHeader("from"));
                listener.onSmsReceived(disp, uri != null ? uri : disp, req.body);
            }
            return;
        }

        sendQuietly(buildResponseFromRequest(req, 501, "Not Implemented", randomHex(6)), req);
    }

    private void handleIncomingInvite(SipMessage req) {
        String callId = req.getCallId();
        CallDialog d = this.call;

        // Re-INVITE within active dialog (e.g., hold/unhold or session refresh)
        if (d != null && d.callId.equals(callId) && callState == CallState.IN_CALL) {
            Sdp parsed = Sdp.parse(req.body, account.preferredCodec);
            if (parsed != null && rtpSession != null) {
                d.remoteSdp = parsed;
                boolean rx = !"recvonly".equals(parsed.direction) && !"inactive".equals(parsed.direction);
                boolean tx = !"sendonly".equals(parsed.direction) && !"inactive".equals(parsed.direction);
                String ansDir = (tx && rx) ? "sendrecv" : (tx ? "sendonly" : (rx ? "recvonly" : "inactive"));
                rtpSession.startOrUpdate(parsed.remoteIp, parsed.remotePort,
                        parsed.chosenPayloadType, parsed.telephoneEventPt, tx && !d.onHold, rx && !d.onHold);
                SipMessage ok = buildResponseFromRequest(req, 200, "OK", d.localTag);
                ok.setHeader("Contact", buildContactHeader());
                ok.setHeader("Content-Type", "application/sdp");
                ok.body = Sdp.buildAnswer(rtpSession.getAdvertisedIp(), rtpSession.getAdvertisedPort(),
                        parsed.chosenPayloadType, parsed.telephoneEventPt, ansDir);
                sendQuietly(ok, req);
            } else {
                sendQuietly(buildResponseFromRequest(req, 200, "OK", d.localTag), req);
            }
            return;
        }

        if (callState != CallState.IDLE || (account != null && account.outgoingOnly)) {
            sendQuietly(buildResponseFromRequest(req, 486, "Busy Here", randomHex(6)), req);
            return;
        }

        CallDialog nd = new CallDialog();
        nd.callId = callId;
        nd.localTag = randomHex(8);
        nd.remoteTag = SipMessage.extractTag(req.getHeader("from"));
        nd.peerDisplay = SipMessage.extractDisplayOrUser(req.getHeader("from"));
        nd.peerUri = SipMessage.extractAngleUri(req.getHeader("from"));
        String contact = SipMessage.extractAngleUri(req.getHeader("contact"));
        nd.remoteTarget = (contact != null && !contact.isEmpty()) ? contact : nd.peerUri;
        nd.incoming = true;
        nd.incomingInvite = req;
        nd.remoteSdp = Sdp.parse(req.body, account.preferredCodec);

        List<String> rrs = req.getHeaders("record-route");
        if (!rrs.isEmpty()) {
            nd.routeSet.addAll(rrs);
        }

        this.call = nd;
        sendQuietly(buildResponseFromRequest(req, 100, "Trying", nd.localTag), req);
        SipMessage ringing = buildResponseFromRequest(req, 180, "Ringing", nd.localTag);
        ringing.setHeader("Contact", buildContactHeader());
        sendQuietly(ringing, req);

        setCallState(CallState.RINGING_IN, nd.peerDisplay, nd.peerUri, "Incoming call");
    }

    private void handleResponse(SipMessage res) {
        String cseqMethod = res.getCSeqMethod();
        int code = res.statusCode;
        log("<< " + code + " " + res.reasonPhrase + " (" + cseqMethod + ")");

        // Learn NAT mapping from Via received/rport if provided
        String via = res.getHeader("via");
        if (via != null && transport != null) {
            String received = SipMessage.extractReceived(via);
            int rport = SipMessage.extractRport(via);
            if (received != null || rport > 0) {
                transport.updateMappedAddress(received, rport);
            }
        }

        if ("REGISTER".equals(cseqMethod)) {
            handleRegisterResponse(res);
        } else if ("INVITE".equals(cseqMethod)) {
            handleInviteResponse(res);
        } else if ("MESSAGE".equals(cseqMethod)) {
            handleMessageResponse(res);
        }
    }

    private void handleMessageResponse(SipMessage res) {
        PendingSms p = pendingSms.get(res.getCallId());
        if (p == null) return;
        int code = res.statusCode;
        if (code == 100) return;

        if (code == 401 || code == 407) {
            if (p.authRetries >= 2) {
                pendingSms.remove(p.callId);
                listener.onSmsStatusChanged(p.smsId, false, "Auth failed (" + code + ")");
                maybeCloseIdleOutgoingTransport();
                return;
            }
            p.authRetries++;
            boolean proxy = (code == 407);
            String challenge = res.getHeader(proxy ? "proxy-authenticate" : "www-authenticate");
            String auth = SipAuth.buildAuthorization(
                    challenge, "MESSAGE", p.targetUri,
                    account.getEffectiveAuthUser(), account.password, randomHex(8));
            if (auth == null) {
                pendingSms.remove(p.callId);
                listener.onSmsStatusChanged(p.smsId, false, "Unsupported auth");
                maybeCloseIdleOutgoingTransport();
                return;
            }
            p.cseq++;
            try {
                sendSipSms(p, auth, proxy);
            } catch (Exception e) {
                pendingSms.remove(p.callId);
                listener.onSmsStatusChanged(p.smsId, false, e.getMessage());
                maybeCloseIdleOutgoingTransport();
            }
            return;
        }

        pendingSms.remove(p.callId);
        if (code >= 200 && code < 300) {
            listener.onSmsStatusChanged(p.smsId, true, code + " " + res.reasonPhrase);
        } else {
            listener.onSmsStatusChanged(p.smsId, false, code + " " + res.reasonPhrase);
        }
        maybeCloseIdleOutgoingTransport();
    }

    private void sendSipSms(PendingSms p, String authHeader, boolean proxyAuth) throws Exception {
        SipMessage msg = SipMessage.newRequest("MESSAGE", p.targetUri);
        msg.addHeader("Via", buildViaHeader());
        msg.setHeader("Max-Forwards", "70");
        msg.setHeader("From", buildLocalAddressHeader(p.localTag));
        msg.setHeader("To", "<" + p.targetUri + ">");
        msg.setHeader("Call-ID", p.callId);
        msg.setHeader("CSeq", p.cseq + " MESSAGE");
        msg.setHeader("User-Agent", USER_AGENT);
        if (authHeader != null) {
            msg.setHeader(proxyAuth ? "Proxy-Authorization" : "Authorization", authHeader);
        }
        msg.setHeader("Content-Type", "text/plain; charset=utf-8");
        msg.body = p.body;
        sendSip(msg, null);
    }

    private void maybeCloseIdleOutgoingTransport() {
        if (account != null && account.outgoingOnly
                && regState == RegState.OUTGOING_ONLY
                && callState == CallState.IDLE
                && pendingSms.isEmpty()) {
            closeTransport();
        }
    }

    private void handleRegisterResponse(SipMessage res) {
        if (!res.getCallId().equals(regCallId)) return;
        int code = res.statusCode;

        if (code == 100) return;

        if (code == 401 || code == 407) {
            if (regAuthRetries >= 2) {
                setRegState(RegState.ERROR, "Auth failed (" + code + ")");
                return;
            }
            regAuthRetries++;
            boolean proxy = (code == 407);
            String challenge = res.getHeader(proxy ? "proxy-authenticate" : "www-authenticate");
            String auth = SipAuth.buildAuthorization(
                    challenge, "REGISTER",
                    "sip:" + account.server,
                    account.getEffectiveAuthUser(), account.password, randomHex(8));
            if (auth == null) {
                setRegState(RegState.ERROR, "Unsupported auth scheme");
                return;
            }
            regCSeq++;
            try {
                sendRegister(auth, proxy, account.registerExpires);
            } catch (Exception e) {
                setRegState(RegState.ERROR, e.getMessage());
            }
            return;
        }

        if (code >= 200 && code < 300) {
            regAuthRetries = 0;
            int exp = res.getExpires(account.registerExpires);
            if (exp == 0) {
                setRegState(RegState.UNREGISTERED, account.username + "@" + account.server);
                return;
            }
            setRegState(RegState.REGISTERED, account.username + "@" + account.server);
            scheduleRegRefresh(exp);
            return;
        }

        setRegState(RegState.ERROR, code + " " + res.reasonPhrase);
    }

    private void handleInviteResponse(SipMessage res) {
        CallDialog d = this.call;
        if (d == null || !d.callId.equals(res.getCallId())) return;
        int code = res.statusCode;

        if (code == 100) return;

        if (code == 180 || code == 183) {
            String toTag = SipMessage.extractTag(res.getHeader("to"));
            if (toTag != null) d.remoteTag = toTag;
            if (callState == CallState.CALLING) {
                setCallState(CallState.RINGING_OUT, d.peerDisplay, d.peerUri,
                        code == 180 ? "Ringing..." : "Session progress...");
            }
            if (code == 183 && res.body != null && !res.body.isEmpty() && rtpSession != null) {
                Sdp early = Sdp.parse(res.body, account.preferredCodec);
                if (early != null) {
                    d.remoteSdp = early;
                    rtpSession.startOrUpdate(early.remoteIp, early.remotePort,
                            early.chosenPayloadType, early.telephoneEventPt, false, true);
                }
            }
            return;
        }

        if (code == 401 || code == 407) {
            sendAckForResponse(d, res);
            if (d.inviteAuthRetries >= 2 || d.pendingInvite == null) {
                cleanupCall("Authentication failed (" + code + ")");
                return;
            }
            d.inviteAuthRetries++;
            boolean proxy = (code == 407);
            String challenge = res.getHeader(proxy ? "proxy-authenticate" : "www-authenticate");
            String auth = SipAuth.buildAuthorization(
                    challenge, "INVITE", d.peerUri,
                    account.getEffectiveAuthUser(), account.password, randomHex(8));
            if (auth == null) {
                cleanupCall("Unsupported auth scheme");
                return;
            }
            try {
                SipMessage reInv = buildInvite(d, d.pendingInvite.body, auth, proxy);
                d.pendingInvite = reInv;
                sendSip(reInv, null);
            } catch (Exception e) {
                cleanupCall("Auth retry failed");
            }
            return;
        }

        if (code >= 200 && code < 300) {
            String toTag = SipMessage.extractTag(res.getHeader("to"));
            if (toTag != null) d.remoteTag = toTag;
            String contact = SipMessage.extractAngleUri(res.getHeader("contact"));
            if (contact != null && !contact.isEmpty()) d.remoteTarget = contact;

            d.routeSet.clear();
            List<String> rrs = res.getHeaders("record-route");
            if (!rrs.isEmpty()) {
                d.routeSet.addAll(rrs);
                Collections.reverse(d.routeSet);
            }

            sendAckForResponse(d, res);

            Sdp sdp = Sdp.parse(res.body, account.preferredCodec);
            if (sdp != null && rtpSession != null) {
                d.remoteSdp = sdp;
                boolean rx = !"recvonly".equals(sdp.direction) && !"inactive".equals(sdp.direction);
                boolean tx = !"sendonly".equals(sdp.direction) && !"inactive".equals(sdp.direction);
                rtpSession.startOrUpdate(sdp.remoteIp, sdp.remotePort,
                        sdp.chosenPayloadType, sdp.telephoneEventPt, tx && !d.onHold, rx && !d.onHold);
            }
            if (callState != CallState.IN_CALL) {
                setCallState(CallState.IN_CALL, d.peerDisplay, d.peerUri, "Connected");
            }
            return;
        }

        // 3xx - 6xx failure
        sendAckForResponse(d, res);
        cleanupCall(code + " " + res.reasonPhrase);
    }

    // --- Message Builders ---

    private void sendRegister(String authHeader, boolean proxyAuth, int expires) throws Exception {
        SipMessage msg = SipMessage.newRequest("REGISTER", "sip:" + account.server);
        msg.addHeader("Via", buildViaHeader());
        msg.setHeader("Max-Forwards", "70");
        msg.setHeader("From", buildLocalAddressHeader(regLocalTag));
        msg.setHeader("To", "<" + account.getAor() + ">");
        msg.setHeader("Call-ID", regCallId);
        msg.setHeader("CSeq", regCSeq + " REGISTER");
        msg.setHeader("Contact", buildContactHeader() + ";expires=" + expires);
        msg.setHeader("Expires", String.valueOf(expires));
        msg.setHeader("Allow", ALLOW);
        msg.setHeader("User-Agent", USER_AGENT);
        if (authHeader != null) {
            msg.setHeader(proxyAuth ? "Proxy-Authorization" : "Authorization", authHeader);
        }
        sendSip(msg, null);
    }

    private SipMessage buildInvite(CallDialog d, String sdpBody, String authHeader, boolean proxyAuth) {
        d.localCSeq++;
        SipMessage msg = SipMessage.newRequest("INVITE", d.peerUri);
        msg.addHeader("Via", buildViaHeader());
        msg.setHeader("Max-Forwards", "70");
        msg.setHeader("From", buildLocalAddressHeader(d.localTag));
        msg.setHeader("To", "<" + d.peerUri + ">");
        msg.setHeader("Call-ID", d.callId);
        msg.setHeader("CSeq", d.localCSeq + " INVITE");
        msg.setHeader("Contact", buildContactHeader());
        msg.setHeader("Allow", ALLOW);
        msg.setHeader("User-Agent", USER_AGENT);
        if (authHeader != null) {
            msg.setHeader(proxyAuth ? "Proxy-Authorization" : "Authorization", authHeader);
        }
        msg.setHeader("Content-Type", "application/sdp");
        msg.body = sdpBody;
        return msg;
    }

    private SipMessage buildInDialogRequest(CallDialog d, String method) {
        d.localCSeq++;
        String target = (d.remoteTarget != null && !d.remoteTarget.isEmpty()) ? d.remoteTarget : d.peerUri;
        SipMessage msg = SipMessage.newRequest(method, target);
        msg.addHeader("Via", buildViaHeader());
        msg.setHeader("Max-Forwards", "70");
        for (String rr : d.routeSet) {
            msg.addHeader("Route", rr);
        }
        msg.setHeader("From", buildLocalAddressHeader(d.localTag));
        String to = "<" + d.peerUri + ">";
        if (d.remoteTag != null) to += ";tag=" + d.remoteTag;
        msg.setHeader("To", to);
        msg.setHeader("Call-ID", d.callId);
        msg.setHeader("CSeq", d.localCSeq + " " + method);
        msg.setHeader("Contact", buildContactHeader());
        msg.setHeader("User-Agent", USER_AGENT);
        return msg;
    }

    private SipMessage buildCancel(SipMessage origInvite) {
        SipMessage cancel = SipMessage.newRequest("CANCEL", origInvite.requestUri);
        String topVia = origInvite.getHeader("via");
        if (topVia != null) cancel.addHeader("Via", topVia);
        cancel.setHeader("Max-Forwards", "70");
        cancel.setHeader("From", origInvite.getHeader("from"));
        cancel.setHeader("To", origInvite.getHeader("to"));
        cancel.setHeader("Call-ID", origInvite.getCallId());
        cancel.setHeader("CSeq", origInvite.getCSeqNumber() + " CANCEL");
        cancel.setHeader("User-Agent", USER_AGENT);
        return cancel;
    }

    private void sendAckForResponse(CallDialog d, SipMessage res) {
        int cseqNum = res.getCSeqNumber();
        boolean is2xx = res.statusCode >= 200 && res.statusCode < 300;
        String target = (is2xx && d.remoteTarget != null && !d.remoteTarget.isEmpty())
                ? d.remoteTarget : d.peerUri;
        SipMessage ack = SipMessage.newRequest("ACK", target);
        if (is2xx) {
            ack.addHeader("Via", buildViaHeader());
            for (String rr : d.routeSet) {
                ack.addHeader("Route", rr);
            }
        } else if (d.pendingInvite != null && d.pendingInvite.getHeader("via") != null) {
            ack.addHeader("Via", d.pendingInvite.getHeader("via"));
        } else {
            ack.addHeader("Via", buildViaHeader());
        }
        ack.setHeader("Max-Forwards", "70");
        ack.setHeader("From", buildLocalAddressHeader(d.localTag));
        String to = res.getHeader("to");
        ack.setHeader("To", to != null ? to : "<" + d.peerUri + ">");
        ack.setHeader("Call-ID", d.callId);
        ack.setHeader("CSeq", cseqNum + " ACK");
        ack.setHeader("User-Agent", USER_AGENT);
        sendQuietly(ack, null);
    }

    private SipMessage buildResponseFromRequest(SipMessage req, int status, String reason, String localTag) {
        SipMessage res = SipMessage.newResponse(status, reason);
        for (String via : req.getHeaders("via")) {
            res.addHeader("Via", via);
        }
        res.setHeader("From", req.getHeader("from"));
        String to = req.getHeader("to");
        if (to != null && SipMessage.extractTag(to) == null && status > 100 && localTag != null) {
            to = to + ";tag=" + localTag;
        }
        res.setHeader("To", to);
        res.setHeader("Call-ID", req.getCallId());
        res.setHeader("CSeq", req.getHeader("cseq"));
        res.setHeader("User-Agent", USER_AGENT);
        return res;
    }

    private String buildViaHeader() {
        String mode = transport.getMode();
        String ip = transport.getAdvertisedIp();
        int port = transport.getAdvertisedPort();
        String rport = SipAccount.TRANSPORT_UDP.equals(mode) ? ";rport" : "";
        return "SIP/2.0/" + mode + " " + ip + ":" + port + ";branch=z9hG4bK" + randomHex(12) + rport;
    }

    private String buildContactHeader() {
        String ip = transport.getAdvertisedIp();
        int port = transport.getAdvertisedPort();
        String mode = transport.getMode().toLowerCase(Locale.US);
        String transportParam = SipAccount.TRANSPORT_UDP.equalsIgnoreCase(mode) ? "" : ";transport=" + mode;
        return "<" + account.getScheme() + ":" + account.username + "@" + ip + ":" + port + transportParam + ">";
    }

    private String buildLocalAddressHeader(String tag) {
        String disp = account.getEffectiveDisplayName();
        return "\"" + disp.replace("\"", "") + "\" <" + account.getAor() + ">;tag=" + tag;
    }

    private void ensureTransport() throws Exception {
        if (transport != null && transport.isOpen()) return;
        transport = new SipTransport(account.transport, account.server, account.port, this);
        transport.open(account.stunServer, account.stunPort);
    }

    private void closeTransport() {
        if (transport != null) {
            transport.close();
            transport = null;
        }
    }

    private void sendSip(SipMessage msg, SipMessage inReplyTo) throws Exception {
        if (transport == null || !transport.isOpen()) throw new IllegalStateException("Transport not open");
        byte[] bytes = msg.toBytes();
        String label = msg.isRequest ? (msg.method + " " + msg.requestUri) : (msg.statusCode + " " + msg.reasonPhrase);
        log(">> " + label);
        transport.send(bytes);
    }

    private void sendQuietly(SipMessage msg, SipMessage inReplyTo) {
        try {
            sendSip(msg, inReplyTo);
        } catch (Exception e) {
            log("Send failed: " + e.getMessage());
        }
    }

    private void scheduleRegRefresh(int expiresSec) {
        if (regRefreshTask != null) regRefreshTask.cancel(false);
        if (keepAliveTask != null) keepAliveTask.cancel(false);

        int delaySec = Math.max(15, (expiresSec * 3) / 4);
        regRefreshTask = scheduler.schedule(() -> {
            if (account != null && account.isConfigured() && regState == RegState.REGISTERED) {
                regCSeq++;
                regAuthRetries = 0;
                try {
                    ensureTransport();
                    sendRegister(null, false, account.registerExpires);
                } catch (Exception e) {
                    setRegState(RegState.ERROR, e.getMessage());
                }
            }
        }, delaySec, TimeUnit.SECONDS);

        if (account != null && account.keepAliveSec > 0) {
            keepAliveTask = scheduler.scheduleAtFixedRate(() -> {
                if (transport != null && transport.isOpen() && regState == RegState.REGISTERED) {
                    transport.sendKeepAlive();
                }
            }, account.keepAliveSec, account.keepAliveSec, TimeUnit.SECONDS);
        }
    }

    private void cancelRegTimers() {
        if (regRefreshTask != null) {
            regRefreshTask.cancel(false);
            regRefreshTask = null;
        }
        if (keepAliveTask != null) {
            keepAliveTask.cancel(false);
            keepAliveTask = null;
        }
    }

    private void cleanupCall(String detail) {
        if (rtpSession != null) {
            rtpSession.stop();
            rtpSession = null;
        }
        CallDialog prev = this.call;
        this.call = null;
        if (account != null && account.outgoingOnly && regState == RegState.OUTGOING_ONLY) {
            closeTransport();
        }
        String disp = prev != null ? prev.peerDisplay : "";
        String uri = prev != null ? prev.peerUri : "";
        setCallState(CallState.IDLE, disp, uri, detail);
    }

    private void setRegState(RegState s, String detail) {
        this.regState = s;
        listener.onRegistrationChanged(s, detail);
    }

    private void setCallState(CallState s, String peerDisplay, String peerUri, String detail) {
        this.callState = s;
        listener.onCallStateChanged(s, peerDisplay, peerUri, detail);
    }

    private void log(String s) {
        listener.onLog(s);
    }

    private static String normalizeTargetUri(String raw, SipAccount acc) {
        String s = raw == null ? "" : raw.trim();
        if (s.startsWith("sip:") || s.startsWith("sips:")) return s;
        String scheme = acc.getScheme();
        if (s.contains("@")) return scheme + ":" + s;
        return scheme + ":" + s + "@" + acc.server;
    }

    private static String randomHex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte v : b) {
            sb.append(Character.forDigit((v >> 4) & 0xF, 16));
            sb.append(Character.forDigit(v & 0xF, 16));
        }
        return sb.toString();
    }
}
