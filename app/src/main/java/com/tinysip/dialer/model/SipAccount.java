package com.tinysip.dialer.model;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * SIP account configuration with multi-account persistence and automatic legacy migration.
 */
public final class SipAccount {
    public static final String TRANSPORT_UDP = "UDP";
    public static final String TRANSPORT_TCP = "TCP";
    public static final String TRANSPORT_TLS = "TLS";

    public static final String CODEC_PCMU = "PCMU";
    public static final String CODEC_PCMA = "PCMA";

    private static final String PREFS_NAME = "tinysip_prefs";
    private static final String KEY_ACCOUNTS = "accounts_blob";
    private static final String KEY_ACTIVE_ID = "active_account_id";

    public String id = "";
    public boolean enabled = true;
    public String server = "";
    public int port = 5060;
    public String transport = TRANSPORT_UDP;
    public String username = "";
    public String authUsername = "";
    public String password = "";
    public String displayName = "";
    public String stunServer = "";
    public int stunPort = 19302;
    public String preferredCodec = CODEC_PCMU;
    public int registerExpires = 300;
    public int keepAliveSec = 25;
    public boolean autoRegister = true;
    public boolean outgoingOnly = false;

    public static synchronized List<SipAccount> loadAll(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        List<SipAccount> out = new ArrayList<>();
        if (!sp.contains(KEY_ACCOUNTS)) {
            SipAccount legacy = loadLegacySingle(sp);
            if (legacy != null && legacy.isConfigured()) {
                legacy.id = "acc_1";
                legacy.enabled = true;
                out.add(legacy);
                saveAll(ctx, out);
                setActiveId(ctx, legacy.id);
            }
            return out;
        }
        String raw = sp.getString(KEY_ACCOUNTS, "");
        if (raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            if (line.isEmpty()) continue;
            SipAccount a = parseLine(line);
            if (a != null) out.add(a);
        }
        return out;
    }

