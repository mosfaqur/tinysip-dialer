package com.tinysip.dialer;

import com.tinysip.dialer.model.SipAccount;
import com.tinysip.dialer.rtp.G711;
import com.tinysip.dialer.sip.Sdp;
import com.tinysip.dialer.sip.SipAuth;
import com.tinysip.dialer.sip.SipClient;
import com.tinysip.dialer.sip.SipMessage;
import com.tinysip.dialer.sip.SipTransport;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Host-JVM verification suite for G.711 codecs, SIP parser/serializer,
 * Digest auth, SDP negotiation, transport framing, and SipClient loopback.
 */
public final class SipStackTest {
    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAILED: " + msg);
        passed++;
    }

    public static void main(String[] args) throws Exception {
        testG711();
        testSipMessageParseAndBuild();
        testDigestAuth();
        testSdpOfferAnswer();
        testSipClientUdpLoopback();
        testSipClientTcpIncomingCall();
        testOutgoingOnlyCall();
        System.out.println("ALL " + passed + " ASSERTIONS PASSED");
    }

    private static void testG711() {
        short[] samples = {0, 100, -100, 1024, -1024, 8192, -8192, 24000, -24000};
        for (short s : samples) {
            short decU = G711.ulawToLinear(G711.linearToUlaw(s));
            short decA = G711.alawToLinear(G711.linearToAlaw(s));
            int tol = Math.max(64, Math.abs(s) / 10);
            check(Math.abs(decU - s) <= tol, "PCMU roundtrip mismatch for " + s + " -> " + decU);
            check(Math.abs(decA - s) <= tol, "PCMA roundtrip mismatch for " + s + " -> " + decA);
        }
        // Silence check
        check(Math.abs(G711.ulawToLinear(G711.linearToUlaw((short) 0))) <= 4, "PCMU zero");
        check(Math.abs(G711.alawToLinear(G711.linearToAlaw((short) 0))) <= 16, "PCMA zero");
    }

    private static void testSipMessageParseAndBuild() {
        String raw = "INVITE sip:1002@pbx.local SIP/2.0\r\n"
                + "v: SIP/2.0/UDP 10.0.0.5:5060;branch=z9hG4bKabc;received=203.0.113.5;rport=41234\r\n"
                + "f: \"Alice\" <sip:1001@pbx.local>;tag=t123\r\n"
                + "t: <sip:1002@pbx.local>\r\n"
                + "i: call-999@pbx.local\r\n"
                + "CSeq: 2 INVITE\r\n"
                + "m: <sip:1001@10.0.0.5:5060>\r\n"
                + "l: 5\r\n\r\nhello";

        SipMessage msg = SipMessage.parse(raw);
        check(msg != null && msg.isRequest, "Parsed INVITE request");
        check("INVITE".equals(msg.method), "Method INVITE");
        check("call-999@pbx.local".equals(msg.getCallId()), "Compact Call-ID");
        check("t123".equals(SipMessage.extractTag(msg.getHeader("from"))), "From tag");
        check("Alice".equals(SipMessage.extractDisplayOrUser(msg.getHeader("from"))), "From display name");
        check("203.0.113.5".equals(SipMessage.extractReceived(msg.getHeader("via"))), "Via received");
        check(41234 == SipMessage.extractRport(msg.getHeader("via")), "Via rport");
        check("INVITE".equals(msg.getCSeqMethod()) && msg.getCSeqNumber() == 2, "CSeq");
        check("hello".equals(msg.body), "Body");

        byte[] serialized = msg.toBytes();
        SipMessage reparsed = SipMessage.parse(new String(serialized, StandardCharsets.UTF_8));
        check(reparsed != null && "hello".equals(reparsed.body), "Roundtrip serialize/parse");
    }

    private static void testDigestAuth() {
        String challenge = "Digest realm=\"asterisk\", nonce=\"12345678\", algorithm=MD5, qop=\"auth\"";
        String auth = SipAuth.buildAuthorization(challenge, "REGISTER", "sip:pbx.local", "1001", "secret", "cn1");
        check(auth != null && auth.contains("username=\"1001\""), "Digest username");
        check(auth.contains("realm=\"asterisk\""), "Digest realm");
        check(auth.contains("qop=auth"), "Digest qop");
        check(auth.contains("response=\""), "Digest response");

        String shaChallenge = "Digest realm=\"test\", nonce=\"abc\", algorithm=SHA-256, qop=\"auth\"";
        String shaAuth = SipAuth.buildAuthorization(shaChallenge, "INVITE", "sip:1002@pbx.local", "1001", "secret", "cn2");
        check(shaAuth != null && shaAuth.contains("algorithm=SHA-256"), "SHA-256 Digest");
    }

    private static void testSdpOfferAnswer() {
        String offer = Sdp.buildOffer("192.168.1.50", 40000, SipAccount.CODEC_PCMA, "sendrecv");
        Sdp parsed = Sdp.parse(offer, SipAccount.CODEC_PCMA);
        check(parsed != null, "SDP parsed");
        check("192.168.1.50".equals(parsed.remoteIp), "SDP IP");
        check(40000 == parsed.remotePort, "SDP Port");
        check(8 == parsed.chosenPayloadType, "Preferred PCMA chosen");
        check(101 == parsed.telephoneEventPt, "DTMF PT 101");
        check("sendrecv".equals(parsed.direction), "SDP direction");

        // Media-level c= overrides session-level c=
        String multiC = "v=0\r\no=- 1 1 IN IP4 10.0.0.1\r\ns=-\r\nc=IN IP4 10.0.0.1\r\nt=0 0\r\n"
                + "m=audio 5000 RTP/AVP 0 101\r\nc=IN IP4 10.0.0.99\r\na=sendonly\r\n";
        Sdp parsed2 = Sdp.parse(multiC, SipAccount.CODEC_PCMA);
        check(parsed2 != null && "10.0.0.99".equals(parsed2.remoteIp), "Media-level c= override");
        check(0 == parsed2.chosenPayloadType, "Fallback to PCMU when only 0 offered");
        check("sendonly".equals(parsed2.direction), "Direction sendonly");
    }

    private static void testSipClientUdpLoopback() throws Exception {
        DatagramSocket server = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        int serverPort = server.getLocalPort();

        AtomicBoolean regAuthed = new AtomicBoolean(false);
        AtomicBoolean inviteAuthed = new AtomicBoolean(false);
        CountDownLatch byeReceived = new CountDownLatch(1);

        Thread serverThread = new Thread(() -> {
            byte[] buf = new byte[4096];
            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
            try {
                while (!server.isClosed()) {
                    server.receive(pkt);
                    String raw = new String(buf, 0, pkt.getLength(), StandardCharsets.UTF_8);
                    SipMessage req = SipMessage.parse(raw);
                    if (req == null || !req.isRequest) continue;

                    SipMessage resp = null;
                    if ("REGISTER".equals(req.method)) {
                        if (req.getHeader("authorization") == null) {
                            resp = SipMessage.newResponse(401, "Unauthorized");
                            resp.setHeader("WWW-Authenticate",
                                    "Digest realm=\"loopback\", nonce=\"n1\", algorithm=MD5, qop=\"auth\"");
                        } else {
                            regAuthed.set(true);
                            resp = SipMessage.newResponse(200, "OK");
                            resp.setHeader("Expires", "300");
                        }
                    } else if ("INVITE".equals(req.method)) {
                        if (req.getHeader("proxy-authorization") == null) {
                            resp = SipMessage.newResponse(407, "Proxy Authentication Required");
                            resp.setHeader("Proxy-Authenticate",
                                    "Digest realm=\"loopback\", nonce=\"n2\", algorithm=MD5, qop=\"auth\"");
                        } else {
                            inviteAuthed.set(true);
                            SipMessage ring = SipMessage.newResponse(180, "Ringing");
                            copyDialogHeaders(req, ring, "srvtag1");
                            server.send(new DatagramPacket(ring.toBytes(), ring.toBytes().length,
                                    pkt.getAddress(), pkt.getPort()));

                            resp = SipMessage.newResponse(200, "OK");
                            resp.setHeader("Contact", "<sip:1002@127.0.0.1:" + serverPort + ">");
                            resp.setHeader("Content-Type", "application/sdp");
                            resp.body = Sdp.buildAnswer("127.0.0.1", 49100, 0, 101, "sendrecv");
                        }
                    } else if ("BYE".equals(req.method)) {
                        resp = SipMessage.newResponse(200, "OK");
                        byeReceived.countDown();
                    }

                    if (resp != null) {
                        copyDialogHeaders(req, resp, "srvtag1");
                        byte[] out = resp.toBytes();
                        server.send(new DatagramPacket(out, out.length, pkt.getAddress(), pkt.getPort()));
                    }
                }
            } catch (Exception ignored) {
            }
        }, "MockSipServer");
        serverThread.setDaemon(true);
        serverThread.start();

        CountDownLatch regLatch = new CountDownLatch(1);
        CountDownLatch inCallLatch = new CountDownLatch(1);
        CountDownLatch idleAfterBye = new CountDownLatch(1);
        AtomicReference<SipClient.RegState> lastReg = new AtomicReference<>();

        SipClient client = new SipClient(new SipClient.Listener() {
            @Override
            public void onRegistrationChanged(SipClient.RegState state, String detail) {
                lastReg.set(state);
                if (state == SipClient.RegState.REGISTERED) regLatch.countDown();
            }

            @Override
            public void onCallStateChanged(SipClient.CallState state, String peerDisplay, String peerUri, String detail) {
                if (state == SipClient.CallState.IN_CALL) inCallLatch.countDown();
                if (state == SipClient.CallState.IDLE && "Call ended".equals(detail)) idleAfterBye.countDown();
            }

            @Override
            public void onLog(String line) {}
        });

        SipAccount acc = new SipAccount();
        acc.server = "127.0.0.1";
        acc.port = serverPort;
        acc.transport = SipAccount.TRANSPORT_UDP;
        acc.username = "1001";
        acc.password = "testpass";
        acc.keepAliveSec = 0;

        client.startRegister(acc);
        check(regLatch.await(5, TimeUnit.SECONDS), "SIP REGISTER completed");
        check(regAuthed.get(), "SIP REGISTER authenticated via 401 Digest");
        check(lastReg.get() == SipClient.RegState.REGISTERED, "RegState == REGISTERED");

        client.makeCall(acc, "1002");
        check(inCallLatch.await(5, TimeUnit.SECONDS), "SIP INVITE -> 407 -> 180 -> 200 OK reached IN_CALL");
        check(inviteAuthed.get(), "SIP INVITE authenticated via 407 Digest");

        client.hangup();
        check(byeReceived.await(5, TimeUnit.SECONDS), "SIP BYE sent to server");
        check(idleAfterBye.await(5, TimeUnit.SECONDS), "CallState returned to IDLE after hangup");

        client.shutdown();
        server.close();
    }

    private static void testSipClientTcpIncomingCall() throws Exception {
        ServerSocket ss = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        int tcpPort = ss.getLocalPort();

        CountDownLatch gotRegister = new CountDownLatch(1);
        CountDownLatch got180 = new CountDownLatch(1);
        CountDownLatch got200Invite = new CountDownLatch(1);
        CountDownLatch got200Bye = new CountDownLatch(1);
        AtomicReference<Socket> clientSockRef = new AtomicReference<>();

        Thread srvThread = new Thread(() -> {
            try (Socket s = ss.accept()) {
                clientSockRef.set(s);
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();
                byte[] buf = new byte[4096];
                StringBuilder acc = new StringBuilder();
                while (!s.isClosed()) {
                    int r = in.read(buf);
                    if (r == -1) break;
                    acc.append(new String(buf, 0, r, StandardCharsets.UTF_8));
                    String str = acc.toString();
                    int idx;
                    while ((idx = str.indexOf("\r\n\r\n")) >= 0) {
                        String head = str.substring(0, idx + 4);
                        int cl = 0;
                        for (String line : head.split("\r\n")) {
                            if (line.toLowerCase().startsWith("content-length:")) {
                                cl = Integer.parseInt(line.substring(15).trim());
                            }
                        }
                        if (str.length() < idx + 4 + cl) break;
                        String full = str.substring(0, idx + 4 + cl);
                        str = str.substring(idx + 4 + cl);
                        acc.setLength(0);
                        acc.append(str);

                        SipMessage m = SipMessage.parse(full);
                        if (m == null) continue;
                        if (m.isRequest && "REGISTER".equals(m.method)) {
                            SipMessage ok = SipMessage.newResponse(200, "OK");
                            copyDialogHeaders(m, ok, "tcptag");
                            ok.setHeader("Expires", "300");
                            out.write(ok.toBytes());
                            out.flush();
                            gotRegister.countDown();

                            // Send fragmented incoming INVITE back to client over TCP
                            SipMessage inv = SipMessage.newRequest("INVITE", "sip:1001@127.0.0.1");
                            inv.addHeader("Via", "SIP/2.0/TCP 127.0.0.1:" + tcpPort + ";branch=z9hG4bKinc1");
                            inv.setHeader("From", "\"Bob\" <sip:2002@127.0.0.1>;tag=bobtag");
                            inv.setHeader("To", "<sip:1001@127.0.0.1>");
                            inv.setHeader("Call-ID", "inc-call-1@127.0.0.1");
                            inv.setHeader("CSeq", "1 INVITE");
                            inv.setHeader("Contact", "<sip:2002@127.0.0.1:" + tcpPort + ";transport=tcp>");
                            inv.setHeader("Content-Type", "application/sdp");
                            inv.body = Sdp.buildOffer("127.0.0.1", 49200, SipAccount.CODEC_PCMU, "sendrecv");
                            byte[] invBytes = inv.toBytes();
                            // Split across two writes to verify TCP stream framing
                            out.write(invBytes, 0, invBytes.length / 2);
                            out.flush();
                            Thread.sleep(20);
                            out.write(invBytes, invBytes.length / 2, invBytes.length - invBytes.length / 2);
                            out.flush();
                        } else if (!m.isRequest && "INVITE".equals(m.getCSeqMethod())) {
                            if (m.statusCode == 180) got180.countDown();
                            if (m.statusCode == 200) {
                                got200Invite.countDown();
                                // Send BYE from remote
                                SipMessage bye = SipMessage.newRequest("BYE", "sip:1001@127.0.0.1");
                                bye.addHeader("Via", "SIP/2.0/TCP 127.0.0.1:" + tcpPort + ";branch=z9hG4bKbye1");
                                bye.setHeader("From", "\"Bob\" <sip:2002@127.0.0.1>;tag=bobtag");
                                bye.setHeader("To", m.getHeader("to"));
                                bye.setHeader("Call-ID", "inc-call-1@127.0.0.1");
                                bye.setHeader("CSeq", "2 BYE");
                                out.write(bye.toBytes());
                                out.flush();
                            }
                        } else if (!m.isRequest && "BYE".equals(m.getCSeqMethod()) && m.statusCode == 200) {
                            got200Bye.countDown();
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }, "MockTcpSip");
        srvThread.setDaemon(true);
        srvThread.start();

        CountDownLatch ringingIn = new CountDownLatch(1);
        CountDownLatch inCall = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        AtomicInteger callStates = new AtomicInteger(0);

        SipClient client = new SipClient(new SipClient.Listener() {
            @Override
            public void onRegistrationChanged(SipClient.RegState state, String detail) {}

            @Override
            public void onCallStateChanged(SipClient.CallState state, String peerDisplay, String peerUri, String detail) {
                callStates.incrementAndGet();
                if (state == SipClient.CallState.RINGING_IN) ringingIn.countDown();
                if (state == SipClient.CallState.IN_CALL) inCall.countDown();
                if (state == SipClient.CallState.IDLE && "Remote hangup".equals(detail)) ended.countDown();
            }

            @Override
            public void onLog(String line) {}
        });

        SipAccount acc = new SipAccount();
        acc.server = "127.0.0.1";
        acc.port = tcpPort;
        acc.transport = SipAccount.TRANSPORT_TCP;
        acc.username = "1001";
        acc.password = "pw";
        acc.keepAliveSec = 0;

        client.startRegister(acc);
        check(gotRegister.await(5, TimeUnit.SECONDS), "TCP REGISTER sent");
        check(ringingIn.await(5, TimeUnit.SECONDS), "Incoming fragmented TCP INVITE parsed -> RINGING_IN");
        check(got180.await(5, TimeUnit.SECONDS), "180 Ringing sent");

        client.answerCall();
        check(inCall.await(5, TimeUnit.SECONDS), "Answered incoming call -> IN_CALL");
        check(got200Invite.await(5, TimeUnit.SECONDS), "200 OK SDP sent");
        check(got200Bye.await(5, TimeUnit.SECONDS), "200 OK sent to remote BYE");
        check(ended.await(5, TimeUnit.SECONDS), "Call ended cleanly on remote BYE");

        client.shutdown();
        ss.close();
    }

    private static void testOutgoingOnlyCall() throws Exception {
        DatagramSocket server = new DatagramSocket(0, InetAddress.getByName("127.0.0.1"));
        int serverPort = server.getLocalPort();
        AtomicBoolean sawRegister = new AtomicBoolean(false);
        CountDownLatch byeReceived = new CountDownLatch(1);

        Thread serverThread = new Thread(() -> {
            byte[] buf = new byte[4096];
            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
            try {
                while (!server.isClosed()) {
                    server.receive(pkt);
                    SipMessage req = SipMessage.parse(new String(buf, 0, pkt.getLength(), StandardCharsets.UTF_8));
                    if (req == null || !req.isRequest) continue;
                    if ("REGISTER".equals(req.method)) {
                        sawRegister.set(true);
                    } else if ("INVITE".equals(req.method)) {
                        SipMessage resp;
                        if (req.getHeader("proxy-authorization") == null) {
                            resp = SipMessage.newResponse(407, "Proxy Authentication Required");
                            resp.setHeader("Proxy-Authenticate", "Digest realm=\"out\", nonce=\"n1\", algorithm=MD5");
                        } else {
                            resp = SipMessage.newResponse(200, "OK");
                            resp.setHeader("Contact", "<sip:1002@127.0.0.1:" + serverPort + ">");
                            resp.setHeader("Content-Type", "application/sdp");
                            resp.body = Sdp.buildAnswer("127.0.0.1", 49300, 0, 101, "sendrecv");
                        }
                        copyDialogHeaders(req, resp, "outtag");
                        byte[] out = resp.toBytes();
                        server.send(new DatagramPacket(out, out.length, pkt.getAddress(), pkt.getPort()));
                    } else if ("BYE".equals(req.method)) {
                        SipMessage ok = SipMessage.newResponse(200, "OK");
                        copyDialogHeaders(req, ok, "outtag");
                        byte[] out = ok.toBytes();
                        server.send(new DatagramPacket(out, out.length, pkt.getAddress(), pkt.getPort()));
                        byeReceived.countDown();
                    }
                }
            } catch (Exception ignored) {
            }
        }, "MockOutgoingOnly");
        serverThread.setDaemon(true);
        serverThread.start();

        CountDownLatch outState = new CountDownLatch(1);
        CountDownLatch inCall = new CountDownLatch(1);
        CountDownLatch ended = new CountDownLatch(1);
        SipClient client = new SipClient(new SipClient.Listener() {
            @Override
            public void onRegistrationChanged(SipClient.RegState state, String detail) {
                if (state == SipClient.RegState.OUTGOING_ONLY) outState.countDown();
            }

            @Override
            public void onCallStateChanged(SipClient.CallState state, String pd, String pu, String detail) {
                if (state == SipClient.CallState.IN_CALL) inCall.countDown();
                if (state == SipClient.CallState.IDLE && "Call ended".equals(detail)) ended.countDown();
            }

            @Override
            public void onLog(String line) {}
        });

        SipAccount acc = new SipAccount();
        acc.server = "127.0.0.1";
        acc.port = serverPort;
        acc.transport = SipAccount.TRANSPORT_UDP;
        acc.username = "1001";
        acc.password = "pw";
        acc.outgoingOnly = true;

        client.startRegister(acc);
        check(outState.await(3, TimeUnit.SECONDS), "Entered OUTGOING_ONLY state");
        client.makeCall(acc, "1002");
        check(inCall.await(5, TimeUnit.SECONDS), "Outgoing-only INVITE connected without REGISTER");
        client.hangup();
        check(byeReceived.await(5, TimeUnit.SECONDS), "BYE received");
        check(ended.await(5, TimeUnit.SECONDS), "Call ended cleanly");
        check(!sawRegister.get(), "No REGISTER sent in outgoing-only mode");

        client.shutdown();
        server.close();
    }

    private static void copyDialogHeaders(SipMessage req, SipMessage res, String toTag) {
        for (String v : req.getHeaders("via")) res.addHeader("Via", v);
        res.setHeader("From", req.getHeader("from"));
        String to = req.getHeader("to");
        if (to != null && SipMessage.extractTag(to) == null) to += ";tag=" + toTag;
        res.setHeader("To", to);
        res.setHeader("Call-ID", req.getCallId());
        res.setHeader("CSeq", req.getHeader("cseq"));
    }
}
