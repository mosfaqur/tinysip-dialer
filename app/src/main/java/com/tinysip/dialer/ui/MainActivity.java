package com.tinysip.dialer.ui;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.tinysip.dialer.R;
import com.tinysip.dialer.model.CallRecord;
import com.tinysip.dialer.model.ContactsHelper;
import com.tinysip.dialer.model.SipAccount;
import com.tinysip.dialer.model.SipContact;
import com.tinysip.dialer.model.SmsRecord;
import com.tinysip.dialer.service.SipService;
import com.tinysip.dialer.sip.SipClient;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Google Pixel Phone (Material You Dark) native SIP dialer UI with Contacts.
 */
public final class MainActivity extends Activity implements SipService.UiCallback {
    public static final String EXTRA_SMS_PEER = "sms_peer";
    public static final String EXTRA_SMS_ACCOUNT_ID = "sms_account_id";
    private static final int REQ_PERMISSIONS = 101;
    private static final int TAB_RECENTS = 0;
    private static final int TAB_CONTACTS = 1;
    private static final int TAB_MESSAGES = 2;
    private static final int TAB_KEYPAD = 3;

    // Material You Dark palette (Google Pixel Phone)
    private static final int BG_CANVAS = 0xFF111318;
    private static final int BG_SURFACE = 0xFF1B1F27;
    private static final int BG_TONAL = 0xFF222731;
    private static final int ACCENT_PILL = 0xFF004A77;
    private static final int ACCENT_ON_PILL = 0xFFC2E7FF;
    private static final int ACCENT_BLUE = 0xFFA8C7FA;
    private static final int CALL_GREEN = 0xFF1EA446;
    private static final int HANGUP_RED = 0xFFD93025;
    private static final int TEXT_PRIMARY = 0xFFE3E3E3;
    private static final int TEXT_MUTED = 0xFF9AA0A6;

    private static final int[] AVATAR_COLORS = {
            0xFF1E4E79, 0xFF14532D, 0xFF581C87, 0xFF7C2D12, 0xFF134E4A, 0xFF701A75
    };

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService bgExecutor = Executors.newSingleThreadExecutor();
    private SipService sipService;
    private boolean bound = false;

    // Header & tabs
    private LinearLayout idleShell;
    private View statusDot;
    private TextView tvStatus;
    private EditText etNumber;
    private ImageButton btnKbd;
    private ImageButton btnBackspace;
    private TextView tvDialLineChip;
    private DialpadView dialpad;
    private LinearLayout bottomBar;

    private FrameLayout keypadPage;
    private LinearLayout recentsPage;
    private LinearLayout recentsList;
    private TextView tvRecentsEmpty;

    private LinearLayout contactsPage;
    private EditText etContactSearch;
    private LinearLayout contactsPermCard;
    private ListView contactsListView;
    private ContactsAdapter contactsAdapter;
    private TextView tvContactsEmpty;
    private volatile List<SipContact> cachedContacts = new ArrayList<>();
    private volatile boolean contactsLoaded = false;
    private volatile boolean contactsLoading = false;

    private LinearLayout messagesPage;
    private LinearLayout smsThreadsView;
    private TextView tvSmsEmpty;
    private LinearLayout smsThreadsList;
    private LinearLayout smsChatView;
    private TextView tvChatPeerName;
    private TextView tvChatPeerSub;
    private ScrollView smsChatScroll;
    private LinearLayout smsChatMessages;
    private EditText etSmsInput;
    private String activeSmsPeer = "";
    private String activeSmsAccountId = "";

    private FrameLayout tabRecentsPill;
    private ImageView tabRecentsIcon;
    private TextView tabRecentsLabel;
    private FrameLayout tabContactsPill;
    private ImageView tabContactsIcon;
    private TextView tabContactsLabel;
    private FrameLayout tabMessagesPill;
    private ImageView tabMessagesIcon;
    private TextView tabMessagesLabel;
    private FrameLayout tabKeypadPill;
    private ImageView tabKeypadIcon;
    private TextView tabKeypadLabel;
    private int activeTab = TAB_KEYPAD;

    // In-call UI
    private LinearLayout callShell;
    private TextView tvCallBadge;
    private FrameLayout avatarCircle;
    private TextView tvAvatarInitial;
    private ImageView ivAvatarFallback;
    private TextView tvPeerName;
    private TextView tvPeerSub;
    private TextView tvCallTimer;
    private DialpadView inCallDialpad;
    private LinearLayout activeControlsRow;
    private LinearLayout incomingButtonsRow;
    private FrameLayout hangupRow;

    private ImageView ivMutePill;
    private ImageView ivKeypadPill;
    private ImageView ivSpeakerPill;
    private ImageView ivHoldPill;

    private ToneGenerator dtmfFeedback;
    private boolean softKeyboardMode = false;
    private boolean showInCallDtmf = false;

    private SipClient.RegState currentRegState = SipClient.RegState.UNREGISTERED;
    private SipClient.CallState currentCallState = SipClient.CallState.IDLE;
    private long connectedSinceMs = 0L;

