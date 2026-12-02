package com.tinysip.dialer.sip;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RFC 2617 / RFC 7616 HTTP Digest authentication for SIP (MD5 and SHA-256).
 */
public final class SipAuth {
    private static final Pattern PARAM_PATTERN =
            Pattern.compile("([a-zA-Z0-9_-]+)\\s*=\\s*(?:\"([^\"]*)\"|([^,\\s]+))");
    private static final AtomicInteger NC_COUNTER = new AtomicInteger(1);

    private SipAuth() {}

    public static String buildAuthorization(
            String challengeHeader,
            String method,
            String digestUri,
            String username,
            String password,
            String cnonce) {
        if (challengeHeader == null) return null;
        String trimmed = challengeHeader.trim();
        if (!trimmed.toLowerCase(Locale.US).startsWith("digest")) return null;

        Map<String, String> params = new HashMap<>();
        Matcher m = PARAM_PATTERN.matcher(trimmed.substring(6));
        while (m.find()) {
            String key = m.group(1).toLowerCase(Locale.US);
            String val = m.group(2) != null ? m.group(2) : m.group(3);
            params.put(key, val);
        }

        String realm = params.getOrDefault("realm", "");
        String nonce = params.getOrDefault("nonce", "");
        String opaque = params.get("opaque");
        String algorithm = params.getOrDefault("algorithm", "MD5").toUpperCase(Locale.US);
        String qopRaw = params.get("qop");

        String jcaAlg = "MD5";
        if (algorithm.startsWith("SHA-256") || algorithm.startsWith("SHA256")) {
            jcaAlg = "SHA-256";
        }

        String ha1 = hashHex(jcaAlg, username + ":" + realm + ":" + password);
        if (algorithm.endsWith("-SESS")) {
            ha1 = hashHex(jcaAlg, ha1 + ":" + nonce + ":" + cnonce);
        }
        String ha2 = hashHex(jcaAlg, method + ":" + digestUri);

        String qop = null;
        if (qopRaw != null) {
            String[] opts = qopRaw.split(",");
            for (String o : opts) {
                if ("auth".equalsIgnoreCase(o.trim())) {
                    qop = "auth";
                    break;
                }
            }
        }

        String nc = String.format(Locale.US, "%08x", NC_COUNTER.getAndIncrement());
        String response;
        if (qop != null) {
            response = hashHex(jcaAlg, ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":" + qop + ":" + ha2);
        } else {
            response = hashHex(jcaAlg, ha1 + ":" + nonce + ":" + ha2);
        }

        StringBuilder sb = new StringBuilder(256);
        sb.append("Digest username=\"").append(username).append('"')
          .append(", realm=\"").append(realm).append('"')
          .append(", nonce=\"").append(nonce).append('"')
          .append(", uri=\"").append(digestUri).append('"')
          .append(", response=\"").append(response).append('"')
          .append(", algorithm=").append(algorithm);
        if (qop != null) {
            sb.append(", qop=").append(qop)
              .append(", nc=").append(nc)
              .append(", cnonce=\"").append(cnonce).append('"');
        }
        if (opaque != null) {
            sb.append(", opaque=\"").append(opaque).append('"');
        }
        return sb.toString();
    }

    private static String hashHex(String alg, String input) {
        try {
            MessageDigest md = MessageDigest.getInstance(alg);
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Missing digest algorithm: " + alg, e);
        }
    }
}
