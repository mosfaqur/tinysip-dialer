package com.tinysip.dialer.service;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.telecom.PhoneAccount;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;

import com.tinysip.dialer.R;
import com.tinysip.dialer.model.SipAccount;

import java.util.Arrays;

/**
 * Registers and bridges TinySip with Android's native TelecomManager / Phone dialer.
 */
public final class TelecomHelper {
    public static final String EXTRA_PEER_DISPLAY = "tinysip_peer_display";
    public static final String EXTRA_PEER_URI = "tinysip_peer_uri";
    private static final String ACCOUNT_ID = "tinysip_call_provider";

    private TelecomHelper() {}

    public static boolean isSupported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.M;
    }

    public static PhoneAccountHandle getHandle(Context ctx) {
        return new PhoneAccountHandle(new ComponentName(ctx, SipConnectionService.class), ACCOUNT_ID);
    }

    public static void registerPhoneAccount(Context ctx, SipAccount acc) {
        if (!isSupported()) return;
        TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
        if (tm == null) return;

        PhoneAccountHandle handle = getHandle(ctx);
        String label = (acc != null && acc.isConfigured())
                ? ("TinySip (" + acc.username + ")")
                : "TinySip";

        PhoneAccount.Builder b = PhoneAccount.builder(handle, label)
                .setCapabilities(PhoneAccount.CAPABILITY_CALL_PROVIDER)
                .setSupportedUriSchemes(Arrays.asList(PhoneAccount.SCHEME_SIP, PhoneAccount.SCHEME_TEL))
                .setShortDescription(acc != null && acc.isConfigured() ? acc.getAor() : "SIP Dialer");

        b.setIcon(Icon.createWithResource(ctx, R.drawable.ic_phone));
        try {
            tm.registerPhoneAccount(b.build());
        } catch (Exception ignored) {
        }
    }

    public static boolean isAccountEnabled(Context ctx) {
        if (!isSupported()) return false;
        TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
        if (tm == null) return false;
        try {
            PhoneAccount pa = tm.getPhoneAccount(getHandle(ctx));
            return pa != null && pa.isEnabled();
        } catch (Exception e) {
            return false;
        }
    }

    public static void openCallingAccountsSettings(Context ctx) {
        if (!isSupported()) return;
        Intent i = new Intent(TelecomManager.ACTION_CHANGE_PHONE_ACCOUNTS);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            ctx.startActivity(i);
        } catch (Exception ignored) {
        }
    }

    public static boolean canPlaceCall(Context ctx) {
        if (!isSupported() || !isAccountEnabled(ctx)) return false;
        return ctx.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean placeCall(Context ctx, String rawTarget) {
        if (!canPlaceCall(ctx)) return false;
        TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
        if (tm == null) return false;

        String trimmed = rawTarget == null ? "" : rawTarget.trim();
        if (trimmed.isEmpty()) return false;

        Uri uri;
        if (trimmed.startsWith("sip:") || trimmed.startsWith("sips:") || trimmed.startsWith("tel:")) {
            uri = Uri.parse(trimmed);
        } else if (trimmed.contains("@")) {
            uri = Uri.fromParts(PhoneAccount.SCHEME_SIP, trimmed, null);
        } else {
            uri = Uri.fromParts(PhoneAccount.SCHEME_TEL, trimmed, null);
        }

        Bundle extras = new Bundle();
        extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, getHandle(ctx));
        try {
            tm.placeCall(uri, extras);
            return true;
        } catch (SecurityException e) {
            return false;
        }
    }

    public static boolean addIncomingCall(Context ctx, String peerDisplay, String peerUri) {
        if (!isSupported() || !isAccountEnabled(ctx)) return false;
        TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
        if (tm == null) return false;

        Bundle extras = new Bundle();
        Uri addr = (peerUri != null && !peerUri.isEmpty())
                ? Uri.parse(peerUri)
                : Uri.fromParts(PhoneAccount.SCHEME_SIP, peerDisplay != null ? peerDisplay : "unknown", null);
        extras.putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, addr);
        extras.putString(EXTRA_PEER_DISPLAY, peerDisplay);
        extras.putString(EXTRA_PEER_URI, peerUri);
        try {
            tm.addNewIncomingCall(getHandle(ctx), extras);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
