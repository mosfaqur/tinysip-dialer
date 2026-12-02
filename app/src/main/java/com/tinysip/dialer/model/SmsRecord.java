package com.tinysip.dialer.model;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Lightweight SIP SMS message store backed by SharedPreferences with Base64 body encoding.
 */
public final class SmsRecord {
    public static final int STATUS_SENDING = 0;
    public static final int STATUS_SENT = 1;
    public static final int STATUS_FAILED = 2;
    public static final int STATUS_RECEIVED = 3;

    private static final String PREFS_NAME = "tinysip_sms";
    private static final String KEY_ITEMS = "items";
    private static final int MAX_ITEMS = 200;

    public final long id;
    public final String peer;
    public final String body;
    public final boolean outgoing;
    public final long timestampMs;
    public int status;
    public String detail;
    public final String accountId;

    public SmsRecord(long id, String peer, String body, boolean outgoing,
                     long timestampMs, int status, String detail) {
        this(id, peer, body, outgoing, timestampMs, status, detail, "");
    }

    public SmsRecord(long id, String peer, String body, boolean outgoing,
                     long timestampMs, int status, String detail, String accountId) {
        this.id = id;
        this.peer = normalizePeerDisplay(peer);
        this.body = body != null ? body : "";
        this.outgoing = outgoing;
        this.timestampMs = timestampMs;
        this.status = status;
        this.detail = detail != null ? detail : "";
        this.accountId = accountId != null ? accountId : "";
    }

    public static synchronized long nextId() {
        return System.currentTimeMillis() * 100L + (System.nanoTime() & 0x3F);
    }

    public static synchronized List<SmsRecord> loadAll(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY_ITEMS, "");
        List<SmsRecord> out = new ArrayList<>();
        if (raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            if (line.isEmpty()) continue;
            String[] p = line.split("\\|", -1);
            if (p.length < 7) continue;
            try {
                long id = Long.parseLong(p[0]);
                String peer = decode(p[1]);
                boolean outgoing = "1".equals(p[2]);
                long ts = Long.parseLong(p[3]);
                int status = Integer.parseInt(p[4]);
                String detail = decode(p[5]);
                String body = decode(p[6]);
                String accId = p.length >= 8 ? decode(p[7]) : "";
                out.add(new SmsRecord(id, peer, body, outgoing, ts, status, detail, accId));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    public static synchronized void add(Context ctx, SmsRecord rec) {
        List<SmsRecord> list = loadAll(ctx);
        list.add(rec);
        if (list.size() > MAX_ITEMS) {
            list = new ArrayList<>(list.subList(list.size() - MAX_ITEMS, list.size()));
        }
        saveAll(ctx, list);
    }

    public static synchronized void updateStatus(Context ctx, long id, int status, String detail) {
        List<SmsRecord> list = loadAll(ctx);
        boolean changed = false;
        for (SmsRecord r : list) {
            if (r.id == id) {
                r.status = status;
                r.detail = detail != null ? detail : "";
                changed = true;
                break;
            }
        }
        if (changed) saveAll(ctx, list);
    }

    public static synchronized List<SmsRecord> getThreads(Context ctx) {
        List<SmsRecord> all = loadAll(ctx);
        // Walk backwards so newest message per peer stays first
        Map<String, SmsRecord> map = new LinkedHashMap<>();
        for (int i = all.size() - 1; i >= 0; i--) {
            SmsRecord r = all.get(i);
            String key = peerKey(r.peer);
            if (!map.containsKey(key)) {
                map.put(key, r);
            }
        }
        return new ArrayList<>(map.values());
    }

    public static synchronized List<SmsRecord> getConversation(Context ctx, String peer) {
        String targetKey = peerKey(peer);
        List<SmsRecord> all = loadAll(ctx);
        List<SmsRecord> out = new ArrayList<>();
        for (SmsRecord r : all) {
            if (peerKey(r.peer).equals(targetKey)) {
                out.add(r);
            }
        }
        return out;
    }

    public static synchronized void deleteThread(Context ctx, String peer) {
        String targetKey = peerKey(peer);
        List<SmsRecord> all = loadAll(ctx);
        List<SmsRecord> kept = new ArrayList<>(all.size());
        for (SmsRecord r : all) {
            if (!peerKey(r.peer).equals(targetKey)) kept.add(r);
        }
        saveAll(ctx, kept);
    }

    public static synchronized void clearAll(Context ctx) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().remove(KEY_ITEMS).apply();
    }

    public static String peerKey(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.startsWith("sip:") || t.startsWith("sips:")) {
            t = t.substring(t.indexOf(':') + 1);
        }
        int at = t.indexOf('@');
        if (at > 0) t = t.substring(0, at);
        return t.toLowerCase(Locale.US);
    }

    private static String normalizePeerDisplay(String s) {
        if (s == null) return "";
        String t = s.trim();
        if (t.startsWith("sip:") || t.startsWith("sips:")) {
            t = t.substring(t.indexOf(':') + 1);
        }
        return t;
    }

    private static void saveAll(Context ctx, List<SmsRecord> list) {
        StringBuilder sb = new StringBuilder();
        for (SmsRecord r : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(r.id).append('|')
              .append(encode(r.peer)).append('|')
              .append(r.outgoing ? '1' : '0').append('|')
              .append(r.timestampMs).append('|')
              .append(r.status).append('|')
              .append(encode(r.detail)).append('|')
              .append(encode(r.body)).append('|')
              .append(encode(r.accountId));
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ITEMS, sb.toString())
                .apply();
    }

    private static String encode(String s) {
        return Base64.encodeToString((s != null ? s : "").getBytes(StandardCharsets.UTF_8),
                Base64.NO_WRAP);
    }

    private static String decode(String b64) {
        if (b64 == null || b64.isEmpty()) return "";
        return new String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8);
    }
}
