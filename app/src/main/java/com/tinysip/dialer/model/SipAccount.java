package com.tinysip.dialer.model;

import android.content.Context;
import android.content.SharedPreferences;

public final class SipAccount {
    public static final String TRANSPORT_UDP = "UDP";
    public static final String TRANSPORT_TCP = "TCP";
    public static final String TRANSPORT_TLS = "TLS";

    public static final String CODEC_PCMU = "PCMU";
    public static final String CODEC_PCMA = "PCMA";

    private static final String PREFS_NAME = "tinysip_prefs";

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

    public static SipAccount load(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        SipAccount a = new SipAccount();
        a.server = sp.getString("server", "").trim();
        a.port = sp.getInt("port", 5060);
        a.transport = sp.getString("transport", TRANSPORT_UDP);
        a.username = sp.getString("username", "").trim();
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

    public void save(Context ctx) {
        SharedPreferences.Editor ed = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit();
        ed.putString("server", server.trim());
        ed.putInt("port", port > 0 ? port : 5060);
        ed.putString("transport", transport != null ? transport : TRANSPORT_UDP);
        ed.putString("username", username.trim());
        ed.putString("auth_username", authUsername.trim());
        ed.putString("password", password != null ? password : "");
        ed.putString("display_name", displayName.trim());
        ed.putString("stun_server", stunServer.trim());
        ed.putInt("stun_port", stunPort > 0 ? stunPort : 19302);
        ed.putString("preferred_codec", preferredCodec != null ? preferredCodec : CODEC_PCMU);
        ed.putInt("register_expires", registerExpires >= 30 ? registerExpires : 300);
        ed.putInt("keep_alive_sec", keepAliveSec >= 0 ? keepAliveSec : 25);
        ed.putBoolean("auto_register", autoRegister);
        ed.putBoolean("outgoing_only", outgoingOnly);
        ed.apply();
    }

    public boolean isConfigured() {
        return server != null && !server.isEmpty() && username != null && !username.isEmpty();
    }

    public String getEffectiveAuthUser() {
        return (authUsername != null && !authUsername.isEmpty()) ? authUsername : username;
    }

    public String getEffectiveDisplayName() {
        return (displayName != null && !displayName.isEmpty()) ? displayName : username;
    }

    public String getAor() {
        return "sip:" + username + "@" + server;
    }

    public String getScheme() {
        return TRANSPORT_TLS.equalsIgnoreCase(transport) ? "sips" : "sip";
    }
}
