package com.tinysip.dialer.service;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.media.ToneGenerator;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.telecom.DisconnectCause;

import com.tinysip.dialer.R;
import com.tinysip.dialer.model.CallRecord;
import com.tinysip.dialer.model.SipAccount;
import com.tinysip.dialer.sip.SipClient;
import com.tinysip.dialer.ui.MainActivity;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * Lightweight foreground service managing SIP registration, audio routing,
 * wake locks during calls, and notification actions.
 */
public final class SipService extends Service implements SipClient.Listener {
    public static final String ACTION_ANSWER = "com.tinysip.dialer.ACTION_ANSWER";
    public static final String ACTION_HANGUP = "com.tinysip.dialer.ACTION_HANGUP";
    public static final String ACTION_REGISTER = "com.tinysip.dialer.ACTION_REGISTER";

    private static final String CHANNEL_STATUS = "tinysip_status";
    private static final String CHANNEL_CALL = "tinysip_call";
    private static final int NOTIF_ID = 1001;
    private static final int MAX_LOG_LINES = 80;

    public interface UiCallback {
        void onStateChanged(
                SipClient.RegState regState,
                String regDetail,
                SipClient.CallState callState,
                String peerDisplay,
                String peerUri,
                String callDetail,
                long connectedSinceMs,
                boolean muted,
                boolean onHold,
                boolean speaker);

        void onLogUpdated();
    }

    public final class LocalBinder extends Binder {
        public SipService getService() {
            return SipService.this;
        }
    }

    private final IBinder binder = new LocalBinder();
    private static volatile SipService activeInstance;
    private final ArrayDeque<String> logs = new ArrayDeque<>(MAX_LOG_LINES);
    private final SimpleDateFormat logTimeFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private SipClient sipClient;
    private SipConnectionService.SipConnection telecomConnection;
    private boolean telecomManaged = false;
    private SipAccount account;
    private AudioManager audioManager;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private NotificationManager notificationManager;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private Ringtone ringtone;
    private ToneGenerator ringbackTone;
    private AudioFocusRequest focusRequest;

    private UiCallback uiCallback;
    private SipClient.RegState regState = SipClient.RegState.UNREGISTERED;
    private String regDetail = "Not registered";
    private SipClient.CallState callState = SipClient.CallState.IDLE;
    private String peerDisplay = "";
    private String peerUri = "";
    private String callDetail = "";
    private long callConnectedSinceMs = 0L;
    private boolean callWasIncoming = false;
    private boolean muted = false;
    private boolean onHold = false;
    private boolean speaker = false;

