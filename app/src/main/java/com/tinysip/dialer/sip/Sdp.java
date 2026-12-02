package com.tinysip.dialer.sip;

import com.tinysip.dialer.model.SipAccount;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Minimal RFC 4566 SDP generator and parser supporting G.711 PCMU (0), PCMA (8),
 * and RFC 4733 telephone-event (101).
 */
public final class Sdp {
    public String remoteIp = "";
    public int remotePort = 0;
    public int chosenPayloadType = 0; // 0 = PCMU, 8 = PCMA
    public int telephoneEventPt = 101;
    public String direction = "sendrecv";

    public static String buildOffer(String localIp, int localRtpPort, String preferredCodec, String direction) {
        boolean preferPcma = SipAccount.CODEC_PCMA.equalsIgnoreCase(preferredCodec);
        String fmtList = preferPcma ? "8 0 101" : "0 8 101";
        String dir = (direction != null && !direction.isEmpty()) ? direction : "sendrecv";
        long sessId = System.currentTimeMillis() / 1000L;

        StringBuilder sb = new StringBuilder(256);
        sb.append("v=0\r\n");
        sb.append("o=tinysip ").append(sessId).append(' ').append(sessId).append(" IN IP4 ").append(localIp).append("\r\n");
        sb.append("s=TinySip\r\n");
        sb.append("c=IN IP4 ").append(localIp).append("\r\n");
        sb.append("t=0 0\r\n");
        sb.append("m=audio ").append(localRtpPort).append(" RTP/AVP ").append(fmtList).append("\r\n");
        if (preferPcma) {
            sb.append("a=rtpmap:8 PCMA/8000\r\n");
            sb.append("a=rtpmap:0 PCMU/8000\r\n");
        } else {
            sb.append("a=rtpmap:0 PCMU/8000\r\n");
            sb.append("a=rtpmap:8 PCMA/8000\r\n");
        }
        sb.append("a=rtpmap:101 telephone-event/8000\r\n");
        sb.append("a=fmtp:101 0-16\r\n");
        sb.append("a=ptime:20\r\n");
        sb.append("a=").append(dir).append("\r\n");
        return sb.toString();
    }

    public static String buildAnswer(String localIp, int localRtpPort, int chosenPt, int telEventPt, String direction) {
        String dir = (direction != null && !direction.isEmpty()) ? direction : "sendrecv";
        long sessId = System.currentTimeMillis() / 1000L;
        int dtmfPt = telEventPt > 0 ? telEventPt : 101;
        StringBuilder sb = new StringBuilder(256);
        sb.append("v=0\r\n");
        sb.append("o=tinysip ").append(sessId).append(' ').append(sessId).append(" IN IP4 ").append(localIp).append("\r\n");
        sb.append("s=TinySip\r\n");
        sb.append("c=IN IP4 ").append(localIp).append("\r\n");
        sb.append("t=0 0\r\n");
        sb.append("m=audio ").append(localRtpPort).append(" RTP/AVP ").append(chosenPt).append(' ').append(dtmfPt).append("\r\n");
        if (chosenPt == 8) {
            sb.append("a=rtpmap:8 PCMA/8000\r\n");
        } else {
            sb.append("a=rtpmap:0 PCMU/8000\r\n");
        }
        sb.append("a=rtpmap:").append(dtmfPt).append(" telephone-event/8000\r\n");
        sb.append("a=fmtp:").append(dtmfPt).append(" 0-16\r\n");
        sb.append("a=ptime:20\r\n");
        sb.append("a=").append(dir).append("\r\n");
        return sb.toString();
    }

    public static Sdp parse(String raw, String preferredCodec) {
        if (raw == null || raw.trim().isEmpty()) return null;
        Sdp sdp = new Sdp();
        String sessionIp = "";
        String mediaIp = "";
        boolean inAudioMedia = false;
        List<Integer> offeredPts = new ArrayList<>();
        int pcmuPt = -1;
        int pcmaPt = -1;
        int dtmfPt = -1;

        String[] lines = raw.split("\r?\n");
        for (String line : lines) {
            line = line.trim();
            if (line.length() < 2 || line.charAt(1) != '=') continue;
            char type = line.charAt(0);
            String val = line.substring(2).trim();

            if (type == 'c') {
                // c=IN IP4 1.2.3.4
                String[] parts = val.split("\\s+");
                if (parts.length >= 3 && "IP4".equalsIgnoreCase(parts[1])) {
                    String ip = parts[2];
                    int slash = ip.indexOf('/');
                    if (slash > 0) ip = ip.substring(0, slash);
                    if (inAudioMedia) {
                        mediaIp = ip;
                    } else {
                        sessionIp = ip;
                    }
                }
            } else if (type == 'm') {
                // m=audio 4000 RTP/AVP 0 8 101
                String[] parts = val.split("\\s+");
                if (parts.length >= 4 && "audio".equalsIgnoreCase(parts[0])) {
                    inAudioMedia = true;
                    try {
                        sdp.remotePort = Integer.parseInt(parts[1]);
                    } catch (NumberFormatException ignored) {
                    }
                    for (int i = 3; i < parts.length; i++) {
                        try {
                            int pt = Integer.parseInt(parts[i]);
                            offeredPts.add(pt);
                            if (pt == 0 && pcmuPt == -1) pcmuPt = 0;
                            if (pt == 8 && pcmaPt == -1) pcmaPt = 8;
                        } catch (NumberFormatException ignored) {
                        }
                    }
                } else {
                    inAudioMedia = false;
                }
            } else if (type == 'a' && inAudioMedia) {
                String lower = val.toLowerCase(Locale.US);
                if (lower.startsWith("rtpmap:")) {
                    // a=rtpmap:101 telephone-event/8000
                    String rest = val.substring(7).trim();
                    String[] parts = rest.split("\\s+", 2);
                    if (parts.length == 2) {
                        try {
                            int pt = Integer.parseInt(parts[0]);
                            String codec = parts[1].toLowerCase(Locale.US);
                            if (codec.startsWith("pcmu/")) pcmuPt = pt;
                            else if (codec.startsWith("pcma/")) pcmaPt = pt;
                            else if (codec.startsWith("telephone-event/8000")) dtmfPt = pt;
                        } catch (NumberFormatException ignored) {
                        }
                    }
                } else if ("sendrecv".equals(lower) || "sendonly".equals(lower)
                        || "recvonly".equals(lower) || "inactive".equals(lower)) {
                    sdp.direction = lower;
                }
            }
        }

        sdp.remoteIp = !mediaIp.isEmpty() ? mediaIp : sessionIp;
        if (sdp.remoteIp.isEmpty() || sdp.remotePort <= 0) {
            return null;
        }

        boolean preferPcma = SipAccount.CODEC_PCMA.equalsIgnoreCase(preferredCodec);
        if (preferPcma) {
            if (pcmaPt >= 0 && offeredPts.contains(pcmaPt)) sdp.chosenPayloadType = pcmaPt;
            else if (pcmuPt >= 0 && offeredPts.contains(pcmuPt)) sdp.chosenPayloadType = pcmuPt;
            else sdp.chosenPayloadType = 8;
        } else {
            if (pcmuPt >= 0 && offeredPts.contains(pcmuPt)) sdp.chosenPayloadType = pcmuPt;
            else if (pcmaPt >= 0 && offeredPts.contains(pcmaPt)) sdp.chosenPayloadType = pcmaPt;
            else sdp.chosenPayloadType = 0;
        }
        sdp.telephoneEventPt = dtmfPt > 0 ? dtmfPt : 101;
        return sdp;
    }
}
