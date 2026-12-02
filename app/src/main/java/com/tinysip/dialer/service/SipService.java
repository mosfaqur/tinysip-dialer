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
import com.tinysip.dialer.model.ContactsHelper;
import com.tinysip.dialer.model.SipAccount;
import com.tinysip.dialer.model.SmsRecord;
import com.tinysip.dialer.sip.SipClient;
import com.tinysip.dialer.ui.MainActivity;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Lightweight foreground service managing simultaneous SIP account slots,
 * audio routing, wake locks during calls, and notification actions.
 */
public final class SipService extends Service {
    public static final String ACTION_ANSWER = "com.tinysip.dialer.ACTION_ANSWER";
    public static final String ACTION_HANGUP = "com.tinysip.dialer.ACTION_HANGUP";
    public static final String ACTION_REGISTER = "com.tinysip.dialer.ACTION_REGISTER";

    private static final String CHANNEL_STATUS = "tinysip_status";
    private static final String CHANNEL_CALL = "tinysip_call";
    private static final String CHANNEL_SMS = "tinysip_sms";
    private static final int NOTIF_ID = 1001;
    private static final int SMS_NOTIF_BASE = 2000;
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

        void onSmsUpdated();

        void onLogUpdated();
    }

    public static final class AccountStatus {
        public final String id;
        public final String label;
        public final SipClient.RegState regState;
        public final String regDetail;
        public final boolean outgoingOnly;
        public final boolean active;

        public AccountStatus(String id, String label, SipClient.RegState regState,
                             String regDetail, boolean outgoingOnly, boolean active) {
            this.id = id;
            this.label = label;
            this.regState = regState;
            this.regDetail = regDetail;
            this.outgoingOnly = outgoingOnly;
            this.active = active;
        }
    }

    private static final class AccountSlot {
        SipAccount account;
        SipClient client;
        String sig;
        boolean retired = false;
        SipClient.RegState regState = SipClient.RegState.UNREGISTERED;
        String regDetail = "";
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
    private final Map<String, AccountSlot> slots = new LinkedHashMap<>();

    private SipConnectionService.SipConnection telecomConnection;
    private boolean telecomManaged = false;
    private volatile String pendingTelecomAccountId = "";
    private AccountSlot activeCallSlot;
    private String activeCallLine = "";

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

        promoteForeground(false);
        registerNetworkCallback();
        reloadAndRegister();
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
        List<AccountSlot> toClose;
        synchronized (slots) {
            toClose = new ArrayList<>(slots.values());
            slots.clear();
            activeCallSlot = null;
        }
        for (AccountSlot slot : toClose) {
            if (slot.client != null) slot.client.shutdown();
        }
        super.onDestroy();
    }

    public void setUiCallback(UiCallback cb) {
        this.uiCallback = cb;
        notifyUi();
    }

    public List<AccountStatus> getAccountStatuses() {
        String activeId = SipAccount.getActiveId(this);
        List<AccountStatus> out = new ArrayList<>();
        synchronized (slots) {
            for (AccountSlot s : slots.values()) {
                out.add(new AccountStatus(
                        s.account.id,
                        s.account.getShortLabel(),
                        s.regState,
                        s.regDetail,
                        s.account.outgoingOnly,
                        s.account.id.equals(activeId)));
            }
        }
        return out;
    }

    public String getActiveCallLine() {
        return activeCallLine;
    }

    public void setActiveAccount(String accountId) {
        if (accountId == null || accountId.isEmpty()) return;
        SipAccount.setActiveId(this, accountId);
        TelecomHelper.registerPhoneAccount(this, SipAccount.load(this));
        recomputeSummaryStatus();
        notifyUi();
        updateNotification();
    }

    public void reloadAndRegister() {
        List<SipAccount> all = SipAccount.loadAll(this);
        Map<String, SipAccount> desired = new LinkedHashMap<>();
        for (SipAccount a : all) {
            if (a.enabled && a.isConfigured()) {
                desired.put(a.id, a);
            }
        }

        List<AccountSlot> toShutdown = new ArrayList<>();
        Map<AccountSlot, SipAccount> toStart = new LinkedHashMap<>();

        synchronized (slots) {
            Iterator<Map.Entry<String, AccountSlot>> it = slots.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, AccountSlot> e = it.next();
                SipAccount nextAcc = desired.get(e.getKey());
                AccountSlot existing = e.getValue();
                if (nextAcc == null || !nextAcc.signature().equals(existing.sig)) {
                    it.remove();
                    if (existing == activeCallSlot && callState != SipClient.CallState.IDLE) {
                        existing.retired = true;
                    } else {
                        toShutdown.add(existing);
                    }
                }
            }

            Map<String, AccountSlot> reordered = new LinkedHashMap<>();
            for (SipAccount a : desired.values()) {
                AccountSlot slot = slots.get(a.id);
                if (slot == null) {
                    slot = createSlotLocked(a);
                    toStart.put(slot, a);
                } else {
                    slot.account = a;
                    if (slot.regState == SipClient.RegState.UNREGISTERED
                            || slot.regState == SipClient.RegState.ERROR) {
                        toStart.put(slot, a);
                    }
                }
                reordered.put(a.id, slot);
            }
            slots.clear();
            slots.putAll(reordered);
        }

        for (AccountSlot old : toShutdown) {
            if (old.client != null) old.client.shutdown();
        }
        for (Map.Entry<AccountSlot, SipAccount> entry : toStart.entrySet()) {
            startSlot(entry.getKey(), entry.getValue());
        }

        TelecomHelper.registerPhoneAccount(this, SipAccount.load(this));
        recomputeSummaryStatus();
        notifyUi();
        updateNotification();
    }

    public void unregister() {
        List<AccountSlot> current;
        synchronized (slots) {
            current = new ArrayList<>(slots.values());
        }
        for (AccountSlot s : current) {
            if (s.client != null) s.client.unregister();
        }
    }

    public void registerAccount(String accountId) {
        AccountSlot slot;
        synchronized (slots) {
            slot = slots.get(accountId);
        }
        if (slot != null && slot.client != null) {
            if (slot.account.outgoingOnly) slot.client.setOutgoingOnly(slot.account);
            else slot.client.startRegister(slot.account);
        }
    }

    public void unregisterAccount(String accountId) {
        AccountSlot slot;
        synchronized (slots) {
            slot = slots.get(accountId);
        }
        if (slot != null && slot.client != null) {
            slot.client.unregister();
        }
    }

    public void makeCall(String target) {
        makeCall(SipAccount.getActiveId(this), target);
    }

    public void makeCall(String accountId, String target) {
        SipAccount acc = resolveAccount(accountId);
        if (acc == null || !acc.isConfigured()) {
            callDetail = "Configure SIP account first";
            notifyUi();
            return;
        }
        pendingTelecomAccountId = acc.id;
        if (TelecomHelper.placeCall(this, target)) {
            return;
        }
        telecomManaged = false;
        telecomConnection = null;
        startInternalOutgoingCall(acc.id, target);
    }

    public void attachTelecomOutgoing(SipConnectionService.SipConnection conn, String target) {
        this.telecomConnection = conn;
        this.telecomManaged = true;
        String chosenId = pendingTelecomAccountId;
        pendingTelecomAccountId = "";
        startInternalOutgoingCall(chosenId, target);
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
        AccountSlot slot = activeCallSlot;
        if (slot != null && slot.client != null) slot.client.setHold(onHold);
        notifyUi();
    }

    public void onTelecomMuteChanged(boolean isMuted) {
        muted = isMuted;
        AccountSlot slot = activeCallSlot;
        if (slot != null && slot.client != null) slot.client.setMuted(muted);
        notifyUi();
    }

    private void startInternalOutgoingCall(String accountId, String target) {
        SipAccount acc = resolveAccount(accountId);
        if (acc == null || !acc.isConfigured()) {
            if (telecomConnection != null) {
                telecomConnection.closeWithCause(DisconnectCause.ERROR, "Account not configured");
                telecomConnection = null;
                telecomManaged = false;
            }
            return;
        }
        AccountSlot slot = ensureSlotForAccount(acc);
        activeCallSlot = slot;
        activeCallLine = acc.getShortLabel();
        muted = false;
        onHold = false;
        speaker = false;
        callWasIncoming = false;
        callConnectedSinceMs = 0L;
        promoteForeground(true);
        slot.client.makeCall(acc, target);
    }

    public void answerCall() {
        stopTones();
        promoteForeground(true);
        AccountSlot slot = activeCallSlot;
        if (slot != null && slot.client != null) slot.client.answerCall();
    }

    public void hangup() {
        stopTones();
        AccountSlot slot = activeCallSlot;
        if (slot != null && slot.client != null) slot.client.hangup();
    }

    public void toggleMute() {
        muted = !muted;
        AccountSlot slot = activeCallSlot;
        if (slot != null && slot.client != null) slot.client.setMuted(muted);
        notifyUi();
    }

    public void toggleHold() {
        onHold = !onHold;
        AccountSlot slot = activeCallSlot;
        if (slot != null && slot.client != null) slot.client.setHold(onHold);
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
        AccountSlot slot = activeCallSlot;
        if (slot != null && slot.client != null) slot.client.sendDtmf(digit);
    }

    public void sendSms(String rawTarget, String body) {
        sendSms(SipAccount.getActiveId(this), rawTarget, body);
    }

    public void sendSms(String accountId, String rawTarget, String body) {
        SipAccount acc = resolveAccount(accountId);
        long id = SmsRecord.nextId();
        String peer = normalizeSmsPeer(rawTarget, acc);
        String accId = acc != null ? acc.id : "";
        SmsRecord rec = new SmsRecord(id, peer, body, true, System.currentTimeMillis(),
                SmsRecord.STATUS_SENDING, "Sending...", accId);
        SmsRecord.add(this, rec);
        if (uiCallback != null) uiCallback.onSmsUpdated();
        if (acc == null || !acc.isConfigured()) {
            onSmsStatusChanged(id, false, "Configure SIP account first");
            return;
        }
        AccountSlot slot = ensureSlotForAccount(acc);
        slot.client.sendSms(acc, id, rawTarget, body);
    }

    private static String normalizeSmsPeer(String raw, SipAccount acc) {
        String s = raw == null ? "" : raw.trim();
        if (s.startsWith("sip:") || s.startsWith("sips:")) {
            s = s.substring(s.indexOf(':') + 1);
        }
        if (!s.contains("@") && acc != null && !acc.server.isEmpty()) {
            return s + "@" + acc.server;
        }
        return s;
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

    // --- Slot Lifecycle & Callbacks ---

    private SipAccount resolveAccount(String accountId) {
        if (accountId != null && !accountId.isEmpty()) {
            SipAccount match = SipAccount.loadById(this, accountId);
            if (match != null && match.isConfigured()) return match;
        }
        SipAccount def = SipAccount.load(this);
        return def.isConfigured() ? def : null;
    }

    private AccountSlot createSlotLocked(SipAccount acc) {
        final AccountSlot slot = new AccountSlot();
        slot.account = acc;
        slot.sig = acc.signature();
        slot.regState = acc.outgoingOnly ? SipClient.RegState.OUTGOING_ONLY : SipClient.RegState.UNREGISTERED;
        slot.regDetail = acc.outgoingOnly ? ("Outgoing only · " + acc.getShortLabel()) : acc.getShortLabel();
        slot.client = new SipClient(new SipClient.Listener() {
            @Override
            public void onRegistrationChanged(SipClient.RegState state, String detail) {
                onSlotRegistrationChanged(slot, state, detail);
            }

            @Override
            public void onCallStateChanged(SipClient.CallState state, String pd, String pu, String detail) {
                onSlotCallStateChanged(slot, state, pd, pu, detail);
            }

            @Override
            public void onSmsReceived(String peerDisplay, String peerUri, String body) {
                onSlotSmsReceived(slot, peerDisplay, peerUri, body);
            }

            @Override
            public void onSmsStatusChanged(long smsId, boolean delivered, String detail) {
                SipService.this.onSmsStatusChanged(smsId, delivered, detail);
            }

            @Override
            public void onLog(String line) {
                onSlotLog(slot, line);
            }
        });
        return slot;
    }

    private AccountSlot ensureSlotForAccount(SipAccount acc) {
        AccountSlot created = null;
        synchronized (slots) {
            AccountSlot existing = slots.get(acc.id);
            if (existing != null) return existing;
            created = createSlotLocked(acc);
            slots.put(acc.id, created);
        }
        if (created.account.outgoingOnly) {
            created.client.setOutgoingOnly(created.account);
        }
        return created;
    }

    private void startSlot(AccountSlot slot, SipAccount acc) {
        if (acc.outgoingOnly) {
            slot.client.setOutgoingOnly(acc);
        } else if (acc.autoRegister) {
            slot.client.startRegister(acc);
        } else {
            onSlotRegistrationChanged(slot, SipClient.RegState.UNREGISTERED,
                    acc.getShortLabel() + " (Tap to register)");
        }
    }

    private void onSlotRegistrationChanged(AccountSlot slot, SipClient.RegState state, String detail) {
        slot.regState = state;
        slot.regDetail = detail != null ? detail : "";
        recomputeSummaryStatus();
        notifyUi();
        updateNotification();
    }

    private void recomputeSummaryStatus() {
        List<AccountSlot> list;
        synchronized (slots) {
            list = new ArrayList<>(slots.values());
        }
        if (list.isEmpty()) {
            regState = SipClient.RegState.UNREGISTERED;
            regDetail = "Not configured";
            return;
        }
        String activeId = SipAccount.getActiveId(this);
        AccountSlot primary = list.get(0);
        for (AccountSlot s : list) {
            if (s.account.id.equals(activeId)) {
                primary = s;
                break;
            }
        }
        if (list.size() == 1) {
            regState = primary.regState;
            regDetail = primary.regDetail;
            return;
        }

        int readyCount = 0;
        boolean anyReg = false;
        boolean anyIng = false;
        for (AccountSlot s : list) {
            if (s.regState == SipClient.RegState.REGISTERED) {
                readyCount++;
                anyReg = true;
            } else if (s.regState == SipClient.RegState.OUTGOING_ONLY) {
                readyCount++;
            } else if (s.regState == SipClient.RegState.REGISTERING) {
                anyIng = true;
            }
        }
        if (primary.regState == SipClient.RegState.REGISTERED || anyReg) {
            regState = primary.regState == SipClient.RegState.REGISTERED
                    ? SipClient.RegState.REGISTERED
                    : (anyIng ? SipClient.RegState.REGISTERING : SipClient.RegState.REGISTERED);
        } else if (anyIng) {
            regState = SipClient.RegState.REGISTERING;
        } else {
            regState = primary.regState;
        }
        regDetail = primary.account.getShortLabel() + " (" + readyCount + "/" + list.size() + ")";
    }

    private void onSlotCallStateChanged(AccountSlot slot, SipClient.CallState state,
                                        String peerDisplay, String peerUri, String detail) {
        if (activeCallSlot != null && activeCallSlot != slot && callState != SipClient.CallState.IDLE) {
            if (state == SipClient.CallState.RINGING_IN && slot.client != null) {
                onSlotLog(slot, "Rejected incoming call: busy on " + activeCallLine);
                slot.client.hangup();
            }
            return;
        }

        SipClient.CallState prev = this.callState;
        activeCallSlot = slot;
        activeCallLine = slot.account.getShortLabel();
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
            activeCallSlot = null;
            activeCallLine = "";
            if (slot.retired && slot.client != null) {
                slot.client.shutdown();
            }
        }

        notifyUi();
        updateNotification();
    }

    private void onSlotSmsReceived(AccountSlot slot, String peerDisplay, String peerUri, String body) {
        String peer = (peerUri != null && !peerUri.isEmpty()) ? peerUri : peerDisplay;
        SmsRecord rec = new SmsRecord(SmsRecord.nextId(), peer, body, false,
                System.currentTimeMillis(), SmsRecord.STATUS_RECEIVED, "", slot.account.id);
        SmsRecord.add(this, rec);
        if (uiCallback != null) uiCallback.onSmsUpdated();
        showIncomingSmsNotification(rec.peer, peerDisplay, body, slot.account);
    }

    private void onSmsStatusChanged(long smsId, boolean delivered, String detail) {
        SmsRecord.updateStatus(this, smsId,
                delivered ? SmsRecord.STATUS_SENT : SmsRecord.STATUS_FAILED, detail);
        if (uiCallback != null) uiCallback.onSmsUpdated();
    }

    private void showIncomingSmsNotification(String peer, String peerDisplay, String body, SipAccount acc) {
        if (notificationManager == null) return;
        String resolved = ContactsHelper.lookupName(this, peer);
        String title = !resolved.isEmpty() ? resolved
                : ((peerDisplay != null && !peerDisplay.isEmpty()) ? peerDisplay : peer);
        int slotCount;
        synchronized (slots) {
            slotCount = slots.size();
        }
        if (slotCount > 1 && acc != null) {
            title += " · " + acc.username;
        }

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.putExtra(MainActivity.EXTRA_SMS_PEER, peer);
        if (acc != null) {
            openIntent.putExtra(MainActivity.EXTRA_SMS_ACCOUNT_ID, acc.id);
        }
        openIntent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT |
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, Math.abs(peer.hashCode()), openIntent, piFlags);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_SMS)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_chat)
         .setContentTitle(title)
         .setContentText(body)
         .setContentIntent(pi)
         .setAutoCancel(true);
        notificationManager.notify(SMS_NOTIF_BASE + (Math.abs(peer.hashCode()) % 500), b.build());
    }

    private void onSlotLog(AccountSlot slot, String line) {
        int slotCount;
        synchronized (slots) {
            slotCount = slots.size();
        }
        String prefix = (slotCount > 1 && slot != null && slot.account != null)
                ? ("[" + slot.account.username + "] ")
                : "";
        String entry = logTimeFmt.format(new Date()) + " " + prefix + line;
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
            title = "Incoming SIP Call" + (!activeCallLine.isEmpty() ? " · " + activeCallLine : "");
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
                List<AccountSlot> toRecover = new ArrayList<>();
                synchronized (slots) {
                    for (AccountSlot s : slots.values()) {
                        SipAccount acc = s.account;
                        if (acc != null && acc.enabled && acc.isConfigured()
                                && acc.autoRegister && !acc.outgoingOnly
                                && (s.regState == SipClient.RegState.ERROR
                                || s.regState == SipClient.RegState.UNREGISTERED)) {
                            toRecover.add(s);
                        }
                    }
                }
                for (AccountSlot s : toRecover) {
                    s.client.startRegister(s.account);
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

        NotificationChannel smsCh = new NotificationChannel(
                CHANNEL_SMS, "SIP Messages", NotificationManager.IMPORTANCE_HIGH);
        notificationManager.createNotificationChannel(smsCh);
    }
}
