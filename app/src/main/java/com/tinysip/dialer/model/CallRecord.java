package com.tinysip.dialer.model;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * Lightweight recent-call log stored as pipe-delimited lines in SharedPreferences
 * to avoid SQLite or JSON library overhead.
 */
public final class CallRecord {
    public static final int DIR_OUTGOING = 0;
    public static final int DIR_INCOMING = 1;
    public static final int DIR_MISSED = 2;

    private static final String PREFS_NAME = "tinysip_history";
    private static final String KEY_ITEMS = "items";
    private static final int MAX_ITEMS = 25;

    public final String peer;
    public final int direction;
    public final long timestampMs;
    public final int durationSec;

    public CallRecord(String peer, int direction, long timestampMs, int durationSec) {
        this.peer = peer == null ? "" : peer.replace("|", "").replace("\n", "").trim();
        this.direction = direction;
        this.timestampMs = timestampMs;
        this.durationSec = Math.max(0, durationSec);
    }

    public static List<CallRecord> loadAll(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY_ITEMS, "");
        List<CallRecord> out = new ArrayList<>();
        if (raw.isEmpty()) return out;
        String[] lines = raw.split("\n");
        for (String line : lines) {
            if (line.isEmpty()) continue;
            String[] parts = line.split("\\|", -1);
            if (parts.length < 4) continue;
            try {
                String peer = parts[0];
                int dir = Integer.parseInt(parts[1]);
                long ts = Long.parseLong(parts[2]);
                int dur = Integer.parseInt(parts[3]);
                out.add(new CallRecord(peer, dir, ts, dur));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    public static void add(Context ctx, CallRecord record) {
        List<CallRecord> list = loadAll(ctx);
        list.add(0, record);
        if (list.size() > MAX_ITEMS) {
            list = new ArrayList<>(list.subList(0, MAX_ITEMS));
        }
        StringBuilder sb = new StringBuilder();
        for (CallRecord r : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(r.peer).append('|')
              .append(r.direction).append('|')
              .append(r.timestampMs).append('|')
              .append(r.durationSec);
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ITEMS, sb.toString())
                .apply();
    }

    public static void clear(Context ctx) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_ITEMS)
                .apply();
    }
}
