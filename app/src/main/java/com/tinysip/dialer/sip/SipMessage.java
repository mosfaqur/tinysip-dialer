package com.tinysip.dialer.sip;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal, allocation-light RFC 3261 SIP message parser and serializer.
 */
public final class SipMessage {
    public boolean isRequest;
    public String method;       // For requests: INVITE, REGISTER, ACK, BYE, CANCEL, OPTIONS, ...
    public String requestUri;   // For requests: sip:user@host
    public int statusCode;      // For responses: 100..699
    public String reasonPhrase; // For responses: OK, Trying, ...
    public String body = "";

    // Preserves insertion order; keys are canonicalized lowercase for lookup,
    // while storing original header names in a separate map.
    private final Map<String, List<String>> headers = new LinkedHashMap<>();
    private final Map<String, String> displayNames = new LinkedHashMap<>();

    private static final Pattern TAG_PATTERN = Pattern.compile(";\\s*tag=([^;\\s>]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern BRANCH_PATTERN = Pattern.compile(";\\s*branch=([^;\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern RECEIVED_PATTERN = Pattern.compile(";\\s*received=([^;\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern RPORT_PATTERN = Pattern.compile(";\\s*rport=([0-9]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern URI_USER_PATTERN = Pattern.compile("sips?:([^@;>\\s]+)@([^:;>\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANGLE_URI_PATTERN = Pattern.compile("<([^>]+)>");

    public static SipMessage newRequest(String method, String requestUri) {
        SipMessage m = new SipMessage();
        m.isRequest = true;
        m.method = method;
        m.requestUri = requestUri;
        return m;
    }

    public static SipMessage newResponse(int statusCode, String reasonPhrase) {
        SipMessage m = new SipMessage();
        m.isRequest = false;
        m.statusCode = statusCode;
        m.reasonPhrase = reasonPhrase;
        return m;
    }

    public void addHeader(String name, String value) {
        String canonical = expandCompact(name).toLowerCase(Locale.US);
        if (!displayNames.containsKey(canonical)) {
            displayNames.put(canonical, expandCompact(name));
        }
        List<String> list = headers.get(canonical);
        if (list == null) {
            list = new ArrayList<>(2);
            headers.put(canonical, list);
        }
        list.add(value);
    }

    public void setHeader(String name, String value) {
        String canonical = expandCompact(name).toLowerCase(Locale.US);
        displayNames.put(canonical, expandCompact(name));
        List<String> list = new ArrayList<>(1);
        list.add(value);
        headers.put(canonical, list);
    }

    public String getHeader(String name) {
        List<String> list = headers.get(name.toLowerCase(Locale.US));
        return (list != null && !list.isEmpty()) ? list.get(0) : null;
    }

    public List<String> getHeaders(String name) {
        List<String> list = headers.get(name.toLowerCase(Locale.US));
        return list != null ? list : java.util.Collections.<String>emptyList();
    }

    public String getCallId() {
        return getHeader("call-id");
    }

    public String getCSeqMethod() {
        String cseq = getHeader("cseq");
        if (cseq == null) return "";
        String[] parts = cseq.trim().split("\\s+", 2);
        return parts.length == 2 ? parts[1].trim().toUpperCase(Locale.US) : "";
    }

    public int getCSeqNumber() {
        String cseq = getHeader("cseq");
        if (cseq == null) return 0;
        String[] parts = cseq.trim().split("\\s+", 2);
        try {
            return Integer.parseInt(parts[0].trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static String extractTag(String headerValue) {
        if (headerValue == null) return null;
        Matcher m = TAG_PATTERN.matcher(headerValue);
        return m.find() ? m.group(1) : null;
    }

    public static String extractBranch(String viaValue) {
        if (viaValue == null) return null;
        Matcher m = BRANCH_PATTERN.matcher(viaValue);
        return m.find() ? m.group(1) : null;
    }

    public static String extractReceived(String viaValue) {
        if (viaValue == null) return null;
        Matcher m = RECEIVED_PATTERN.matcher(viaValue);
        return m.find() ? m.group(1) : null;
    }

    public static int extractRport(String viaValue) {
        if (viaValue == null) return -1;
        Matcher m = RPORT_PATTERN.matcher(viaValue);
        if (!m.find()) return -1;
        try {
            return Integer.parseInt(m.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static String extractAngleUri(String headerValue) {
        if (headerValue == null) return null;
        Matcher m = ANGLE_URI_PATTERN.matcher(headerValue);
        if (m.find()) return m.group(1).trim();
        int semi = headerValue.indexOf(';');
        return (semi >= 0 ? headerValue.substring(0, semi) : headerValue).trim();
    }

    public static String extractDisplayOrUser(String headerValue) {
        if (headerValue == null) return "Unknown";
        int lt = headerValue.indexOf('<');
        if (lt > 0) {
            String disp = headerValue.substring(0, lt).trim().replace("\"", "");
            if (!disp.isEmpty()) return disp;
        }
        Matcher m = URI_USER_PATTERN.matcher(headerValue);
        if (m.find()) {
            return m.group(1);
        }
        return headerValue.trim();
    }

    public static String extractUser(String headerValue) {
        if (headerValue == null) return "";
        Matcher m = URI_USER_PATTERN.matcher(headerValue);
        return m.find() ? m.group(1) : "";
    }

    public int getExpires(int defaultVal) {
        String exp = getHeader("expires");
        if (exp != null) {
            try {
                return Integer.parseInt(exp.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        String contact = getHeader("contact");
        if (contact != null) {
            Matcher m = Pattern.compile(";\\s*expires=([0-9]+)", Pattern.CASE_INSENSITIVE).matcher(contact);
            if (m.find()) {
                try {
                    return Integer.parseInt(m.group(1));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return defaultVal;
    }

    public byte[] toBytes() {
        byte[] bodyBytes = body != null && !body.isEmpty()
                ? body.getBytes(StandardCharsets.UTF_8)
                : new byte[0];

        StringBuilder sb = new StringBuilder(512);
        if (isRequest) {
            sb.append(method).append(' ').append(requestUri).append(" SIP/2.0\r\n");
        } else {
            sb.append("SIP/2.0 ").append(statusCode).append(' ').append(reasonPhrase).append("\r\n");
        }

        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            String key = entry.getKey();
            if ("content-length".equals(key)) continue;
            String origName = displayNames.get(key);
            if (origName == null) origName = key;
            for (String val : entry.getValue()) {
                sb.append(origName).append(": ").append(val).append("\r\n");
            }
        }
        sb.append("Content-Length: ").append(bodyBytes.length).append("\r\n\r\n");

        byte[] headBytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        if (bodyBytes.length == 0) return headBytes;
        byte[] out = new byte[headBytes.length + bodyBytes.length];
        System.arraycopy(headBytes, 0, out, 0, headBytes.length);
        System.arraycopy(bodyBytes, 0, out, headBytes.length, bodyBytes.length);
        return out;
    }

    public static SipMessage parse(String raw) {
        if (raw == null) return null;
        int sep = raw.indexOf("\r\n\r\n");
        String headPart;
        String bodyPart = "";
        if (sep >= 0) {
            headPart = raw.substring(0, sep);
            bodyPart = raw.substring(sep + 4);
        } else {
            int lfSep = raw.indexOf("\n\n");
            if (lfSep >= 0) {
                headPart = raw.substring(0, lfSep);
                bodyPart = raw.substring(lfSep + 2);
            } else {
                headPart = raw;
            }
        }

        String[] lines = headPart.split("\r?\n");
        if (lines.length == 0) return null;
        String startLine = lines[0].trim();
        if (startLine.isEmpty()) return null;

        SipMessage msg = new SipMessage();
        if (startLine.startsWith("SIP/2.0")) {
            msg.isRequest = false;
            String[] parts = startLine.split("\\s+", 3);
            if (parts.length < 2) return null;
            try {
                msg.statusCode = Integer.parseInt(parts[1]);
            } catch (NumberFormatException e) {
                return null;
            }
            msg.reasonPhrase = parts.length >= 3 ? parts[2] : "";
        } else {
            msg.isRequest = true;
            String[] parts = startLine.split("\\s+", 3);
            if (parts.length < 3 || !parts[2].startsWith("SIP/2.0")) return null;
            msg.method = parts[0].toUpperCase(Locale.US);
            msg.requestUri = parts[1];
        }

        String lastHeaderName = null;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.isEmpty()) continue;
            if ((line.charAt(0) == ' ' || line.charAt(0) == '\t') && lastHeaderName != null) {
                // Folded header continuation
                String canonical = expandCompact(lastHeaderName).toLowerCase(Locale.US);
                List<String> list = msg.headers.get(canonical);
                if (list != null && !list.isEmpty()) {
                    int idx = list.size() - 1;
                    list.set(idx, list.get(idx) + " " + line.trim());
                }
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            String name = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            lastHeaderName = name;
            msg.addHeader(name, value);
        }

        msg.body = bodyPart;
        return msg;
    }

    private static String expandCompact(String name) {
        if (name.length() != 1) return name;
        switch (name.charAt(0)) {
            case 'v': case 'V': return "Via";
            case 'f': case 'F': return "From";
            case 't': case 'T': return "To";
            case 'i': case 'I': return "Call-ID";
            case 'm': case 'M': return "Contact";
            case 'c': case 'C': return "Content-Type";
            case 'l': case 'L': return "Content-Length";
            case 'k': case 'K': return "Supported";
            case 'e': case 'E': return "Content-Encoding";
            case 's': case 'S': return "Subject";
            default: return name;
        }
    }
}