    public static synchronized void saveAll(Context ctx, List<SipAccount> list) {
        StringBuilder sb = new StringBuilder();
        if (list != null) {
            for (SipAccount a : list) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(serializeLine(a));
            }
        }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ACCOUNTS, sb.toString())
                .apply();
    }

    public static synchronized String getActiveId(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_ACTIVE_ID, "");
    }

    public static synchronized void setActiveId(Context ctx, String id) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ACTIVE_ID, id != null ? id : "")
                .apply();
    }

    public static synchronized SipAccount load(Context ctx) {
        List<SipAccount> all = loadAll(ctx);
        if (all.isEmpty()) return new SipAccount();
        String activeId = getActiveId(ctx);
        if (!activeId.isEmpty()) {
            for (SipAccount a : all) {
                if (activeId.equals(a.id) && a.isConfigured()) return a;
            }
        }
        for (SipAccount a : all) {
            if (a.enabled && a.isConfigured()) {
                setActiveId(ctx, a.id);
                return a;
            }
        }
        for (SipAccount a : all) {
            if (a.isConfigured()) {
                setActiveId(ctx, a.id);
                return a;
            }
        }
        return all.get(0);
    }

    public static synchronized SipAccount loadById(Context ctx, String id) {
        if (id == null || id.isEmpty()) return null;
        for (SipAccount a : loadAll(ctx)) {
            if (id.equals(a.id)) return a;
        }
        return null;
    }

    public static synchronized SipAccount saveAccount(Context ctx, SipAccount acc) {
        List<SipAccount> all = loadAll(ctx);
        if (acc.id == null || acc.id.isEmpty()) {
            acc.id = nextId(all);
        }
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (acc.id.equals(all.get(i).id)) {
                all.set(i, acc);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            all.add(acc);
        }
        saveAll(ctx, all);

        String activeId = getActiveId(ctx);
        SipAccount curActive = loadById(ctx, activeId);
        if (curActive == null || !curActive.isConfigured() || (!curActive.enabled && acc.enabled)) {
            setActiveId(ctx, acc.id);
        }
        return acc;
    }

    public static synchronized void deleteAccount(Context ctx, String id) {
        if (id == null || id.isEmpty()) return;
        List<SipAccount> all = loadAll(ctx);
        List<SipAccount> kept = new ArrayList<>(all.size());
        for (SipAccount a : all) {
            if (!id.equals(a.id)) kept.add(a);
        }
        saveAll(ctx, kept);
        if (id.equals(getActiveId(ctx))) {
            String nextId = "";
            for (SipAccount a : kept) {
                if (a.enabled && a.isConfigured()) {
                    nextId = a.id;
                    break;
                }
            }
            if (nextId.isEmpty() && !kept.isEmpty()) {
                nextId = kept.get(0).id;
            }
            setActiveId(ctx, nextId);
        }
    }

    public void save(Context ctx) {
        saveAccount(ctx, this);
    }

    public boolean isConfigured() {
        return server != null && !server.trim().isEmpty()
                && username != null && !username.trim().isEmpty();
    }

    public String getEffectiveAuthUser() {
        return (authUsername != null && !authUsername.isEmpty()) ? authUsername : username;
    }

    public String getEffectiveDisplayName() {
        return (displayName != null && !displayName.isEmpty()) ? displayName : username;
    }

    public String getShortLabel() {
        String u = (username != null && !username.isEmpty()) ? username : "?";
        String s = (server != null) ? server : "";
        return u + "@" + s;
    }

    public String getAor() {
        return "sip:" + username + "@" + server;
    }

    public String getScheme() {
        return TRANSPORT_TLS.equalsIgnoreCase(transport) ? "sips" : "sip";
    }

    public String signature() {
        return (enabled ? "1" : "0") + "|" + server + "|" + port + "|" + transport + "|"
                + username + "|" + authUsername + "|" + password + "|" + displayName + "|"
                + stunServer + "|" + stunPort + "|" + preferredCodec + "|"
                + registerExpires + "|" + keepAliveSec + "|"
                + (autoRegister ? "1" : "0") + "|" + (outgoingOnly ? "1" : "0");
    }

    private static SipAccount loadLegacySingle(SharedPreferences sp) {
        String server = sp.getString("server", "").trim();
        String user = sp.getString("username", "").trim();
        if (server.isEmpty() && user.isEmpty()) return null;
        SipAccount a = new SipAccount();
        a.server = server;
        a.port = sp.getInt("port", 5060);
        a.transport = sp.getString("transport", TRANSPORT_UDP);
        a.username = user;
        a.authUsername = sp.getString("auth_username", "").trim();
        a.password = sp.getString("password", "");
        a.displayName = sp.getString("display_name", "").trim();
        a.stunServer = sp.getString("stun_server", "").trim();
        a.stunPort = sp.getInt("stun_port", 19302);
        a.preferredCodec = sp.getString("preferred_codec", CODEC_PCMU);
        a.registerExpires = sp.getInt("register_expires", 300);
        a.keepAliveSec = sp.getInt("keep_alive_sec", 25);
        a.autoRegister = sp.getBoolean("auto_register", true);
        a.outgoingOnly = sp.getBoolean("outgoing_only", false);
        return a;
    }

    private static String nextId(List<SipAccount> existing) {
        int max = 0;
        for (SipAccount a : existing) {
            if (a.id != null && a.id.startsWith("acc_")) {
                try {
                    max = Math.max(max, Integer.parseInt(a.id.substring(4)));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return "acc_" + (max + 1);
    }

    private static String serializeLine(SipAccount a) {
        return encode(a.id) + "|"
                + (a.enabled ? "1" : "0") + "|"
                + encode(safe(a.server).trim()) + "|"
                + (a.port > 0 ? a.port : 5060) + "|"
                + encode(a.transport != null ? a.transport : TRANSPORT_UDP) + "|"
                + encode(safe(a.username).trim()) + "|"
                + encode(safe(a.authUsername).trim()) + "|"
                + encode(a.password != null ? a.password : "") + "|"
                + encode(safe(a.displayName).trim()) + "|"
                + encode(safe(a.stunServer).trim()) + "|"
                + (a.stunPort > 0 ? a.stunPort : 19302) + "|"
                + encode(a.preferredCodec != null ? a.preferredCodec : CODEC_PCMU) + "|"
                + (a.registerExpires >= 30 ? a.registerExpires : 300) + "|"
                + (a.keepAliveSec >= 0 ? a.keepAliveSec : 25) + "|"
                + (a.autoRegister ? "1" : "0") + "|"
                + (a.outgoingOnly ? "1" : "0");
    }

    private static SipAccount parseLine(String line) {
        String[] p = line.split("\\|", -1);
        if (p.length < 16) return null;
        try {
            SipAccount a = new SipAccount();
            a.id = decode(p[0]);
            a.enabled = "1".equals(p[1]);
            a.server = decode(p[2]);
            a.port = parseIntOr(p[3], 5060);
            a.transport = decode(p[4]);
            a.username = decode(p[5]);
            a.authUsername = decode(p[6]);
            a.password = decode(p[7]);
            a.displayName = decode(p[8]);
            a.stunServer = decode(p[9]);
            a.stunPort = parseIntOr(p[10], 19302);
            a.preferredCodec = decode(p[11]);
            a.registerExpires = parseIntOr(p[12], 300);
            a.keepAliveSec = parseIntOr(p[13], 25);
            a.autoRegister = "1".equals(p[14]);
            a.outgoingOnly = "1".equals(p[15]);
            return a;
        } catch (Exception e) {
            return null;
        }
    }

    private static int parseIntOr(String s, int fallback) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String safe(String s) {
        return s != null ? s : "";
    }

    private static String encode(String s) {
        return Base64.encodeToString(safe(s).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private static String decode(String b64) {
        if (b64 == null || b64.isEmpty()) return "";
        return new String(Base64.decode(b64, Base64.DEFAULT), StandardCharsets.UTF_8);
    }
}