    private final Runnable timerTick = new Runnable() {
        @Override
        public void run() {
            if (currentCallState == SipClient.CallState.IN_CALL && connectedSinceMs > 0L) {
                long sec = Math.max(0L, (System.currentTimeMillis() - connectedSinceMs) / 1000L);
                tvCallTimer.setText(String.format(Locale.US, "%02d:%02d", sec / 60, sec % 60));
                uiHandler.postDelayed(this, 1000L);
            }
        }
    };

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            sipService = ((SipService.LocalBinder) service).getService();
            bound = true;
            sipService.setUiCallback(MainActivity.this);
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            bound = false;
            sipService = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        } else {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }

        try {
            dtmfFeedback = new ToneGenerator(AudioManager.STREAM_DTMF, 35);
        } catch (Exception ignored) {
        }

        buildUi();
        handleDialIntent(getIntent());
        requestRequiredPermissions();
        if (ContactsHelper.hasPermission(this)) {
            loadContactsAsync(false);
        }

        Intent svcIntent = new Intent(this, SipService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svcIntent);
        } else {
            startService(svcIntent);
        }
        bindService(svcIntent, conn, Context.BIND_AUTO_CREATE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (activeTab == TAB_RECENTS) populateRecents();
        if (activeTab == TAB_CONTACTS) {
            contactsPermCard.setVisibility(ContactsHelper.hasPermission(this) ? View.GONE : View.VISIBLE);
            if (!contactsLoaded) loadContactsAsync(false);
        }
        if (activeTab == TAB_MESSAGES) {
            if (!activeSmsPeer.isEmpty()) renderSmsChat();
            else renderSmsThreads();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSIONS) {
            loadContactsAsync(true);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleDialIntent(intent);
    }

    private void handleDialIntent(Intent intent) {
        if (intent == null) return;
        String smsPeer = intent.getStringExtra(EXTRA_SMS_PEER);
        if (smsPeer != null && !smsPeer.trim().isEmpty()) {
            String accId = intent.getStringExtra(EXTRA_SMS_ACCOUNT_ID);
            intent.removeExtra(EXTRA_SMS_PEER);
            intent.removeExtra(EXTRA_SMS_ACCOUNT_ID);
            openSmsChat(smsPeer.trim(), accId != null ? accId : "");
            return;
        }
        if (intent.getData() == null) return;
        String uri = intent.getData().toString();
        if ((uri.startsWith("sip:") || uri.startsWith("sips:")) && etNumber != null) {
            etNumber.setText(uri);
            etNumber.setSelection(uri.length());
            switchTab(TAB_KEYPAD);
        }
    }

    @Override
    public void onBackPressed() {
        if (currentCallState == SipClient.CallState.IDLE
                && activeTab == TAB_MESSAGES
                && !activeSmsPeer.isEmpty()) {
            closeSmsChat();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        uiHandler.removeCallbacks(timerTick);
        bgExecutor.shutdownNow();
        if (bound) {
            if (sipService != null) sipService.setUiCallback(null);
            unbindService(conn);
            bound = false;
        }
        if (dtmfFeedback != null) {
            dtmfFeedback.release();
            dtmfFeedback = null;
        }
        super.onDestroy();
    }

    private void buildUi() {
        final FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG_CANVAS);

        // ============================================================
        // 1) IDLE PIXEL PHONE SHELL
        // ============================================================
        idleShell = new LinearLayout(this);
        idleShell.setOrientation(LinearLayout.VERTICAL);
        idleShell.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Pixel Top Status Pill
        LinearLayout topWrap = new LinearLayout(this);
        topWrap.setPadding(dp(14), dp(8), dp(14), dp(4));

        LinearLayout headerPill = new LinearLayout(this);
        headerPill.setOrientation(LinearLayout.HORIZONTAL);
        headerPill.setGravity(Gravity.CENTER_VERTICAL);
        headerPill.setBackground(roundRect(BG_SURFACE, 26, 0));
        headerPill.setPadding(dp(16), dp(6), dp(8), dp(6));
        headerPill.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)));

        statusDot = new View(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(9), dp(9));
        dotLp.rightMargin = dp(10);
        statusDot.setLayoutParams(dotLp);
        statusDot.setBackground(circle(HANGUP_RED));
        headerPill.addView(statusDot);

        tvStatus = new TextView(this);
        tvStatus.setText("Not configured");
        tvStatus.setTextColor(TEXT_PRIMARY);
        tvStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tvStatus.setSingleLine(true);
        tvStatus.setEllipsize(TextUtils.TruncateAt.END);
        tvStatus.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        tvStatus.setOnClickListener(v -> toggleRegisterOrSetup());
        tvStatus.setOnLongClickListener(v -> {
            showAccountSwitcherDialog();
            return true;
        });
        headerPill.addView(tvStatus);

        headerPill.addView(makeHeaderIconBtn(R.drawable.ic_terminal, "SIP Log", v -> showLogsDialog()));
        headerPill.addView(makeHeaderIconBtn(R.drawable.ic_settings, "Settings",
                v -> startActivity(new Intent(this, SettingsActivity.class))));
        topWrap.addView(headerPill);
        idleShell.addView(topWrap);

        // Page Host
        FrameLayout pageHost = new FrameLayout(this);
        pageHost.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // --- KEYPAD PAGE ---
        keypadPage = new FrameLayout(this);
        LinearLayout keypadCol = new LinearLayout(this);
        keypadCol.setOrientation(LinearLayout.VERTICAL);
        keypadCol.setPadding(dp(16), dp(4), dp(16), dp(10));
        keypadCol.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout numRow = new LinearLayout(this);
        numRow.setOrientation(LinearLayout.HORIZONTAL);
        numRow.setGravity(Gravity.CENTER_VERTICAL);
        numRow.setMinimumHeight(dp(72));
        numRow.setPadding(dp(4), dp(10), dp(4), dp(8));
        numRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        btnKbd = makeIconBtn(R.drawable.ic_keyboard, 42, 20, TEXT_MUTED, v -> toggleKeyboardMode());
        numRow.addView(btnKbd);

        etNumber = new EditText(this);
        etNumber.setHint("");
        etNumber.setTextColor(TEXT_PRIMARY);
        etNumber.setTextSize(TypedValue.COMPLEX_UNIT_SP, 34);
        etNumber.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        etNumber.setGravity(Gravity.CENTER);
        etNumber.setBackground(null);
        etNumber.setSingleLine(true);
        etNumber.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            etNumber.setShowSoftInputOnFocus(false);
        }
        etNumber.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                int len = s.length();
                btnBackspace.setVisibility(len > 0 ? View.VISIBLE : View.INVISIBLE);
                etNumber.setTextSize(TypedValue.COMPLEX_UNIT_SP, len > 13 ? 22 : (len > 9 ? 28 : 34));
            }
        });
        etNumber.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        numRow.addView(etNumber);

        btnBackspace = makeIconBtn(R.drawable.ic_backspace, 44, 22, TEXT_MUTED, v -> backspaceNumber());
        btnBackspace.setVisibility(View.INVISIBLE);
        btnBackspace.setOnLongClickListener(v -> {
            etNumber.setText("");
            return true;
        });
        numRow.addView(btnBackspace);
        keypadCol.addView(numRow);

        View keypadSpacer = new View(this);
        keypadSpacer.setLayoutParams(new LinearLayout.LayoutParams(1, 0, 1f));
        keypadCol.addView(keypadSpacer);

        tvDialLineChip = new TextView(this);
        tvDialLineChip.setTextColor(ACCENT_BLUE);
        tvDialLineChip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvDialLineChip.setGravity(Gravity.CENTER);
        tvDialLineChip.setSingleLine(true);
        tvDialLineChip.setEllipsize(TextUtils.TruncateAt.END);
        tvDialLineChip.setBackground(ripplePill(BG_SURFACE, 28));
        tvDialLineChip.setPadding(dp(14), dp(5), dp(14), dp(5));
        tvDialLineChip.setVisibility(View.GONE);
        LinearLayout.LayoutParams dlcLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlcLp.gravity = Gravity.CENTER_HORIZONTAL;
        dlcLp.bottomMargin = dp(8);
        tvDialLineChip.setLayoutParams(dlcLp);
        tvDialLineChip.setOnClickListener(v -> showAccountSwitcherDialog());
        keypadCol.addView(tvDialLineChip);

        dialpad = new DialpadView(this, false);
        LinearLayout.LayoutParams dpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dpLp.bottomMargin = dp(12);
        dialpad.setLayoutParams(dpLp);
        dialpad.setOnKeyListener(digit -> {
            playLocalTone(digit);
            insertDigit(digit);
        });
        keypadCol.addView(dialpad);

        // Pixel Pill Green Call Button
        FrameLayout callBtnRow = new FrameLayout(this);
        LinearLayout.LayoutParams cbrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cbrLp.bottomMargin = dp(6);
        callBtnRow.setLayoutParams(cbrLp);

        ImageButton btnCall = new ImageButton(this);
        btnCall.setImageResource(R.drawable.ic_phone);
        btnCall.setColorFilter(Color.WHITE);
        btnCall.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnCall.setPadding(dp(16), dp(16), dp(16), dp(16));
        btnCall.setBackground(ripplePill(CALL_GREEN, 58));
        btnCall.setContentDescription("Call");
        FrameLayout.LayoutParams cbLp = new FrameLayout.LayoutParams(dp(116), dp(58));
        cbLp.gravity = Gravity.CENTER;
        btnCall.setLayoutParams(cbLp);
        btnCall.setOnClickListener(v -> initiateCall());
        btnCall.setOnLongClickListener(v -> {
            initiateCallWithChooser();
            return true;
        });
        callBtnRow.addView(btnCall);

        keypadCol.addView(callBtnRow);
        keypadPage.addView(keypadCol);
        pageHost.addView(keypadPage);

        // --- RECENTS PAGE ---
        recentsPage = new LinearLayout(this);
        recentsPage.setOrientation(LinearLayout.VERTICAL);
        recentsPage.setVisibility(View.GONE);

        LinearLayout recentsHdr = new LinearLayout(this);
        recentsHdr.setOrientation(LinearLayout.HORIZONTAL);
        recentsHdr.setGravity(Gravity.CENTER_VERTICAL);
        recentsHdr.setPadding(dp(20), dp(10), dp(18), dp(6));

        TextView tvRecTitle = new TextView(this);
        tvRecTitle.setText("Recents");
        tvRecTitle.setTextColor(TEXT_PRIMARY);
        tvRecTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        tvRecTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvRecTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        recentsHdr.addView(tvRecTitle);

        TextView tvClear = new TextView(this);
        tvClear.setText("Clear");
        tvClear.setTextColor(ACCENT_BLUE);
        tvClear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tvClear.setPadding(dp(10), dp(6), dp(4), dp(6));
        tvClear.setOnClickListener(v -> {
            CallRecord.clear(this);
            populateRecents();
        });
        recentsHdr.addView(tvClear);
        recentsPage.addView(recentsHdr);

        tvRecentsEmpty = new TextView(this);
        tvRecentsEmpty.setText("No recent calls");
        tvRecentsEmpty.setTextColor(TEXT_MUTED);
        tvRecentsEmpty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tvRecentsEmpty.setGravity(Gravity.CENTER);
        tvRecentsEmpty.setPadding(0, dp(64), 0, 0);
        recentsPage.addView(tvRecentsEmpty);

        ScrollView recScroll = new ScrollView(this);
        recScroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        recentsList = new LinearLayout(this);
        recentsList.setOrientation(LinearLayout.VERTICAL);
        recScroll.addView(recentsList);
        recentsPage.addView(recScroll);
        pageHost.addView(recentsPage);

        // --- CONTACTS PAGE ---
        contactsPage = new LinearLayout(this);
        contactsPage.setOrientation(LinearLayout.VERTICAL);
        contactsPage.setVisibility(View.GONE);

        // Search + Add SIP Contact bar
        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        searchWrap.setPadding(dp(14), dp(8), dp(14), dp(6));

        LinearLayout searchPill = new LinearLayout(this);
        searchPill.setOrientation(LinearLayout.HORIZONTAL);
        searchPill.setGravity(Gravity.CENTER_VERTICAL);
        searchPill.setBackground(roundRect(BG_TONAL, 24, 0));
        searchPill.setPadding(dp(14), dp(4), dp(10), dp(4));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        searchPill.setLayoutParams(spLp);

        ImageView ivSearch = new ImageView(this);
        ivSearch.setImageResource(R.drawable.ic_search);
        ivSearch.setColorFilter(TEXT_MUTED);
        LinearLayout.LayoutParams isLp = new LinearLayout.LayoutParams(dp(20), dp(20));
        isLp.rightMargin = dp(10);
        ivSearch.setLayoutParams(isLp);
        searchPill.addView(ivSearch);

        etContactSearch = new EditText(this);
        etContactSearch.setHint("Search contacts");
        etContactSearch.setHintTextColor(TEXT_MUTED);
        etContactSearch.setTextColor(TEXT_PRIMARY);
        etContactSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        etContactSearch.setBackground(null);
        etContactSearch.setSingleLine(true);
        etContactSearch.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        etContactSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                renderContacts(s.toString());
            }
        });
        searchPill.addView(etContactSearch);
        searchWrap.addView(searchPill);

        ImageButton btnAddContact = makeIconBtn(R.drawable.ic_add, 44, 22, ACCENT_BLUE, v -> showAddContactDialog());
        LinearLayout.LayoutParams acLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        acLp.leftMargin = dp(6);
        btnAddContact.setLayoutParams(acLp);
        btnAddContact.setBackground(rippleCircle(BG_TONAL));
        btnAddContact.setContentDescription("Add SIP Contact");
        searchWrap.addView(btnAddContact);
        contactsPage.addView(searchWrap);

        // Permission card when READ_CONTACTS isn't granted
        contactsPermCard = new LinearLayout(this);
        contactsPermCard.setOrientation(LinearLayout.HORIZONTAL);
        contactsPermCard.setGravity(Gravity.CENTER_VERTICAL);
        contactsPermCard.setBackground(roundRect(BG_SURFACE, 16, 0xFF2E3646));
        contactsPermCard.setPadding(dp(14), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pcLp.setMargins(dp(14), dp(4), dp(14), dp(6));
        contactsPermCard.setLayoutParams(pcLp);

        TextView tvPerm = new TextView(this);
        tvPerm.setText("Allow Contacts access to show your phonebook");
        tvPerm.setTextColor(TEXT_PRIMARY);
        tvPerm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvPerm.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        contactsPermCard.addView(tvPerm);

        Button btnAllowContacts = new Button(this);
        btnAllowContacts.setText("Allow");
        btnAllowContacts.setTextColor(ACCENT_ON_PILL);
        btnAllowContacts.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btnAllowContacts.setBackground(roundRect(ACCENT_PILL, 18, 0));
        btnAllowContacts.setPadding(dp(14), dp(6), dp(14), dp(6));
        btnAllowContacts.setMinimumHeight(0);
        btnAllowContacts.setMinHeight(0);
        btnAllowContacts.setOnClickListener(v -> requestContactsPermission());
        contactsPermCard.addView(btnAllowContacts);
        contactsPage.addView(contactsPermCard);

        tvContactsEmpty = new TextView(this);
        tvContactsEmpty.setText("No contacts yet — tap + to add a SIP contact");
        tvContactsEmpty.setTextColor(TEXT_MUTED);
        tvContactsEmpty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tvContactsEmpty.setGravity(Gravity.CENTER);
        tvContactsEmpty.setPadding(dp(24), dp(48), dp(24), 0);
        contactsPage.addView(tvContactsEmpty);

        contactsListView = new ListView(this);
        contactsListView.setDivider(null);
        contactsListView.setDividerHeight(0);
        contactsListView.setFastScrollEnabled(true);
        contactsListView.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        contactsAdapter = new ContactsAdapter();
        contactsListView.setAdapter(contactsAdapter);
        contactsPage.addView(contactsListView);
        pageHost.addView(contactsPage);

        // --- MESSAGES PAGE (SIP SMS / RFC 3428) ---
        messagesPage = new LinearLayout(this);
        messagesPage.setOrientation(LinearLayout.VERTICAL);
        messagesPage.setVisibility(View.GONE);

        // 1) Threads list view
        smsThreadsView = new LinearLayout(this);
        smsThreadsView.setOrientation(LinearLayout.VERTICAL);
        smsThreadsView.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));

        LinearLayout smsHdr = new LinearLayout(this);
        smsHdr.setOrientation(LinearLayout.HORIZONTAL);
        smsHdr.setGravity(Gravity.CENTER_VERTICAL);
        smsHdr.setPadding(dp(18), dp(10), dp(14), dp(8));

        TextView tvSmsTitle = new TextView(this);
        tvSmsTitle.setText("Messages");
        tvSmsTitle.setTextColor(TEXT_PRIMARY);
        tvSmsTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        tvSmsTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvSmsTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        smsHdr.addView(tvSmsTitle);

        TextView tvSmsClear = new TextView(this);
        tvSmsClear.setText("Clear");
        tvSmsClear.setTextColor(ACCENT_BLUE);
        tvSmsClear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tvSmsClear.setPadding(dp(10), dp(6), dp(10), dp(6));
        tvSmsClear.setOnClickListener(v -> {
            if (SmsRecord.getThreads(this).isEmpty()) return;
            new AlertDialog.Builder(this)
                    .setTitle("Clear messages?")
                    .setMessage("Delete all SIP message history?")
                    .setPositiveButton("Clear", (d, w) -> {
                        SmsRecord.clearAll(this);
                        renderSmsThreads();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        });
        smsHdr.addView(tvSmsClear);

        ImageButton btnNewSms = makeIconBtn(R.drawable.ic_add, 40, 20, ACCENT_BLUE, v -> showNewMessageDialog());
        btnNewSms.setBackground(rippleCircle(BG_TONAL));
        btnNewSms.setContentDescription("New SIP Message");
        smsHdr.addView(btnNewSms);
        smsThreadsView.addView(smsHdr);

        tvSmsEmpty = new TextView(this);
        tvSmsEmpty.setText("No SIP messages yet — tap + to start a chat");
        tvSmsEmpty.setTextColor(TEXT_MUTED);
        tvSmsEmpty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tvSmsEmpty.setGravity(Gravity.CENTER);
        tvSmsEmpty.setPadding(dp(24), dp(64), dp(24), 0);
        smsThreadsView.addView(tvSmsEmpty);

        ScrollView smsThreadScroll = new ScrollView(this);
        smsThreadScroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        smsThreadsList = new LinearLayout(this);
        smsThreadsList.setOrientation(LinearLayout.VERTICAL);
        smsThreadScroll.addView(smsThreadsList);
        smsThreadsView.addView(smsThreadScroll);
        messagesPage.addView(smsThreadsView);

        // 2) Active chat conversation view
        smsChatView = new LinearLayout(this);
        smsChatView.setOrientation(LinearLayout.VERTICAL);
        smsChatView.setVisibility(View.GONE);
        smsChatView.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));

        LinearLayout chatHdr = new LinearLayout(this);
        chatHdr.setOrientation(LinearLayout.HORIZONTAL);
        chatHdr.setGravity(Gravity.CENTER_VERTICAL);
        chatHdr.setBackgroundColor(BG_SURFACE);
        chatHdr.setPadding(dp(8), dp(8), dp(12), dp(8));

        TextView btnBackChat = new TextView(this);
        btnBackChat.setText("←");
        btnBackChat.setTextColor(TEXT_PRIMARY);
        btnBackChat.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        btnBackChat.setGravity(Gravity.CENTER);
        btnBackChat.setBackground(rippleCircle(Color.TRANSPARENT));
        LinearLayout.LayoutParams bkLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        bkLp.rightMargin = dp(4);
        btnBackChat.setLayoutParams(bkLp);
        btnBackChat.setOnClickListener(v -> closeSmsChat());
        chatHdr.addView(btnBackChat);

        LinearLayout chatPeerCol = new LinearLayout(this);
        chatPeerCol.setOrientation(LinearLayout.VERTICAL);
        chatPeerCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        chatPeerCol.setOnClickListener(v -> showChatLinePicker());

        tvChatPeerName = new TextView(this);
        tvChatPeerName.setTextColor(TEXT_PRIMARY);
        tvChatPeerName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        tvChatPeerName.setTypeface(Typeface.DEFAULT_BOLD);
        tvChatPeerName.setSingleLine(true);
        tvChatPeerName.setEllipsize(TextUtils.TruncateAt.END);
        chatPeerCol.addView(tvChatPeerName);

        tvChatPeerSub = new TextView(this);
        tvChatPeerSub.setTextColor(TEXT_MUTED);
        tvChatPeerSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tvChatPeerSub.setSingleLine(true);
        tvChatPeerSub.setEllipsize(TextUtils.TruncateAt.END);
        chatPeerCol.addView(tvChatPeerSub);
        chatHdr.addView(chatPeerCol);

        ImageButton btnChatCall = makeIconBtn(R.drawable.ic_phone, 40, 20, CALL_GREEN, v -> {
            if (!activeSmsPeer.isEmpty()) dialDirect(activeSmsPeer);
        });
        btnChatCall.setContentDescription("Call");
        chatHdr.addView(btnChatCall);
        smsChatView.addView(chatHdr);

        smsChatScroll = new ScrollView(this);
        smsChatScroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        smsChatMessages = new LinearLayout(this);
        smsChatMessages.setOrientation(LinearLayout.VERTICAL);
        smsChatMessages.setPadding(dp(12), dp(10), dp(12), dp(10));
        smsChatScroll.addView(smsChatMessages);
        smsChatView.addView(smsChatScroll);

        LinearLayout composeBar = new LinearLayout(this);
        composeBar.setOrientation(LinearLayout.HORIZONTAL);
        composeBar.setGravity(Gravity.BOTTOM);
        composeBar.setPadding(dp(12), dp(6), dp(12), dp(10));

        LinearLayout composePill = new LinearLayout(this);
        composePill.setOrientation(LinearLayout.HORIZONTAL);
        composePill.setGravity(Gravity.CENTER_VERTICAL);
        composePill.setBackground(roundRect(BG_TONAL, 24, 0));
        composePill.setPadding(dp(16), dp(6), dp(16), dp(6));
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cpLp.rightMargin = dp(8);
        composePill.setLayoutParams(cpLp);

        etSmsInput = new EditText(this);
        etSmsInput.setHint("SIP message");
        etSmsInput.setHintTextColor(TEXT_MUTED);
        etSmsInput.setTextColor(TEXT_PRIMARY);
        etSmsInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        etSmsInput.setBackground(null);
        etSmsInput.setMaxLines(4);
        etSmsInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        etSmsInput.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        composePill.addView(etSmsInput);
        composeBar.addView(composePill);

        ImageButton btnSendSms = makeIconBtn(R.drawable.ic_send, 46, 20, ACCENT_ON_PILL, v -> sendCurrentSms());
        btnSendSms.setBackground(rippleCircle(ACCENT_PILL));
        btnSendSms.setContentDescription("Send");
        composeBar.addView(btnSendSms);

        smsChatView.addView(composeBar);
        messagesPage.addView(smsChatView);
        pageHost.addView(messagesPage);

        idleShell.addView(pageHost);

        // --- PIXEL BOTTOM NAVIGATION BAR (Recents | Contacts | Messages | Keypad) ---
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomBar.setGravity(Gravity.CENTER_VERTICAL);
        bottomBar.setBackgroundColor(BG_SURFACE);
        bottomBar.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(68)));

        LinearLayout tabRecents = makePixelNavTab(R.drawable.ic_history, "Recents", v -> switchTab(TAB_RECENTS));
        tabRecentsPill = (FrameLayout) tabRecents.getChildAt(0);
        tabRecentsIcon = (ImageView) tabRecentsPill.getChildAt(0);
        tabRecentsLabel = (TextView) tabRecents.getChildAt(1);

        LinearLayout tabContacts = makePixelNavTab(R.drawable.ic_contacts, "Contacts", v -> switchTab(TAB_CONTACTS));
        tabContactsPill = (FrameLayout) tabContacts.getChildAt(0);
        tabContactsIcon = (ImageView) tabContactsPill.getChildAt(0);
        tabContactsLabel = (TextView) tabContacts.getChildAt(1);

        LinearLayout tabMessages = makePixelNavTab(R.drawable.ic_chat, "Messages", v -> switchTab(TAB_MESSAGES));
        tabMessagesPill = (FrameLayout) tabMessages.getChildAt(0);
        tabMessagesIcon = (ImageView) tabMessagesPill.getChildAt(0);
        tabMessagesLabel = (TextView) tabMessages.getChildAt(1);

        LinearLayout tabKeypad = makePixelNavTab(R.drawable.ic_dialpad, "Keypad", v -> switchTab(TAB_KEYPAD));
        tabKeypadPill = (FrameLayout) tabKeypad.getChildAt(0);
        tabKeypadIcon = (ImageView) tabKeypadPill.getChildAt(0);
        tabKeypadLabel = (TextView) tabKeypad.getChildAt(1);

        bottomBar.addView(tabRecents);
        bottomBar.addView(tabContacts);
        bottomBar.addView(tabMessages);
        bottomBar.addView(tabKeypad);
        idleShell.addView(bottomBar);

        root.addView(idleShell);

        // ============================================================
        // 2) PIXEL IN-CALL SCREEN
        // ============================================================
        callShell = new LinearLayout(this);
        callShell.setOrientation(LinearLayout.VERTICAL);
        callShell.setGravity(Gravity.CENTER_HORIZONTAL);
        callShell.setBackgroundColor(0xFF0E1116);
        callShell.setVisibility(View.GONE);
        callShell.setPadding(dp(20), dp(28), dp(20), dp(28));
        callShell.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        tvCallBadge = new TextView(this);
        tvCallBadge.setText("SIP VOICE");
        tvCallBadge.setTextColor(ACCENT_BLUE);
        tvCallBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tvCallBadge.setLetterSpacing(0.14f);
        tvCallBadge.setPadding(dp(12), dp(5), dp(12), dp(5));
        tvCallBadge.setBackground(roundRect(BG_SURFACE, 14, 0));
        callShell.addView(tvCallBadge);

        avatarCircle = new FrameLayout(this);
        avatarCircle.setBackground(circle(ACCENT_PILL));
        LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(88), dp(88));
        avLp.topMargin = dp(24);
        avLp.bottomMargin = dp(16);
        avatarCircle.setLayoutParams(avLp);

        tvAvatarInitial = new TextView(this);
        tvAvatarInitial.setTextColor(ACCENT_ON_PILL);
        tvAvatarInitial.setTextSize(TypedValue.COMPLEX_UNIT_SP, 36);
        tvAvatarInitial.setTypeface(Typeface.DEFAULT_BOLD);
        tvAvatarInitial.setGravity(Gravity.CENTER);
        avatarCircle.addView(tvAvatarInitial);

        ivAvatarFallback = new ImageView(this);
        ivAvatarFallback.setImageResource(R.drawable.ic_person);
        ivAvatarFallback.setColorFilter(ACCENT_ON_PILL);
        ivAvatarFallback.setPadding(dp(22), dp(22), dp(22), dp(22));
        ivAvatarFallback.setVisibility(View.GONE);
        avatarCircle.addView(ivAvatarFallback);
        callShell.addView(avatarCircle);

        tvPeerName = new TextView(this);
        tvPeerName.setTextColor(TEXT_PRIMARY);
        tvPeerName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        tvPeerName.setTypeface(Typeface.DEFAULT_BOLD);
        tvPeerName.setGravity(Gravity.CENTER);
        tvPeerName.setSingleLine(true);
        tvPeerName.setEllipsize(TextUtils.TruncateAt.END);
        callShell.addView(tvPeerName);

        tvPeerSub = new TextView(this);
        tvPeerSub.setTextColor(TEXT_MUTED);
        tvPeerSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvPeerSub.setGravity(Gravity.CENTER);
        tvPeerSub.setPadding(0, dp(4), 0, dp(6));
        callShell.addView(tvPeerSub);

        tvCallTimer = new TextView(this);
        tvCallTimer.setTextColor(ACCENT_BLUE);
        tvCallTimer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        tvCallTimer.setGravity(Gravity.CENTER);
        callShell.addView(tvCallTimer);

        View topSpacer = new View(this);
        topSpacer.setLayoutParams(new LinearLayout.LayoutParams(1, 0, 1f));
        callShell.addView(topSpacer);

        inCallDialpad = new DialpadView(this, true);
        inCallDialpad.setVisibility(View.GONE);
        inCallDialpad.setOnKeyListener(digit -> {
            playLocalTone(digit);
            if (sipService != null) sipService.sendDtmf(digit);
        });
        LinearLayout.LayoutParams icdLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        icdLp.bottomMargin = dp(14);
        inCallDialpad.setLayoutParams(icdLp);
        callShell.addView(inCallDialpad);

        // Pixel rounded-pill In-Call Controls (Mute, Keypad, Speaker, Hold)
        activeControlsRow = new LinearLayout(this);
        activeControlsRow.setOrientation(LinearLayout.HORIZONTAL);
        activeControlsRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams acrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        acrLp.bottomMargin = dp(24);
        activeControlsRow.setLayoutParams(acrLp);

        ivMutePill = addInCallAction(activeControlsRow, R.drawable.ic_mic_off, "Mute",
                v -> { if (sipService != null) sipService.toggleMute(); });
        ivKeypadPill = addInCallAction(activeControlsRow, R.drawable.ic_dialpad, "Keypad", v -> {
            showInCallDtmf = !showInCallDtmf;
            inCallDialpad.setVisibility(showInCallDtmf ? View.VISIBLE : View.GONE);
            avatarCircle.setVisibility(showInCallDtmf ? View.GONE : View.VISIBLE);
            stylePillToggle(ivKeypadPill, showInCallDtmf);
        });
        ivSpeakerPill = addInCallAction(activeControlsRow, R.drawable.ic_volume_up, "Speaker",
                v -> { if (sipService != null) sipService.toggleSpeaker(); });
        ivHoldPill = addInCallAction(activeControlsRow, R.drawable.ic_pause, "Hold",
                v -> { if (sipService != null) sipService.toggleHold(); });
        callShell.addView(activeControlsRow);

        incomingButtonsRow = new LinearLayout(this);
        incomingButtonsRow.setOrientation(LinearLayout.HORIZONTAL);
        incomingButtonsRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ibrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ibrLp.bottomMargin = dp(10);
        incomingButtonsRow.setLayoutParams(ibrLp);

        LinearLayout declineCol = makeBigPillButton(R.drawable.ic_call_end, "Decline", HANGUP_RED,
                v -> { if (sipService != null) sipService.hangup(); });
        View incGap = new View(this);
        incGap.setLayoutParams(new LinearLayout.LayoutParams(dp(44), 1));
        LinearLayout answerCol = makeBigPillButton(R.drawable.ic_phone, "Answer", CALL_GREEN, v -> {
            if (!hasMicPermission()) {
                requestRequiredPermissions();
                Toast.makeText(this, "Microphone permission required", Toast.LENGTH_SHORT).show();
                return;
            }
            if (sipService != null) sipService.answerCall();
        });
        incomingButtonsRow.addView(declineCol);
        incomingButtonsRow.addView(incGap);
        incomingButtonsRow.addView(answerCol);
        callShell.addView(incomingButtonsRow);

        hangupRow = new FrameLayout(this);
        LinearLayout.LayoutParams hrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hrLp.bottomMargin = dp(10);
        hangupRow.setLayoutParams(hrLp);

        LinearLayout endCol = makeBigPillButton(R.drawable.ic_call_end, "End call", HANGUP_RED,
                v -> { if (sipService != null) sipService.hangup(); });
        FrameLayout.LayoutParams ecLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        ecLp.gravity = Gravity.CENTER;
        endCol.setLayoutParams(ecLp);
        hangupRow.addView(endCol);
        callShell.addView(hangupRow);

        root.addView(callShell);
        root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            Rect r = new Rect();
            root.getWindowVisibleDisplayFrame(r);
            int screenH = root.getRootView().getHeight();
            boolean imeOpen = (screenH - r.bottom) > dp(150);
            updateImeUiState(imeOpen);
        });

        setContentView(root);
        switchTab(TAB_KEYPAD);
    }

    private void updateImeUiState(boolean imeOpen) {
        if (dialpad == null || bottomBar == null) return;
        int targetVis = imeOpen ? View.GONE : View.VISIBLE;
        if (activeTab == TAB_KEYPAD && dialpad.getVisibility() != targetVis) {
            dialpad.setVisibility(targetVis);
        }
        if (bottomBar.getVisibility() != targetVis) {
            bottomBar.setVisibility(targetVis);
        }
        if (!imeOpen && softKeyboardMode) {
            softKeyboardMode = false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                etNumber.setShowSoftInputOnFocus(false);
            }
            if (btnKbd != null) btnKbd.setColorFilter(TEXT_MUTED);
        } else if (imeOpen && activeTab == TAB_KEYPAD && btnKbd != null) {
            btnKbd.setColorFilter(ACCENT_BLUE);
        }
        if (imeOpen && activeTab == TAB_MESSAGES && !activeSmsPeer.isEmpty() && smsChatScroll != null) {
            smsChatScroll.post(() -> smsChatScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private void switchTab(int tab) {
        activeTab = tab;
        keypadPage.setVisibility(tab == TAB_KEYPAD ? View.VISIBLE : View.GONE);
        recentsPage.setVisibility(tab == TAB_RECENTS ? View.VISIBLE : View.GONE);
        contactsPage.setVisibility(tab == TAB_CONTACTS ? View.VISIBLE : View.GONE);
        if (messagesPage != null) {
            messagesPage.setVisibility(tab == TAB_MESSAGES ? View.VISIBLE : View.GONE);
        }

        styleNavTab(tabRecentsPill, tabRecentsIcon, tabRecentsLabel, tab == TAB_RECENTS);
        styleNavTab(tabContactsPill, tabContactsIcon, tabContactsLabel, tab == TAB_CONTACTS);
        styleNavTab(tabMessagesPill, tabMessagesIcon, tabMessagesLabel, tab == TAB_MESSAGES);
        styleNavTab(tabKeypadPill, tabKeypadIcon, tabKeypadLabel, tab == TAB_KEYPAD);

        if (tab != TAB_KEYPAD && softKeyboardMode) {
            softKeyboardMode = false;
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(etNumber.getWindowToken(), 0);
        }
        if (tab != TAB_MESSAGES && etSmsInput != null) {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(etSmsInput.getWindowToken(), 0);
        }

        if (tab == TAB_RECENTS) populateRecents();
        if (tab == TAB_CONTACTS) {
            contactsPermCard.setVisibility(ContactsHelper.hasPermission(this) ? View.GONE : View.VISIBLE);
            if (!contactsLoaded) {
                loadContactsAsync(false);
            } else {
                renderContacts(etContactSearch != null ? etContactSearch.getText().toString() : "");
            }
        }
        if (tab == TAB_MESSAGES) {
            if (!activeSmsPeer.isEmpty()) {
                renderSmsChat();
            } else {
                renderSmsThreads();
            }
        }
    }

    private void styleNavTab(FrameLayout pill, ImageView icon, TextView label, boolean active) {
        pill.setBackground(active ? roundRect(ACCENT_PILL, 16, 0) : null);
        icon.setColorFilter(active ? ACCENT_ON_PILL : TEXT_MUTED);
        label.setTextColor(active ? TEXT_PRIMARY : TEXT_MUTED);
        label.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }

    private void loadContactsAsync(boolean force) {
        if (contactsLoading && !force) return;
        contactsLoading = true;
        if (activeTab == TAB_CONTACTS && cachedContacts.isEmpty()) {
            tvContactsEmpty.setText("Loading contacts…");
            tvContactsEmpty.setVisibility(View.VISIBLE);
        }
        final Context appCtx = getApplicationContext();
        bgExecutor.execute(() -> {
            final List<SipContact> loaded = ContactsHelper.loadAll(appCtx);
            uiHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                cachedContacts = loaded;
                contactsLoaded = true;
                contactsLoading = false;
                if (contactsPermCard != null) {
                    contactsPermCard.setVisibility(ContactsHelper.hasPermission(this) ? View.GONE : View.VISIBLE);
                }
                if (activeTab == TAB_CONTACTS) {
                    String q = etContactSearch != null ? etContactSearch.getText().toString() : "";
                    renderContacts(q);
                }
            });
        });
    }

    private void renderContacts(String query) {
        if (contactsAdapter == null) return;
        String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
        List<SipContact> src = cachedContacts;
        List<SipContact> filtered;
        if (q.isEmpty()) {
            filtered = src;
        } else {
            filtered = new ArrayList<>(Math.min(64, src.size()));
            for (SipContact c : src) {
                if (c.searchBlob.contains(q)) {
                    filtered.add(c);
                }
            }
        }
        contactsAdapter.setItems(filtered);
        if (contactsLoading && src.isEmpty()) {
            tvContactsEmpty.setText("Loading contacts…");
            tvContactsEmpty.setVisibility(View.VISIBLE);
        } else if (filtered.isEmpty()) {
            tvContactsEmpty.setText("No contacts yet — tap + to add a SIP contact");
            tvContactsEmpty.setVisibility(View.VISIBLE);
        } else {
            tvContactsEmpty.setVisibility(View.GONE);
        }
    }

    private static final class ContactHolder {
        TextView avatar;
        GradientDrawable avatarBg;
        TextView nameTv;
        TextView numTv;
        ImageButton msgBtn;
        ImageButton dialBtn;
        SipContact bound;
    }

    private final class ContactsAdapter extends BaseAdapter {
        private List<SipContact> items = new ArrayList<>();

        void setItems(List<SipContact> list) {
            this.items = list != null ? list : new ArrayList<SipContact>();
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public SipContact getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            final ContactHolder h;
            if (convertView == null) {
                LinearLayout row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(rippleRect(BG_CANVAS));
                row.setPadding(dp(18), dp(10), dp(12), dp(10));

                h = new ContactHolder();
                h.avatarBg = circle(AVATAR_COLORS[0]);
                h.avatar = new TextView(MainActivity.this);
                h.avatar.setTextColor(Color.WHITE);
                h.avatar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
                h.avatar.setTypeface(Typeface.DEFAULT_BOLD);
                h.avatar.setGravity(Gravity.CENTER);
                h.avatar.setBackground(h.avatarBg);
                LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(42), dp(42));
                avLp.rightMargin = dp(14);
                h.avatar.setLayoutParams(avLp);
                row.addView(h.avatar);

                LinearLayout info = new LinearLayout(MainActivity.this);
                info.setOrientation(LinearLayout.VERTICAL);
                info.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                h.nameTv = new TextView(MainActivity.this);
                h.nameTv.setTextColor(TEXT_PRIMARY);
                h.nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
                h.nameTv.setTypeface(Typeface.DEFAULT_BOLD);
                h.nameTv.setSingleLine(true);
                h.nameTv.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(h.nameTv);

                h.numTv = new TextView(MainActivity.this);
                h.numTv.setTextColor(TEXT_MUTED);
                h.numTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                h.numTv.setSingleLine(true);
                h.numTv.setEllipsize(TextUtils.TruncateAt.END);
                info.addView(h.numTv);
                row.addView(info);

                h.msgBtn = makeIconBtn(R.drawable.ic_chat, 40, 18, ACCENT_BLUE, v -> {
                    if (h.bound != null) openSmsChat(h.bound.target);
                });
                row.addView(h.msgBtn);

                h.dialBtn = makeIconBtn(R.drawable.ic_phone, 44, 20, CALL_GREEN, v -> {
                    if (h.bound != null) dialDirect(h.bound.target);
                });
                row.addView(h.dialBtn);

                row.setOnClickListener(v -> {
                    if (h.bound == null) return;
                    etNumber.setText(h.bound.target);
                    etNumber.setSelection(etNumber.getText().length());
                    switchTab(TAB_KEYPAD);
                });

                row.setOnLongClickListener(v -> {
                    final SipContact c = h.bound;
                    if (c == null || !c.isLocal) return false;
                    new AlertDialog.Builder(MainActivity.this)
                            .setTitle(c.name)
                            .setMessage("Remove " + c.target + " from SIP contacts?")
                            .setPositiveButton("Remove", (d, w) -> {
                                SipContact.removeLocal(MainActivity.this, c);
                                loadContactsAsync(true);
                            })
                            .setNegativeButton("Cancel", null)
                            .show();
                    return true;
                });

                row.setTag(h);
                convertView = row;
            } else {
                h = (ContactHolder) convertView.getTag();
            }

            SipContact c = getItem(position);
            h.bound = c;
            h.avatar.setText(c.initial);
            h.avatarBg.setColor(c.avatarColor);
            h.nameTv.setText(c.name);
            h.numTv.setText(c.isLocal ? ("SIP · " + c.target) : c.target);
            return convertView;
        }
    }

    private void showAddContactDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        int p = dp(18);
        form.setPadding(p, dp(10), p, 0);

        final EditText etName = new EditText(this);
        etName.setHint("Name (e.g. Alice)");
        etName.setSingleLine(true);
        form.addView(etName);

        final EditText etTarget = new EditText(this);
        etTarget.setHint("Extension or SIP URI (e.g. 1002)");
        etTarget.setSingleLine(true);
        etTarget.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        form.addView(etTarget);

        new AlertDialog.Builder(this)
                .setTitle("New SIP Contact")
                .setView(form)
                .setPositiveButton("Save", (d, w) -> {
                    String n = etName.getText().toString().trim();
                    String t = etTarget.getText().toString().trim();
                    if (n.isEmpty() || t.isEmpty()) {
                        Toast.makeText(this, "Name and number required", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    SipContact.addLocal(this, n, t);
                    loadContactsAsync(true);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void populateRecents() {
        recentsList.removeAllViews();
        final List<CallRecord> records = CallRecord.loadAll(this);
        tvRecentsEmpty.setVisibility(records.isEmpty() ? View.VISIBLE : View.GONE);
        if (records.isEmpty()) return;

        SimpleDateFormat fmt = new SimpleDateFormat("MMM d, HH:mm", Locale.US);
        for (final CallRecord r : records) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(rippleRect(BG_CANVAS));
            row.setPadding(dp(18), dp(12), dp(12), dp(12));

            String resolvedName = ContactsHelper.lookupName(this, r.peer);
            String title = !resolvedName.isEmpty() ? resolvedName : r.peer;

            TextView avatar = new TextView(this);
            String initial = (!title.isEmpty()) ? title.substring(0, 1).toUpperCase(Locale.US) : "?";
            avatar.setText(initial);
            avatar.setTextColor(Color.WHITE);
            avatar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            avatar.setTypeface(Typeface.DEFAULT_BOLD);
            avatar.setGravity(Gravity.CENTER);
            int color = AVATAR_COLORS[Math.abs(title.hashCode()) % AVATAR_COLORS.length];
            avatar.setBackground(circle(color));
            LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(42), dp(42));
            avLp.rightMargin = dp(14);
            avatar.setLayoutParams(avLp);
            row.addView(avatar);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView peerTv = new TextView(this);
            peerTv.setText(title);
            peerTv.setTextColor(r.direction == CallRecord.DIR_MISSED ? 0xFFF28B82 : TEXT_PRIMARY);
            peerTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            peerTv.setTypeface(Typeface.DEFAULT_BOLD);
            peerTv.setSingleLine(true);
            info.addView(peerTv);

            String dirLabel = r.direction == CallRecord.DIR_OUTGOING ? "↗ Outgoing"
                    : (r.direction == CallRecord.DIR_INCOMING ? "↙ Incoming" : "✕ Missed");
            String durLabel = r.durationSec > 0
                    ? String.format(Locale.US, " · %d:%02d", r.durationSec / 60, r.durationSec % 60)
                    : "";
            TextView subTv = new TextView(this);
            subTv.setText(dirLabel + " · " + fmt.format(new Date(r.timestampMs)) + durLabel);
            subTv.setTextColor(TEXT_MUTED);
            subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            info.addView(subTv);
            row.addView(info);

            ImageButton dialBtn = makeIconBtn(R.drawable.ic_phone, 44, 20, CALL_GREEN, v -> dialDirect(r.peer));
            row.addView(dialBtn);

            row.setOnClickListener(v -> {
                etNumber.setText(r.peer);
                etNumber.setSelection(etNumber.getText().length());
                switchTab(TAB_KEYPAD);
            });
            recentsList.addView(row);
        }
    }

    private void initiateCall() {
        String target = etNumber.getText().toString().trim();
        if (target.isEmpty()) {
            List<CallRecord> recents = CallRecord.loadAll(this);
            if (!recents.isEmpty()) {
                etNumber.setText(recents.get(0).peer);
                etNumber.setSelection(etNumber.getText().length());
            } else {
                Toast.makeText(this, "Enter a number or SIP URI", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        dialDirect(target);
    }

    private void dialDirect(String target) {
        if (!hasMicPermission()) {
            requestRequiredPermissions();
            Toast.makeText(this, "Grant microphone permission to call", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!SipAccount.load(this).isConfigured()) {
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        if (sipService != null) {
            sipService.makeCall(target);
        }
    }

    private void initiateCallWithChooser() {
        String target = etNumber.getText().toString().trim();
        if (target.isEmpty() || sipService == null) {
            initiateCall();
            return;
        }
        final List<SipService.AccountStatus> lines = sipService.getAccountStatuses();
        if (lines.size() <= 1) {
            dialDirect(target);
            return;
        }
        if (!hasMicPermission()) {
            requestRequiredPermissions();
            Toast.makeText(this, "Grant microphone permission to call", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            labels[i] = lines.get(i).label;
        }
        new AlertDialog.Builder(this)
                .setTitle("Call " + target + " from")
                .setItems(labels, (d, which) -> sipService.makeCall(lines.get(which).id, target))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void toggleKeyboardMode() {
        softKeyboardMode = !softKeyboardMode;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            etNumber.setShowSoftInputOnFocus(softKeyboardMode);
        }
        updateImeUiState(softKeyboardMode);
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (softKeyboardMode) {
            etNumber.requestFocus();
            if (imm != null) imm.showSoftInput(etNumber, InputMethodManager.SHOW_IMPLICIT);
        } else {
            if (imm != null) imm.hideSoftInputFromWindow(etNumber.getWindowToken(), 0);
        }
    }

    private void toggleRegisterOrSetup() {
        if (sipService == null) return;
        List<SipService.AccountStatus> statuses = sipService.getAccountStatuses();
        if (statuses.size() > 1) {
            showAccountSwitcherDialog();
            return;
        }
        if (!SipAccount.load(this).isConfigured() || currentRegState == SipClient.RegState.OUTGOING_ONLY) {
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        if (currentRegState == SipClient.RegState.REGISTERED || currentRegState == SipClient.RegState.REGISTERING) {
            sipService.unregister();
        } else {
            sipService.reloadAndRegister();
        }
    }

    private void showAccountSwitcherDialog() {
        if (sipService == null) {
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        final List<SipService.AccountStatus> list = sipService.getAccountStatuses();
        if (list.isEmpty()) {
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        String[] labels = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            SipService.AccountStatus s = list.get(i);
            String stateTag = s.regState == SipClient.RegState.REGISTERED ? "Online"
                    : (s.regState == SipClient.RegState.OUTGOING_ONLY ? "Outgoing only"
                    : (s.regState == SipClient.RegState.REGISTERING ? "Connecting" : "Offline"));
            labels[i] = (s.active ? "● " : "○ ") + s.label + "  [" + stateTag + "]";
        }
        new AlertDialog.Builder(this)
                .setTitle("SIP Lines (Tap for Default Outbound)")
                .setItems(labels, (d, which) -> {
                    sipService.setActiveAccount(list.get(which).id);
                    Toast.makeText(this, "Default: " + list.get(which).label, Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("Manage Accounts", (d, w) -> startActivity(new Intent(this, SettingsActivity.class)))
                .setPositiveButton("Close", null)
                .show();
    }

    private void insertDigit(char d) {
        int start = Math.max(0, etNumber.getSelectionStart());
        int end = Math.max(0, etNumber.getSelectionEnd());
        etNumber.getText().replace(Math.min(start, end), Math.max(start, end), String.valueOf(d));
    }

    private void backspaceNumber() {
        int start = etNumber.getSelectionStart();
        int end = etNumber.getSelectionEnd();
        if (start != end) {
            etNumber.getText().delete(Math.min(start, end), Math.max(start, end));
        } else if (start > 0) {
            etNumber.getText().delete(start - 1, start);
        }
    }

    private void playLocalTone(char d) {
        if (dtmfFeedback == null) return;
        int tone = -1;
        if (d >= '0' && d <= '9') tone = ToneGenerator.TONE_DTMF_0 + (d - '0');
        else if (d == '*') tone = ToneGenerator.TONE_DTMF_S;
        else if (d == '#') tone = ToneGenerator.TONE_DTMF_P;
        if (tone >= 0) {
            dtmfFeedback.startTone(tone, 85);
        }
    }

    @Override
    public void onStateChanged(
            final SipClient.RegState regState,
            final String regDetail,
            final SipClient.CallState callState,
            final String peerDisplay,
            final String peerUri,
            final String callDetail,
            final long connectedSinceMs,
            final boolean muted,
            final boolean onHold,
            final boolean speaker) {
        runOnUiThread(() -> {
            this.currentRegState = regState;
            this.currentCallState = callState;
            this.connectedSinceMs = connectedSinceMs;

            int dotColor = HANGUP_RED;
            if (regState == SipClient.RegState.REGISTERED) dotColor = CALL_GREEN;
            else if (regState == SipClient.RegState.OUTGOING_ONLY) dotColor = ACCENT_BLUE;
            else if (regState == SipClient.RegState.REGISTERING) dotColor = 0xFFF59E0B;
            statusDot.setBackground(circle(dotColor));
            tvStatus.setText(regDetail);

            List<SipService.AccountStatus> accStatuses = sipService != null
                    ? sipService.getAccountStatuses() : java.util.Collections.emptyList();
            if (tvDialLineChip != null) {
                if (accStatuses.size() > 1) {
                    String activeLbl = "";
                    for (SipService.AccountStatus st : accStatuses) {
                        if (st.active) {
                            activeLbl = st.label;
                            break;
                        }
                    }
                    if (activeLbl.isEmpty()) activeLbl = accStatuses.get(0).label;
                    tvDialLineChip.setText("From: " + activeLbl + " ▾");
                    tvDialLineChip.setVisibility(View.VISIBLE);
                } else {
                    tvDialLineChip.setVisibility(View.GONE);
                }
            }

            boolean inAnyCall = callState != SipClient.CallState.IDLE;
            idleShell.setVisibility(inAnyCall ? View.GONE : View.VISIBLE);
            callShell.setVisibility(inAnyCall ? View.VISIBLE : View.GONE);

            if (!inAnyCall) {
                showInCallDtmf = false;
                inCallDialpad.setVisibility(View.GONE);
                avatarCircle.setVisibility(View.VISIBLE);
                uiHandler.removeCallbacks(timerTick);
                if (activeTab == TAB_RECENTS) populateRecents();
                return;
            }

            String contactName = ContactsHelper.lookupName(this, peerDisplay);
            String name = !contactName.isEmpty() ? contactName
                    : ((peerDisplay != null && !peerDisplay.isEmpty()) ? peerDisplay : "SIP Call");
            tvPeerName.setText(name);
            tvPeerSub.setText(peerUri != null ? peerUri : "");
            if (!name.isEmpty() && Character.isLetterOrDigit(name.charAt(0))) {
                tvAvatarInitial.setText(name.substring(0, 1).toUpperCase(Locale.US));
                tvAvatarInitial.setVisibility(View.VISIBLE);
                ivAvatarFallback.setVisibility(View.GONE);
            } else {
                tvAvatarInitial.setVisibility(View.GONE);
                ivAvatarFallback.setVisibility(View.VISIBLE);
            }

            String lineSuffix = (accStatuses.size() > 1 && sipService != null && !sipService.getActiveCallLine().isEmpty())
                    ? (" · " + sipService.getActiveCallLine()) : "";

            if (callState == SipClient.CallState.RINGING_IN) {
                incomingButtonsRow.setVisibility(View.VISIBLE);
                activeControlsRow.setVisibility(View.GONE);
                hangupRow.setVisibility(View.GONE);
                tvCallBadge.setText("INCOMING SIP CALL" + lineSuffix);
                tvCallTimer.setText("Ringing...");
            } else {
                incomingButtonsRow.setVisibility(View.GONE);
                activeControlsRow.setVisibility(View.VISIBLE);
                hangupRow.setVisibility(View.VISIBLE);
                tvCallBadge.setText((onHold ? "ON HOLD" : "SIP VOICE") + lineSuffix);

                stylePillToggle(ivMutePill, muted);
                stylePillToggle(ivSpeakerPill, speaker);
                stylePillToggle(ivHoldPill, onHold);
                stylePillToggle(ivKeypadPill, showInCallDtmf);

                if (callState == SipClient.CallState.IN_CALL && connectedSinceMs > 0L) {
                    uiHandler.removeCallbacks(timerTick);
                    uiHandler.post(timerTick);
                } else {
                    uiHandler.removeCallbacks(timerTick);
                    tvCallTimer.setText(onHold ? "On Hold" : callDetail);
                }
            }
        });
    }

    @Override
    public void onSmsUpdated() {
        runOnUiThread(() -> {
            if (activeTab == TAB_MESSAGES) {
                if (!activeSmsPeer.isEmpty()) {
                    renderSmsChat();
                } else {
                    renderSmsThreads();
                }
            }
        });
    }

    private void openSmsChat(String rawPeer) {
        openSmsChat(rawPeer, "");
    }

    private void openSmsChat(String rawPeer, String accountId) {
        if (rawPeer == null) return;
        String peer = rawPeer.trim();
        if (peer.isEmpty()) return;
        activeSmsPeer = peer;
        activeSmsAccountId = accountId != null ? accountId : "";
        smsThreadsView.setVisibility(View.GONE);
        smsChatView.setVisibility(View.VISIBLE);
        switchTab(TAB_MESSAGES);
    }

    private void closeSmsChat() {
        activeSmsPeer = "";
        activeSmsAccountId = "";
        if (etSmsInput != null) {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(etSmsInput.getWindowToken(), 0);
        }
        smsChatView.setVisibility(View.GONE);
        smsThreadsView.setVisibility(View.VISIBLE);
        renderSmsThreads();
    }

    private void sendCurrentSms() {
        if (activeSmsPeer.isEmpty() || etSmsInput == null) return;
        String body = etSmsInput.getText().toString().trim();
        if (body.isEmpty()) return;
        if (!SipAccount.load(this).isConfigured()) {
            startActivity(new Intent(this, SettingsActivity.class));
            return;
        }
        if (sipService != null) {
            sipService.sendSms(activeSmsAccountId, activeSmsPeer, body);
            etSmsInput.setText("");
            renderSmsChat();
        }
    }

    private void renderSmsThreads() {
        if (smsThreadsList == null) return;
        smsThreadsList.removeAllViews();
        List<SmsRecord> threads = SmsRecord.getThreads(this);
        tvSmsEmpty.setVisibility(threads.isEmpty() ? View.VISIBLE : View.GONE);

        SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.US);
        SimpleDateFormat dayFmt = new SimpleDateFormat("MMM d", Locale.US);
        long now = System.currentTimeMillis();

        for (final SmsRecord t : threads) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(rippleRect(BG_CANVAS));
            row.setPadding(dp(18), dp(11), dp(14), dp(11));

            String resolvedName = ContactsHelper.lookupName(this, t.peer);
            String title = !resolvedName.isEmpty() ? resolvedName : t.peer;

            TextView avatar = new TextView(this);
            String initial = (!title.isEmpty() && Character.isLetterOrDigit(title.charAt(0)))
                    ? title.substring(0, 1).toUpperCase(Locale.US) : "#";
            avatar.setText(initial);
            avatar.setTextColor(Color.WHITE);
            avatar.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            avatar.setTypeface(Typeface.DEFAULT_BOLD);
            avatar.setGravity(Gravity.CENTER);
            avatar.setBackground(circle(AVATAR_COLORS[Math.abs(t.peer.hashCode()) % AVATAR_COLORS.length]));
            LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(42), dp(42));
            avLp.rightMargin = dp(14);
            avatar.setLayoutParams(avLp);
            row.addView(avatar);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout topLine = new LinearLayout(this);
            topLine.setOrientation(LinearLayout.HORIZONTAL);
            topLine.setGravity(Gravity.CENTER_VERTICAL);

            TextView nameTv = new TextView(this);
            nameTv.setText(title);
            nameTv.setTextColor(TEXT_PRIMARY);
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            nameTv.setTypeface(Typeface.DEFAULT_BOLD);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            nameTv.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            topLine.addView(nameTv);

            TextView timeTv = new TextView(this);
            boolean sameDay = (now - t.timestampMs) < 20L * 3600_000L;
            timeTv.setText((sameDay ? timeFmt : dayFmt).format(new Date(t.timestampMs)));
            timeTv.setTextColor(TEXT_MUTED);
            timeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            timeTv.setPadding(dp(8), 0, 0, 0);
            topLine.addView(timeTv);
            info.addView(topLine);

            TextView snipTv = new TextView(this);
            String prefix = "";
            if (t.outgoing) {
                prefix = t.status == SmsRecord.STATUS_FAILED ? "Failed · " : "You: ";
            }
            snipTv.setText(prefix + (t.body != null ? t.body.replace('\n', ' ') : ""));
            snipTv.setTextColor(t.status == SmsRecord.STATUS_FAILED ? HANGUP_RED : TEXT_MUTED);
            snipTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            snipTv.setSingleLine(true);
            snipTv.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(snipTv);
            row.addView(info);

            row.setOnClickListener(v -> openSmsChat(t.peer, t.accountId));
            row.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this)
                        .setTitle(title)
                        .setItems(new String[]{"Call " + t.peer, "Delete conversation"}, (d, which) -> {
                            if (which == 0) dialDirect(t.peer);
                            else {
                                SmsRecord.deleteThread(this, t.peer);
                                renderSmsThreads();
                            }
                        })
                        .show();
                return true;
            });
            smsThreadsList.addView(row);
        }
    }

    private void renderSmsChat() {
        if (smsChatMessages == null || activeSmsPeer.isEmpty()) return;
        smsThreadsView.setVisibility(View.GONE);
        smsChatView.setVisibility(View.VISIBLE);

        String resolved = ContactsHelper.lookupName(this, activeSmsPeer);
        tvChatPeerName.setText(!resolved.isEmpty() ? resolved : activeSmsPeer);

        List<SmsRecord> msgs = SmsRecord.getConversation(this, activeSmsPeer);
        if (activeSmsAccountId.isEmpty()) {
            for (int i = msgs.size() - 1; i >= 0; i--) {
                if (!msgs.get(i).accountId.isEmpty()) {
                    activeSmsAccountId = msgs.get(i).accountId;
                    break;
                }
            }
            if (activeSmsAccountId.isEmpty()) {
                activeSmsAccountId = SipAccount.getActiveId(this);
            }
        }

        List<SipService.AccountStatus> lines = sipService != null
                ? sipService.getAccountStatuses() : java.util.Collections.emptyList();
        if (lines.size() > 1) {
            SipAccount chosen = SipAccount.loadById(this, activeSmsAccountId);
            if (chosen == null) chosen = SipAccount.load(this);
            tvChatPeerSub.setText("via " + chosen.getShortLabel() + " ▾");
        } else {
            tvChatPeerSub.setText(!resolved.isEmpty() ? activeSmsPeer : "SIP MESSAGE (RFC 3428)");
        }

        smsChatMessages.removeAllViews();
        if (msgs.isEmpty()) {
            TextView hint = new TextView(this);
            hint.setText("Send a SIP MESSAGE to " + activeSmsPeer);
            hint.setTextColor(TEXT_MUTED);
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            hint.setGravity(Gravity.CENTER);
            hint.setPadding(0, dp(36), 0, 0);
            smsChatMessages.addView(hint);
            return;
        }

        SimpleDateFormat fmt = new SimpleDateFormat("HH:mm", Locale.US);
        int maxBubbleW = getResources().getDisplayMetrics().widthPixels * 78 / 100;

        for (SmsRecord m : msgs) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(m.outgoing ? Gravity.END : Gravity.START);
            row.setPadding(0, dp(3), 0, dp(3));

            LinearLayout bubble = new LinearLayout(this);
            bubble.setOrientation(LinearLayout.VERTICAL);
            bubble.setBackground(roundRect(m.outgoing ? ACCENT_PILL : BG_TONAL, 18, 0));
            bubble.setPadding(dp(13), dp(8), dp(13), dp(7));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bubble.setLayoutParams(bLp);

            TextView tvBody = new TextView(this);
            tvBody.setText(m.body);
            tvBody.setTextColor(m.outgoing ? ACCENT_ON_PILL : TEXT_PRIMARY);
            tvBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            tvBody.setMaxWidth(maxBubbleW);
            bubble.addView(tvBody);

            TextView tvMeta = new TextView(this);
            String ts = fmt.format(new Date(m.timestampMs));
            if (m.outgoing) {
                if (m.status == SmsRecord.STATUS_SENDING) ts += " · Sending…";
                else if (m.status == SmsRecord.STATUS_SENT) ts += " · Sent";
                else if (m.status == SmsRecord.STATUS_FAILED) {
                    ts += " · Failed" + (m.detail != null && !m.detail.isEmpty() ? " (" + m.detail + ")" : "");
                }
            }
            tvMeta.setText(ts);
            tvMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            tvMeta.setTextColor(m.status == SmsRecord.STATUS_FAILED
                    ? HANGUP_RED
                    : (m.outgoing ? 0xFFB8CEEA : TEXT_MUTED));
            tvMeta.setGravity(m.outgoing ? Gravity.END : Gravity.START);
            tvMeta.setPadding(0, dp(3), 0, 0);
            tvMeta.setMaxWidth(maxBubbleW);
            bubble.addView(tvMeta);

            row.addView(bubble);
            smsChatMessages.addView(row);
        }
        smsChatScroll.post(() -> smsChatScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void showNewMessageDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(12), dp(20), dp(4));

        final EditText etTarget = new EditText(this);
        etTarget.setHint("Number or SIP URI (e.g. 1002)");
        etTarget.setSingleLine(true);
        etTarget.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        form.addView(etTarget);

        new AlertDialog.Builder(this)
                .setTitle("New SIP Message")
                .setView(form)
                .setPositiveButton("Chat", (d, w) -> {
                    String t = etTarget.getText().toString().trim();
                    if (!t.isEmpty()) openSmsChat(t);
                })
                .setNeutralButton("Contacts", (d, w) -> showContactPickerForSms())
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showContactPickerForSms() {
        if (!contactsLoaded && !contactsLoading) loadContactsAsync(false);
        final List<SipContact> list = new ArrayList<>(cachedContacts);
        if (list.isEmpty()) {
            Toast.makeText(this, "No contacts loaded yet", Toast.LENGTH_SHORT).show();
            return;
        }
        int maxShow = Math.min(list.size(), 50);
        String[] labels = new String[maxShow];
        for (int i = 0; i < maxShow; i++) {
            SipContact c = list.get(i);
            labels[i] = c.name + " (" + c.target + ")";
        }
        new AlertDialog.Builder(this)
                .setTitle("Choose Contact")
                .setItems(labels, (d, which) -> openSmsChat(list.get(which).target))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showChatLinePicker() {
        if (sipService == null) return;
        final List<SipService.AccountStatus> lines = sipService.getAccountStatuses();
        if (lines.size() <= 1) return;
        String[] labels = new String[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            SipService.AccountStatus s = lines.get(i);
            labels[i] = (s.id.equals(activeSmsAccountId) ? "● " : "○ ") + s.label;
        }
        new AlertDialog.Builder(this)
                .setTitle("Send SIP MESSAGE from")
                .setItems(labels, (d, which) -> {
                    activeSmsAccountId = lines.get(which).id;
                    renderSmsChat();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    @Override
    public void onLogUpdated() {
    }

    private void showLogsDialog() {
        String text = sipService != null ? sipService.getLogsText() : "";
        if (text.isEmpty()) text = "(no SIP traffic yet)";
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        int p = dp(12);
        tv.setPadding(p, p, p, p);
        sv.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle("SIP Log")
                .setView(sv)
                .setNegativeButton("Clear", (d, w) -> {
                    if (sipService != null) sipService.clearLogs();
                })
                .setPositiveButton("Close", null)
                .show();
    }

    private boolean hasMicPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestContactsPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, REQ_PERMISSIONS);
    }

    private void requestRequiredPermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        List<String> needed = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO);
        }
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CALL_PHONE);
        }
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.READ_CONTACTS);
        }
        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!needed.isEmpty()) {
            requestPermissions(needed.toArray(new String[0]), REQ_PERMISSIONS);
        }
    }

    // --- Pixel UI Builders ---

    private ImageButton makeHeaderIconBtn(int iconRes, String desc, View.OnClickListener listener) {
        ImageButton b = makeIconBtn(iconRes, 38, 20, TEXT_MUTED, listener);
        b.setContentDescription(desc);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(38), dp(38));
        lp.leftMargin = dp(2);
        b.setLayoutParams(lp);
        return b;
    }

    private ImageButton makeIconBtn(int iconRes, int boxDp, int iconDp, int tint, View.OnClickListener listener) {
        ImageButton b = new ImageButton(this);
        b.setImageResource(iconRes);
        b.setColorFilter(tint);
        b.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = dp((boxDp - iconDp) / 2);
        b.setPadding(pad, pad, pad, pad);
        b.setBackground(rippleCircle(Color.TRANSPARENT));
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(boxDp), dp(boxDp)));
        b.setOnClickListener(listener);
        return b;
    }

    private LinearLayout makePixelNavTab(int iconRes, String label, View.OnClickListener listener) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setBackground(rippleRect(Color.TRANSPARENT));
        col.setPadding(0, dp(6), 0, dp(4));
        col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        FrameLayout pill = new FrameLayout(this);
        pill.setLayoutParams(new LinearLayout.LayoutParams(dp(54), dp(32)));

        ImageView iv = new ImageView(this);
        iv.setImageResource(iconRes);
        iv.setColorFilter(TEXT_MUTED);
        FrameLayout.LayoutParams ivLp = new FrameLayout.LayoutParams(dp(22), dp(22));
        ivLp.gravity = Gravity.CENTER;
        iv.setLayoutParams(ivLp);
        pill.addView(iv);
        col.addView(pill);

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(TEXT_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setGravity(Gravity.CENTER);
        tv.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        tv.setPadding(0, dp(4), 0, 0);
        col.addView(tv);

        col.setOnClickListener(listener);
        return col;
    }

    private ImageView addInCallAction(LinearLayout row, int iconRes, String label, View.OnClickListener listener) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        ImageView pillBtn = new ImageView(this);
        pillBtn.setImageResource(iconRes);
        pillBtn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        pillBtn.setPadding(dp(18), dp(16), dp(18), dp(16));
        pillBtn.setClickable(true);
        pillBtn.setFocusable(true);
        pillBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(68), dp(56)));
        stylePillToggle(pillBtn, false);
        pillBtn.setOnClickListener(listener);
        col.addView(pillBtn);

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(TEXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(0, dp(7), 0, 0);
        col.addView(tv);

        row.addView(col);
        return pillBtn;
    }

    private LinearLayout makeBigPillButton(int iconRes, String label, int bgColor, View.OnClickListener listener) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);

        ImageButton btn = new ImageButton(this);
        btn.setImageResource(iconRes);
        btn.setColorFilter(Color.WHITE);
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btn.setPadding(dp(18), dp(18), dp(18), dp(18));
        btn.setBackground(ripplePill(bgColor, 64));
        btn.setLayoutParams(new LinearLayout.LayoutParams(dp(108), dp(64)));
        btn.setOnClickListener(listener);
        col.addView(btn);

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(TEXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(0, dp(6), 0, 0);
        col.addView(tv);
        return col;
    }

    private void stylePillToggle(ImageView iv, boolean active) {
        iv.setBackground(ripplePill(active ? ACCENT_BLUE : BG_TONAL, 56));
        iv.setColorFilter(active ? 0xFF062E6F : TEXT_PRIMARY);
    }

    private GradientDrawable roundRect(int fill, int radiusDp, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private Drawable ripplePill(int fill, int heightDp) {
        GradientDrawable d = roundRect(fill, heightDp / 2, 0);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            GradientDrawable mask = roundRect(Color.WHITE, heightDp / 2, 0);
            return new RippleDrawable(ColorStateList.valueOf(0x38FFFFFF), d, mask);
        }
        return d;
    }

    private Drawable rippleCircle(int fill) {
        GradientDrawable d = circle(fill);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            GradientDrawable mask = circle(Color.WHITE);
            return new RippleDrawable(ColorStateList.valueOf(0x38FFFFFF),
                    fill == Color.TRANSPARENT ? null : d, mask);
        }
        return d;
    }

    private Drawable rippleRect(int fill) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            GradientDrawable mask = new GradientDrawable();
            mask.setColor(Color.WHITE);
            return new RippleDrawable(ColorStateList.valueOf(0x28FFFFFF),
                    fill == Color.TRANSPARENT ? null : d, mask);
        }
        return d;
    }

    private GradientDrawable circle(int fill) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fill);
        return d;
    }

    private int dp(int val) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, getResources().getDisplayMetrics()));
    }
}