    public static SipService getActiveInstance() {
        return activeInstance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        activeInstance = this;
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        notificationManager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        createNotificationChannels();

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TinySip:CallWake");
            wakeLock.setReferenceCounted(false);
        }
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifiLock = wm.createWifiLock(mode, "TinySip:Wifi");
            wifiLock.setReferenceCounted(false);
        }

        sipClient = new SipClient(this);
        account = SipAccount.load(this);
        TelecomHelper.registerPhoneAccount(this, account);
        promoteForeground(false);
        registerNetworkCallback();

        if (account.isConfigured()) {
            if (account.outgoingOnly) {
                sipClient.setOutgoingOnly(account);
            } else if (account.autoRegister) {
                sipClient.startRegister(account);
            }
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            String act = intent.getAction();
            if (ACTION_ANSWER.equals(act)) {
                answerCall();
            } else if (ACTION_HANGUP.equals(act)) {
                hangup();
            } else if (ACTION_REGISTER.equals(act)) {
                reloadAndRegister();
            }
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        activeInstance = null;
        unregisterNetworkCallback();
        stopTones();
        releaseCallResources();
        if (sipClient != null) {
            sipClient.shutdown();
        }
        super.onDestroy();
    }

    public void setUiCallback(UiCallback cb) {
        this.uiCallback = cb;
        notifyUi();
    }

    public void reloadAndRegister() {
        account = SipAccount.load(this);
        TelecomHelper.registerPhoneAccount(this, account);
        if (account.isConfigured()) {
            if (account.outgoingOnly) {
                sipClient.setOutgoingOnly(account);
            } else {
                sipClient.startRegister(account);
            }
        } else {
            regState = SipClient.RegState.UNREGISTERED;
            regDetail = "Account not configured";
            notifyUi();
            updateNotification();
        }
    }

    public void unregister() {
        sipClient.unregister();
    }

    public void makeCall(String target) {
        account = SipAccount.load(this);
        if (!account.isConfigured()) {
            callDetail = "Configure SIP account first";
            notifyUi();
            return;
        }
        if (TelecomHelper.placeCall(this, target)) {
            return;
        }
        telecomManaged = false;
        telecomConnection = null;
        startInternalOutgoingCall(target);
    }

    public void attachTelecomOutgoing(SipConnectionService.SipConnection conn, String target) {
        this.telecomConnection = conn;
        this.telecomManaged = true;
        startInternalOutgoingCall(target);
    }

    public void attachTelecomIncoming(SipConnectionService.SipConnection conn) {
        this.telecomConnection = conn;
        this.telecomManaged = true;
        if (callState == SipClient.CallState.IDLE) {
            conn.closeWithCause(DisconnectCause.CANCELED, "Call already ended");
            this.telecomConnection = null;
            this.telecomManaged = false;
        } else if (callState == SipClient.CallState.IN_CALL) {
            conn.markConnected();
        }
    }

    public void setHoldFromTelecom(boolean hold) {
        onHold = hold;
        sipClient.setHold(onHold);
        notifyUi();
    }

    public void onTelecomMuteChanged(boolean isMuted) {
        muted = isMuted;
        sipClient.setMuted(muted);
        notifyUi();
    }

    private void startInternalOutgoingCall(String target) {
        account = SipAccount.load(this);
        if (!account.isConfigured()) {
            if (telecomConnection != null) {
                telecomConnection.closeWithCause(DisconnectCause.ERROR, "Account not configured");
                telecomConnection = null;
                telecomManaged = false;
            }
            return;
        }
        muted = false;
        onHold = false;
        speaker = false;
        callWasIncoming = false;
        callConnectedSinceMs = 0L;
        promoteForeground(true);
        sipClient.makeCall(account, target);
    }

    public void answerCall() {
        stopTones();
        promoteForeground(true);
        sipClient.answerCall();
    }

    public void hangup() {
        stopTones();
        sipClient.hangup();
    }

    public void toggleMute() {
        muted = !muted;
        sipClient.setMuted(muted);
        notifyUi();
    }

    public void toggleHold() {
        onHold = !onHold;
        sipClient.setHold(onHold);
        notifyUi();
    }

    public void toggleSpeaker() {
        speaker = !speaker;
        if (audioManager != null) {
            audioManager.setSpeakerphoneOn(speaker);
        }
        notifyUi();
    }

    public void sendDtmf(char digit) {
        sipClient.sendDtmf(digit);
    }

    public String getLogsText() {
        synchronized (logs) {
            StringBuilder sb = new StringBuilder();
            for (String line : logs) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        }
    }

    public void clearLogs() {
        synchronized (logs) {
            logs.clear();
        }
        if (uiCallback != null) uiCallback.onLogUpdated();
    }

    // --- SipClient.Listener ---

    @Override
    public void onRegistrationChanged(SipClient.RegState state, String detail) {
        this.regState = state;
        this.regDetail = detail != null ? detail : "";
        notifyUi();
        updateNotification();
    }

    @Override
    public void onCallStateChanged(SipClient.CallState state, String peerDisplay, String peerUri, String detail) {
        SipClient.CallState prev = this.callState;
        this.callState = state;
        if (peerDisplay != null && !peerDisplay.isEmpty()) this.peerDisplay = peerDisplay;
        if (peerUri != null && !peerUri.isEmpty()) this.peerUri = peerUri;
        this.callDetail = detail != null ? detail : "";

        if (state == SipClient.CallState.RINGING_IN) {
            callWasIncoming = true;
            callConnectedSinceMs = 0L;
            boolean handedToTelecom = TelecomHelper.addIncomingCall(this, this.peerDisplay, this.peerUri);
            telecomManaged = handedToTelecom;
            acquireCallResources();
            if (!handedToTelecom) {
                startRingtone();
                launchIncomingUi();
            }
        } else if (state == SipClient.CallState.CALLING) {
            callWasIncoming = false;
            callConnectedSinceMs = 0L;
            acquireCallResources();
        } else if (state == SipClient.CallState.RINGING_OUT) {
            if (telecomManaged && telecomConnection != null && TelecomHelper.isSupported()) {
                telecomConnection.setRingbackRequested(true);
            } else {
                startRingback();
            }
        } else if (state == SipClient.CallState.IN_CALL) {
            stopTones();
            if (callConnectedSinceMs == 0L) {
                callConnectedSinceMs = System.currentTimeMillis();
            }
            promoteForeground(true);
            acquireCallResources();
            if (telecomManaged && telecomConnection != null) {
                telecomConnection.markConnected();
            }
        } else if (state == SipClient.CallState.IDLE) {
            stopTones();
            if (telecomConnection != null) {
                int cause = "Remote hangup".equals(detail)
                        ? DisconnectCause.REMOTE
                        : ("Caller cancelled".equals(detail) ? DisconnectCause.MISSED : DisconnectCause.LOCAL);
                telecomConnection.closeWithCause(cause, this.callDetail);
                telecomConnection = null;
            }
            telecomManaged = false;
            if (prev != SipClient.CallState.IDLE && this.peerDisplay != null && !this.peerDisplay.isEmpty()) {
                int dir;
                int durSec = 0;
                if (callConnectedSinceMs > 0L) {
                    dir = callWasIncoming ? CallRecord.DIR_INCOMING : CallRecord.DIR_OUTGOING;
                    durSec = (int) ((System.currentTimeMillis() - callConnectedSinceMs) / 1000L);
                } else {
                    dir = callWasIncoming ? CallRecord.DIR_MISSED : CallRecord.DIR_OUTGOING;
                }
                CallRecord.add(this, new CallRecord(this.peerDisplay, dir, System.currentTimeMillis(), durSec));
            }
            callConnectedSinceMs = 0L;
            muted = false;
            onHold = false;
            speaker = false;
            releaseCallResources();
            promoteForeground(false);
        }

        notifyUi();
        updateNotification();
    }

    @Override
    public void onLog(String line) {
        String entry = logTimeFmt.format(new Date()) + " " + line;
        synchronized (logs) {
            if (logs.size() >= MAX_LOG_LINES) {
                logs.removeFirst();
            }
            logs.addLast(entry);
        }
        if (uiCallback != null) uiCallback.onLogUpdated();
    }

    private void notifyUi() {
        UiCallback cb = this.uiCallback;
        if (cb != null) {
            cb.onStateChanged(regState, regDetail, callState, peerDisplay, peerUri, callDetail,
                    callConnectedSinceMs, muted, onHold, speaker);
        }
    }

    private void launchIncomingUi() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        try {
            startActivity(i);
        } catch (Exception ignored) {
        }
    }

    private void acquireCallResources() {
        if (wakeLock != null && !wakeLock.isHeld()) {
            wakeLock.acquire(4 * 60 * 60 * 1000L);
        }
        if (wifiLock != null && !wifiLock.isHeld()) {
            wifiLock.acquire();
        }
        if (telecomManaged) {
            // Telecom / InCallUI owns AudioManager mode, focus, and route
            return;
        }
        if (audioManager != null) {
            audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
            audioManager.setSpeakerphoneOn(speaker);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (focusRequest == null) {
                    focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                            .setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build())
                            .build();
                }
                audioManager.requestAudioFocus(focusRequest);
            } else {
                audioManager.requestAudioFocus(null, AudioManager.STREAM_VOICE_CALL,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
            }
        }
    }

    private void releaseCallResources() {
        if (audioManager != null) {
            audioManager.setSpeakerphoneOn(false);
            audioManager.setMode(AudioManager.MODE_NORMAL);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusRequest != null) {
                audioManager.abandonAudioFocusRequest(focusRequest);
            } else {
                audioManager.abandonAudioFocus(null);
            }
        }
        if (wifiLock != null && wifiLock.isHeld()) {
            wifiLock.release();
        }
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
    }

    private void startRingtone() {
        stopTones();
        try {
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            ringtone = RingtoneManager.getRingtone(this, uri);
            if (ringtone != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    ringtone.setLooping(true);
                }
                ringtone.play();
            }
        } catch (Exception ignored) {
        }
    }

    private void startRingback() {
        stopTones();
        try {
            ringbackTone = new ToneGenerator(AudioManager.STREAM_VOICE_CALL, 55);
            ringbackTone.startTone(ToneGenerator.TONE_SUP_RINGTONE);
        } catch (Exception ignored) {
        }
    }

    private void stopTones() {
        if (ringtone != null) {
            try { ringtone.stop(); } catch (Exception ignored) {}
            ringtone = null;
        }
        if (ringbackTone != null) {
            try { ringbackTone.stopTone(); } catch (Exception ignored) {}
            try { ringbackTone.release(); } catch (Exception ignored) {}
            ringbackTone = null;
        }
    }

    private void promoteForeground(boolean includeMic) {
        Notification notif = buildNotification();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            boolean hasMicPerm = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            int fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
            if (includeMic && hasMicPerm) {
                fgsType |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            }
            startForeground(NOTIF_ID, notif, fgsType);
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, notif);
        }
    }

    private void updateNotification() {
        if (notificationManager != null) {
            notificationManager.notify(NOTIF_ID, buildNotification());
        }
    }

    private Notification buildNotification() {
        boolean isCall = callState != SipClient.CallState.IDLE;
        String channelId = isCall ? CHANNEL_CALL : CHANNEL_STATUS;

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT |
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        String title;
        String text;
        if (callState == SipClient.CallState.RINGING_IN) {
            title = "Incoming SIP Call";
            text = peerDisplay;
        } else if (callState == SipClient.CallState.IN_CALL) {
            title = "In Call: " + peerDisplay;
            text = onHold ? "On Hold" : (muted ? "Muted" : "Connected");
        } else if (callState == SipClient.CallState.CALLING || callState == SipClient.CallState.RINGING_OUT) {
            title = "Calling " + peerDisplay;
            text = callDetail;
        } else {
            title = "TinySip Dialer";
            text = (regState == SipClient.RegState.OUTGOING_ONLY)
                    ? ("Outgoing only · " + regDetail)
                    : regDetail;
        }

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, channelId)
                : new Notification.Builder(this);

        b.setSmallIcon(R.drawable.ic_phone)
         .setContentTitle(title)
         .setContentText(text)
         .setContentIntent(contentPi)
         .setOngoing(true)
         .setOnlyAlertOnce(callState != SipClient.CallState.RINGING_IN);

        if (callState == SipClient.CallState.RINGING_IN) {
            Intent ansIntent = new Intent(this, SipService.class).setAction(ACTION_ANSWER);
            PendingIntent ansPi = PendingIntent.getService(this, 1, ansIntent, piFlags);
            Intent rejIntent = new Intent(this, SipService.class).setAction(ACTION_HANGUP);
            PendingIntent rejPi = PendingIntent.getService(this, 2, rejIntent, piFlags);
            b.addAction(new Notification.Action.Builder(null, "Answer", ansPi).build());
            b.addAction(new Notification.Action.Builder(null, "Decline", rejPi).build());
            b.setFullScreenIntent(contentPi, true);
        } else if (isCall) {
            Intent endIntent = new Intent(this, SipService.class).setAction(ACTION_HANGUP);
            PendingIntent endPi = PendingIntent.getService(this, 2, endIntent, piFlags);
            b.addAction(new Notification.Action.Builder(null, "Hang Up", endPi).build());
        }

        return b.build();
    }

    private void registerNetworkCallback() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return;
        connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (connectivityManager == null) return;
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                SipAccount acc = account;
                if (acc != null && acc.isConfigured() && acc.autoRegister && !acc.outgoingOnly
                        && (regState == SipClient.RegState.ERROR || regState == SipClient.RegState.UNREGISTERED)) {
                    sipClient.startRegister(acc);
                }
            }
        };
        try {
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
        } catch (Exception ignored) {
        }
    }

    private void unregisterNetworkCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N
                && connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {
            }
            networkCallback = null;
        }
    }

    private void createNotificationChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || notificationManager == null) return;
        NotificationChannel statusCh = new NotificationChannel(
                CHANNEL_STATUS, "SIP Status", NotificationManager.IMPORTANCE_LOW);
        statusCh.setShowBadge(false);
        notificationManager.createNotificationChannel(statusCh);

        NotificationChannel callCh = new NotificationChannel(
                CHANNEL_CALL, "Active & Incoming Calls", NotificationManager.IMPORTANCE_HIGH);
        callCh.setSound(null, null);
        notificationManager.createNotificationChannel(callCh);
    }
}
