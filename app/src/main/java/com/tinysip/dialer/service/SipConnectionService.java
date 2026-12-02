package com.tinysip.dialer.service;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.telecom.CallAudioState;
import android.telecom.Connection;
import android.telecom.ConnectionRequest;
import android.telecom.ConnectionService;
import android.telecom.DisconnectCause;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;

import com.tinysip.dialer.model.SipAccount;

/**
 * Android Telecom ConnectionService bridging the stock Phone dialer / InCallUI
 * to TinySip's SIP and RTP engine in SipService.
 */
public final class SipConnectionService extends ConnectionService {
    public static final class SipConnection extends Connection {
        private SipService service;
        private boolean answered = false;

        public SipConnection() {
            setAudioModeIsVoip(true);
            setConnectionCapabilities(
                    CAPABILITY_HOLD | CAPABILITY_SUPPORT_HOLD | CAPABILITY_MUTE);
        }

        void attachService(SipService svc) {
            this.service = svc;
        }

        @Override
        public void onAnswer() {
            answered = true;
            if (service != null) {
                service.answerCall();
            }
        }

        @Override
        public void onReject() {
            if (service != null) {
                service.hangup();
            }
            closeWithCause(DisconnectCause.REJECTED, "Rejected");
        }

        @Override
        public void onDisconnect() {
            if (service != null) {
                service.hangup();
            }
            closeWithCause(answered ? DisconnectCause.LOCAL : DisconnectCause.CANCELED, "Disconnected");
        }

        @Override
        public void onAbort() {
            if (service != null) {
                service.hangup();
            }
            closeWithCause(DisconnectCause.CANCELED, "Aborted");
        }

        @Override
        public void onHold() {
            if (service != null) {
                service.setHoldFromTelecom(true);
            }
            setOnHold();
        }

        @Override
        public void onUnhold() {
            if (service != null) {
                service.setHoldFromTelecom(false);
            }
            setActive();
        }

        @Override
        public void onPlayDtmfTone(char c) {
            if (service != null) {
                service.sendDtmf(c);
            }
        }

        @Override
        public void onCallAudioStateChanged(CallAudioState state) {
            if (service != null && state != null) {
                service.onTelecomMuteChanged(state.isMuted());
            }
        }

        public void markConnected() {
            answered = true;
            setRingbackRequested(false);
            setActive();
        }

        public void closeWithCause(int causeCode, String reason) {
            setRingbackRequested(false);
            if (getState() != STATE_DISCONNECTED) {
                setDisconnected(new DisconnectCause(causeCode, reason));
                destroy();
            }
        }
    }

    @Override
    public Connection onCreateOutgoingConnection(PhoneAccountHandle account, ConnectionRequest request) {
        Uri address = request.getAddress();
        if (address == null) {
            return Connection.createFailedConnection(new DisconnectCause(DisconnectCause.ERROR, "Empty address"));
        }

        SipAccount acc = SipAccount.load(this);
        if (!acc.isConfigured()) {
            return Connection.createFailedConnection(
                    new DisconnectCause(DisconnectCause.ERROR, "Configure TinySip account first"));
        }

        final String target = extractDialTarget(address);
        final SipConnection conn = new SipConnection();
        conn.setAddress(address, TelecomManager.PRESENTATION_ALLOWED);
        conn.setCallerDisplayName(target, TelecomManager.PRESENTATION_ALLOWED);
        conn.setInitializing();
        conn.setDialing();

        dispatchToService(svc -> {
            conn.attachService(svc);
            svc.attachTelecomOutgoing(conn, target);
        });
        return conn;
    }

    @Override
    public Connection onCreateIncomingConnection(PhoneAccountHandle account, ConnectionRequest request) {
        Bundle extras = request.getExtras();
        String peerDisplay = extras != null ? extras.getString(TelecomHelper.EXTRA_PEER_DISPLAY, "SIP Call") : "SIP Call";
        String peerUri = extras != null ? extras.getString(TelecomHelper.EXTRA_PEER_URI, "") : "";
        Uri address = request.getAddress();
        if (address == null && !peerUri.isEmpty()) {
            address = Uri.parse(peerUri);
        }

        final SipConnection conn = new SipConnection();
        if (address != null) {
            conn.setAddress(address, TelecomManager.PRESENTATION_ALLOWED);
        }
        conn.setCallerDisplayName(peerDisplay, TelecomManager.PRESENTATION_ALLOWED);
        conn.setRinging();

        dispatchToService(svc -> {
            conn.attachService(svc);
            svc.attachTelecomIncoming(conn);
        });
        return conn;
    }

    private interface ServiceTask {
        void run(SipService svc);
    }

    private void dispatchToService(final ServiceTask task) {
        SipService existing = SipService.getActiveInstance();
        if (existing != null) {
            task.run(existing);
            return;
        }
        Intent svcIntent = new Intent(this, SipService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svcIntent);
        } else {
            startService(svcIntent);
        }
        bindService(svcIntent, new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                SipService svc = ((SipService.LocalBinder) binder).getService();
                task.run(svc);
                try {
                    unbindService(this);
                } catch (Exception ignored) {
                }
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
            }
        }, Context.BIND_AUTO_CREATE);
    }

    private static String extractDialTarget(Uri address) {
        String ssp = address.getSchemeSpecificPart();
        if ("sip".equalsIgnoreCase(address.getScheme()) || "sips".equalsIgnoreCase(address.getScheme())) {
            return address.toString();
        }
        return ssp != null ? ssp : address.toString();
    }
}
