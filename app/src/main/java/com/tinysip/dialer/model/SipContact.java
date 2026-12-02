package com.tinysip.dialer.model;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lightweight contact entry representing either a device contact or a saved SIP contact.
 */
public final class SipContact {
    private static final String PREFS_NAME = "tinysip_contacts";
    private static final String KEY_ITEMS = "items";
    private static final int[] AVATAR_COLORS = {
            0xFF1E4E79, 0xFF14532D, 0xFF581C87, 0xFF7C2D12, 0xFF134E4A, 0xFF701A75
    };

    public final String name;
    public final String target;
    public final boolean isLocal;
    public final String initial;
    public final int avatarColor;
    public final String searchBlob;

    public SipContact(String name, String target, boolean isLocal) {
        this.name = clean(name);
        this.target = clean(target);
        this.isLocal = isLocal;
        this.initial = !this.name.isEmpty() ? this.name.substring(0, 1).toUpperCase(Locale.US) : "?";
        this.avatarColor = AVATAR_COLORS[Math.abs(this.name.hashCode()) % AVATAR_COLORS.length];
        this.searchBlob = (this.name + "\n" + this.target).toLowerCase(Locale.US);
    }

    private static String clean(String s) {
        return s == null ? "" : s.replace("|", "").replace("\n", "").trim();
    }

    public static List<SipContact> loadLocal(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String raw = sp.getString(KEY_ITEMS, "");
        List<SipContact> out = new ArrayList<>();
        if (raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            if (line.isEmpty()) continue;
            String[] parts = line.split("\\|", -1);
            if (parts.length < 2) continue;
            if (!parts[0].isEmpty() && !parts[1].isEmpty()) {
                out.add(new SipContact(parts[0], parts[1], true));
            }
        }
        return out;
    }

    public static void addLocal(Context ctx, String name, String target) {
        List<SipContact> list = loadLocal(ctx);
        SipContact added = new SipContact(name, target, true);
        if (added.name.isEmpty() || added.target.isEmpty()) return;
        list.removeIf(c -> c.name.equalsIgnoreCase(added.name) && c.target.equalsIgnoreCase(added.target));
        list.add(0, added);
        saveLocal(ctx, list);
    }

    public static void removeLocal(Context ctx, SipContact contact) {
        List<SipContact> list = loadLocal(ctx);
        list.removeIf(c -> c.name.equals(contact.name) && c.target.equals(contact.target));
        saveLocal(ctx, list);
    }

    private static void saveLocal(Context ctx, List<SipContact> list) {
        StringBuilder sb = new StringBuilder();
        for (SipContact c : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(c.name).append('|').append(c.target);
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ITEMS, sb.toString())
                .apply();
    }
}
