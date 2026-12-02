package com.tinysip.dialer.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.text.method.PasswordTransformationMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.tinysip.dialer.R;
import com.tinysip.dialer.model.SipAccount;
import com.tinysip.dialer.service.SipService;
import com.tinysip.dialer.service.TelecomHelper;

import java.util.List;

/**
 * Google Pixel Material You Dark multi-account SIP manager and account editor.
 */
public final class SettingsActivity extends Activity {
    public static final String EXTRA_ACCOUNT_ID = "account_id";

    private static final int BG_CANVAS = 0xFF111318;
    private static final int BG_CARD = 0xFF1B1F27;
    private static final int BG_FIELD = 0xFF242A35;
    private static final int ACCENT_BLUE = 0xFFA8C7FA;
    private static final int ACCENT_PILL = 0xFF004A77;
    private static final int ACCENT_ON_PILL = 0xFFC2E7FF;
    private static final int CALL_GREEN = 0xFF1EA446;
    private static final int DELETE_RED = 0xFFEA4335;
    private static final int TEXT_PRIMARY = 0xFFE3E3E3;
    private static final int TEXT_MUTED = 0xFF9AA0A6;

    private static final String[] TRANSPORTS = {
            SipAccount.TRANSPORT_UDP,
            SipAccount.TRANSPORT_TCP,
            SipAccount.TRANSPORT_TLS
    };

    private static final String[] CODECS = {
            SipAccount.CODEC_PCMU,
            SipAccount.CODEC_PCMA
    };

    private boolean inEditor = false;
    private SipAccount editingAccount;

    private EditText etServer;
    private EditText etPort;
    private Spinner spTransport;
    private EditText etUsername;
    private EditText etPassword;
    private EditText etAuthUser;
    private EditText etDisplayName;
    private Spinner spCodec;
    private EditText etStunServer;
    private EditText etStunPort;
    private EditText etExpires;
    private EditText etKeepAlive;
    private Switch swOutgoingOnly;
    private Switch swSetDefault;
    private Switch swAutoRegister;

    private boolean showPassword = false;
    private boolean advancedOpen = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String targetId = getIntent() != null ? getIntent().getStringExtra(EXTRA_ACCOUNT_ID) : null;
        if (targetId != null && !targetId.isEmpty()) {
            SipAccount match = SipAccount.loadById(this, targetId);
            if (match != null) {
                showAccountEditor(match);
                return;
            }
        }
        List<SipAccount> all = SipAccount.loadAll(this);
        if (all.isEmpty()) {
            showAccountEditor(new SipAccount());
        } else {
            showAccountList();
        }
    }

    @Override
    public void onBackPressed() {
        if (inEditor && !SipAccount.loadAll(this).isEmpty()) {
            showAccountList();
            return;
        }
        super.onBackPressed();
    }

    private void showAccountList() {
        inEditor = false;
        List<SipAccount> all = SipAccount.loadAll(this);
        String activeId = SipAccount.getActiveId(this);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(BG_CANVAS);

        LinearLayout topBar = makeTopBar("SIP Accounts", v -> finish());
        ImageButton btnAdd = new ImageButton(this);
        btnAdd.setImageResource(R.drawable.ic_add);
        btnAdd.setColorFilter(ACCENT_BLUE);
        btnAdd.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnAdd.setPadding(dp(10), dp(10), dp(10), dp(10));
        btnAdd.setBackground(rippleCircle(BG_CARD));
        btnAdd.setLayoutParams(new LinearLayout.LayoutParams(dp(42), dp(42)));
        btnAdd.setContentDescription("Add SIP Account");
        btnAdd.setOnClickListener(v -> showAccountEditor(new SipAccount()));
        topBar.addView(btnAdd);
        outer.addView(topBar);

        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(6), dp(16), dp(24));
        scroll.addView(content);
        outer.addView(scroll);

        for (final SipAccount acc : all) {
            boolean isDefault = acc.id.equals(activeId);
            LinearLayout card = makeCard();
            card.setBackground(rippleRect(BG_CARD, 20));
            card.setOnClickListener(v -> showAccountEditor(acc));

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout titleRow = new LinearLayout(this);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvName = new TextView(this);
            tvName.setText(acc.getEffectiveDisplayName());
            tvName.setTextColor(TEXT_PRIMARY);
            tvName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            tvName.setTypeface(Typeface.DEFAULT_BOLD);
            tvName.setSingleLine(true);
            tvName.setEllipsize(TextUtils.TruncateAt.END);
            titleRow.addView(tvName);

            if (isDefault) {
                TextView badge = new TextView(this);
                badge.setText("Default");
                badge.setTextColor(ACCENT_ON_PILL);
                badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                badge.setTypeface(Typeface.DEFAULT_BOLD);
                badge.setBackground(roundRect(ACCENT_PILL, 10));
                badge.setPadding(dp(8), dp(2), dp(8), dp(2));
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                bLp.leftMargin = dp(8);
                badge.setLayoutParams(bLp);
                titleRow.addView(badge);
            }
            info.addView(titleRow);

            TextView tvSub = new TextView(this);
            String mode = !acc.enabled ? "Disabled"
                    : (acc.outgoingOnly ? "Outgoing only" : acc.transport + ":" + acc.port);
            tvSub.setText(acc.getShortLabel() + " · " + mode);
            tvSub.setTextColor(TEXT_MUTED);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tvSub.setPadding(0, dp(3), 0, 0);
            tvSub.setSingleLine(true);
            tvSub.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(tvSub);

            row.addView(info);

            Switch swEnabled = new Switch(this);
            swEnabled.setChecked(acc.enabled);
            swEnabled.setOnCheckedChangeListener((buttonView, checked) -> {
                acc.enabled = checked;
                SipAccount.saveAccount(this, acc);
                startService(new Intent(this, SipService.class).setAction(SipService.ACTION_REGISTER));
                tvSub.setText(acc.getShortLabel() + " · "
                        + (!checked ? "Disabled" : (acc.outgoingOnly ? "Outgoing only" : acc.transport + ":" + acc.port)));
            });
            row.addView(swEnabled);

            card.addView(row);
            content.addView(card);
        }

        Button btnAddCard = new Button(this);
        btnAddCard.setText("+ Add SIP Account");
        btnAddCard.setAllCaps(false);
        btnAddCard.setTextColor(ACCENT_ON_PILL);
        btnAddCard.setTypeface(Typeface.DEFAULT_BOLD);
        btnAddCard.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        btnAddCard.setBackground(ripplePill(ACCENT_PILL, 50));
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(50));
        addLp.topMargin = dp(6);
        btnAddCard.setLayoutParams(addLp);
        btnAddCard.setOnClickListener(v -> showAccountEditor(new SipAccount()));
        content.addView(btnAddCard);

        addTelecomButtonIfSupported(content);
        setContentView(outer);
    }

    private void showAccountEditor(SipAccount source) {
        inEditor = true;
        editingAccount = source != null ? source : new SipAccount();
        showPassword = false;
        advancedOpen = false;
        final boolean isExisting = editingAccount.id != null && !editingAccount.id.isEmpty();
        final boolean hasAnyExisting = !SipAccount.loadAll(this).isEmpty();
        String activeId = SipAccount.getActiveId(this);
        boolean isDefault = !hasAnyExisting || activeId.equals(editingAccount.id) || activeId.isEmpty();

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(BG_CANVAS);

        LinearLayout topBar = makeTopBar(
                isExisting ? "Edit SIP Account" : "Add SIP Account",
                v -> {
                    if (hasAnyExisting) showAccountList();
                    else finish();
                });

        if (isExisting) {
            TextView tvDelete = new TextView(this);
            tvDelete.setText("Delete");
            tvDelete.setTextColor(DELETE_RED);
            tvDelete.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            tvDelete.setTypeface(Typeface.DEFAULT_BOLD);
            tvDelete.setPadding(dp(12), dp(8), dp(4), dp(8));
            tvDelete.setOnClickListener(v -> confirmDelete(editingAccount));
            topBar.addView(tvDelete);
        }
        outer.addView(topBar);

        ScrollView scroll = new ScrollView(this);
        scroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(4), dp(16), dp(24));
        scroll.addView(content);
        outer.addView(scroll);

        // --- CARD 1: Primary Credentials ---
        LinearLayout acctCard = makeCard();
        acctCard.addView(makeSectionHeader("Credentials"));

        etServer = addField(acctCard, "SIP Server / Domain", editingAccount.server, "pbx.example.com",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);

        LinearLayout portRow = new LinearLayout(this);
        portRow.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout portCol = new LinearLayout(this);
        portCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        pcLp.rightMargin = dp(6);
        portCol.setLayoutParams(pcLp);
        etPort = addField(portCol, "Port", String.valueOf(editingAccount.port), "5060", InputType.TYPE_CLASS_NUMBER);
        portRow.addView(portCol);

        LinearLayout transCol = new LinearLayout(this);
        transCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tcLp.leftMargin = dp(6);
        transCol.setLayoutParams(tcLp);
        spTransport = addSpinner(transCol, "Transport", TRANSPORTS, editingAccount.transport);
        portRow.addView(transCol);
        acctCard.addView(portRow);

        etUsername = addField(acctCard, "Username / Extension", editingAccount.username, "1001", InputType.TYPE_CLASS_TEXT);
        etPassword = addPasswordField(acctCard, "Password", editingAccount.password);

        swOutgoingOnly = addSwitchRow(acctCard,
                "Outgoing calls only",
                "No incoming registration or idle keep-alive",
                editingAccount.outgoingOnly);

        swSetDefault = addSwitchRow(acctCard,
                "Default outbound line",
                "Used when placing calls or starting new chats",
                isDefault);

        content.addView(acctCard);

        // --- CARD 2: Collapsible Advanced Settings ---
        LinearLayout advCard = makeCard();
        LinearLayout advToggleRow = new LinearLayout(this);
        advToggleRow.setOrientation(LinearLayout.HORIZONTAL);
        advToggleRow.setGravity(Gravity.CENTER_VERTICAL);
        advToggleRow.setPadding(0, dp(2), 0, dp(2));

        TextView tvAdvTitle = new TextView(this);
        tvAdvTitle.setText("Advanced");
        tvAdvTitle.setTextColor(ACCENT_BLUE);
        tvAdvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvAdvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvAdvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        advToggleRow.addView(tvAdvTitle);

        final TextView tvAdvChevron = new TextView(this);
        tvAdvChevron.setText("Codec · STUN · Timers  ▾");
        tvAdvChevron.setTextColor(TEXT_MUTED);
        tvAdvChevron.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        advToggleRow.addView(tvAdvChevron);
        advCard.addView(advToggleRow);

        final LinearLayout advBody = new LinearLayout(this);
        advBody.setOrientation(LinearLayout.VERTICAL);
        advBody.setVisibility(View.GONE);
        advBody.setPadding(0, dp(8), 0, 0);

        etDisplayName = addField(advBody, "Display Name (optional)", editingAccount.displayName, "Alice", InputType.TYPE_CLASS_TEXT);
        etAuthUser = addField(advBody, "Auth Username (optional)", editingAccount.authUsername, "Same as username", InputType.TYPE_CLASS_TEXT);
        spCodec = addSpinner(advBody, "Audio Codec", CODECS, editingAccount.preferredCodec);

        LinearLayout stunRow = new LinearLayout(this);
        stunRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout stunHostCol = new LinearLayout(this);
        stunHostCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f);
        shLp.rightMargin = dp(6);
        stunHostCol.setLayoutParams(shLp);
        etStunServer = addField(stunHostCol, "STUN Server (optional)", editingAccount.stunServer, "stun.l.google.com",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        stunRow.addView(stunHostCol);

        LinearLayout stunPortCol = new LinearLayout(this);
        stunPortCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        spLp.leftMargin = dp(6);
        stunPortCol.setLayoutParams(spLp);
        etStunPort = addField(stunPortCol, "STUN Port", String.valueOf(editingAccount.stunPort), "19302", InputType.TYPE_CLASS_NUMBER);
        stunRow.addView(stunPortCol);
        advBody.addView(stunRow);

        LinearLayout timerRow = new LinearLayout(this);
        timerRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout expCol = new LinearLayout(this);
        expCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ecLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        ecLp.rightMargin = dp(6);
        expCol.setLayoutParams(ecLp);
        etExpires = addField(expCol, "Expires (sec)", String.valueOf(editingAccount.registerExpires), "300", InputType.TYPE_CLASS_NUMBER);
        timerRow.addView(expCol);

        LinearLayout kaCol = new LinearLayout(this);
        kaCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams kcLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        kcLp.leftMargin = dp(6);
        kaCol.setLayoutParams(kcLp);
        etKeepAlive = addField(kaCol, "Keep-Alive (sec)", String.valueOf(editingAccount.keepAliveSec), "25", InputType.TYPE_CLASS_NUMBER);
        timerRow.addView(kaCol);
        advBody.addView(timerRow);

        swAutoRegister = addSwitchRow(advBody, "Auto-register on startup", null, editingAccount.autoRegister);

        advToggleRow.setOnClickListener(v -> {
            advancedOpen = !advancedOpen;
            advBody.setVisibility(advancedOpen ? View.VISIBLE : View.GONE);
            tvAdvChevron.setText(advancedOpen ? "Hide  ▴" : "Codec · STUN · Timers  ▾");
        });
        advCard.addView(advBody);
        content.addView(advCard);

        // Save Pill
        final Button btnSave = new Button(this);
        btnSave.setText(editingAccount.outgoingOnly ? "Save (Outgoing Only)" : "Save & Register");
        btnSave.setAllCaps(false);
        btnSave.setTextColor(Color.WHITE);
        btnSave.setTypeface(Typeface.DEFAULT_BOLD);
        btnSave.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        btnSave.setBackground(ripplePill(CALL_GREEN, 52));
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        saveLp.topMargin = dp(6);
        btnSave.setLayoutParams(saveLp);
        btnSave.setOnClickListener(v -> saveAccountForm());
        swOutgoingOnly.setOnCheckedChangeListener((buttonView, isChecked) ->
                btnSave.setText(isChecked ? "Save (Outgoing Only)" : "Save & Register"));
        content.addView(btnSave);

        setContentView(outer);
    }

    private void saveAccountForm() {
        SipAccount a = new SipAccount();
        a.id = editingAccount != null ? editingAccount.id : "";
        a.enabled = true;
        a.server = etServer.getText().toString().trim();
        a.port = parseIntOr(etPort.getText().toString(), 5060);
        a.transport = TRANSPORTS[spTransport.getSelectedItemPosition()];
        a.username = etUsername.getText().toString().trim();
        a.authUsername = etAuthUser.getText().toString().trim();
        a.password = etPassword.getText().toString();
        a.displayName = etDisplayName.getText().toString().trim();
        a.preferredCodec = CODECS[spCodec.getSelectedItemPosition()];
        a.stunServer = etStunServer.getText().toString().trim();
        a.stunPort = parseIntOr(etStunPort.getText().toString(), 19302);
        a.registerExpires = parseIntOr(etExpires.getText().toString(), 300);
        a.keepAliveSec = parseIntOr(etKeepAlive.getText().toString(), 25);
        a.outgoingOnly = swOutgoingOnly.isChecked();
        a.autoRegister = swAutoRegister.isChecked();

        if (a.server.isEmpty() || a.username.isEmpty()) {
            Toast.makeText(this, "Server and Username are required", Toast.LENGTH_SHORT).show();
            return;
        }

        SipAccount saved = SipAccount.saveAccount(this, a);
        if (swSetDefault.isChecked()) {
            SipAccount.setActiveId(this, saved.id);
        }
        startService(new Intent(this, SipService.class).setAction(SipService.ACTION_REGISTER));
        Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
        showAccountList();
    }

    private void confirmDelete(SipAccount acc) {
        new AlertDialog.Builder(this)
                .setTitle("Delete SIP Account?")
                .setMessage("Remove " + acc.getShortLabel() + "?")
                .setPositiveButton("Delete", (d, w) -> {
                    SipAccount.deleteAccount(this, acc.id);
                    startService(new Intent(this, SipService.class).setAction(SipService.ACTION_REGISTER));
                    if (SipAccount.loadAll(this).isEmpty()) {
                        finish();
                    } else {
                        showAccountList();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void addTelecomButtonIfSupported(LinearLayout content) {
        if (!TelecomHelper.isSupported()) return;
        Button btnNative = new Button(this);
        boolean enabled = TelecomHelper.isAccountEnabled(this);
        btnNative.setText(enabled
                ? "Native Phone Calling Account: Enabled"
                : "Open Phone Calling Accounts");
        btnNative.setAllCaps(false);
        btnNative.setTextColor(ACCENT_BLUE);
        btnNative.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btnNative.setBackground(ripplePill(BG_CARD, 46));
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        nlp.topMargin = dp(10);
        btnNative.setLayoutParams(nlp);
        btnNative.setOnClickListener(v -> {
            TelecomHelper.registerPhoneAccount(this, SipAccount.load(this));
            TelecomHelper.openCallingAccountsSettings(this);
        });
        content.addView(btnNative);
    }

    private LinearLayout makeTopBar(String heading, View.OnClickListener backListener) {
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(8), dp(8), dp(16), dp(8));

        ImageButton btnBack = new ImageButton(this);
        btnBack.setImageResource(R.drawable.ic_arrow_back);
        btnBack.setColorFilter(TEXT_PRIMARY);
        btnBack.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        btnBack.setPadding(dp(11), dp(11), dp(11), dp(11));
        btnBack.setBackground(rippleCircle(Color.TRANSPARENT));
        btnBack.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(44)));
        btnBack.setContentDescription("Back");
        btnBack.setOnClickListener(backListener);
        topBar.addView(btnBack);

        TextView title = new TextView(this);
        title.setText(heading);
        title.setTextColor(TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(8), 0, 0, 0);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        topBar.addView(title);
        return topBar;
    }

    private Switch addSwitchRow(LinearLayout parent, String label, String sub, boolean checked) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), dp(10), 0, dp(2));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView tvTitle = new TextView(this);
        tvTitle.setText(label);
        tvTitle.setTextColor(TEXT_PRIMARY);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        textCol.addView(tvTitle);

        if (sub != null && !sub.isEmpty()) {
            TextView tvSub = new TextView(this);
            tvSub.setText(sub);
            tvSub.setTextColor(TEXT_MUTED);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            textCol.addView(tvSub);
        }
        row.addView(textCol);

        Switch sw = new Switch(this);
        sw.setChecked(checked);
        row.addView(sw);
        parent.addView(row);
        return sw;
    }

    private LinearLayout makeCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundRect(BG_CARD, 20));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);
        return card;
    }

    private TextView makeSectionHeader(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(ACCENT_BLUE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, 0, 0, dp(6));
        return tv;
    }

    private EditText addField(LinearLayout parent, String label, String value, String hint, int inputType) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(TEXT_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(dp(2), dp(6), 0, dp(4));
        parent.addView(tv);

        EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setInputType(inputType);
        et.setText(value);
        et.setHint(hint);
        et.setHintTextColor(0xFF5F6368);
        et.setTextColor(TEXT_PRIMARY);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        et.setPadding(dp(14), dp(11), dp(14), dp(11));
        et.setBackground(roundRect(BG_FIELD, 12));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        et.setLayoutParams(lp);
        parent.addView(et);
        return et;
    }

    private EditText addPasswordField(LinearLayout parent, String label, String value) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(TEXT_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(dp(2), dp(6), 0, dp(4));
        parent.addView(tv);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(roundRect(BG_FIELD, 12));
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        boxLp.bottomMargin = dp(4);
        box.setLayoutParams(boxLp);

        final EditText et = new EditText(this);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        et.setTransformationMethod(PasswordTransformationMethod.getInstance());
        et.setText(value);
        et.setHint("SIP secret");
        et.setHintTextColor(0xFF5F6368);
        et.setTextColor(TEXT_PRIMARY);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        et.setBackground(null);
        et.setPadding(dp(14), dp(11), dp(8), dp(11));
        et.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(et);

        final TextView tvToggle = new TextView(this);
        tvToggle.setText("Show");
        tvToggle.setTextColor(ACCENT_BLUE);
        tvToggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvToggle.setPadding(dp(10), dp(10), dp(14), dp(10));
        tvToggle.setOnClickListener(v -> {
            showPassword = !showPassword;
            et.setTransformationMethod(showPassword ? null : PasswordTransformationMethod.getInstance());
            et.setSelection(et.getText().length());
            tvToggle.setText(showPassword ? "Hide" : "Show");
        });
        box.addView(tvToggle);
        parent.addView(box);
        return et;
    }

    private Spinner addSpinner(LinearLayout parent, String label, String[] options, String current) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(TEXT_MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(dp(2), dp(6), 0, dp(4));
        parent.addView(tv);

        Spinner sp = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, options) {
            @Override
            public View getView(int position, View convertView, ViewGroup parentGroup) {
                TextView item = (TextView) super.getView(position, convertView, parentGroup);
                item.setTextColor(TEXT_PRIMARY);
                item.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                return item;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(adapter);
        for (int i = 0; i < options.length; i++) {
            if (options[i].equalsIgnoreCase(current)) {
                sp.setSelection(i);
                break;
            }
        }
        sp.setBackground(roundRect(BG_FIELD, 12));
        sp.setPadding(dp(10), dp(10), dp(10), dp(10));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(4);
        sp.setLayoutParams(lp);
        parent.addView(sp);
        return sp;
    }

    private GradientDrawable roundRect(int fill, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private Drawable rippleRect(int fill, int radiusDp) {
        GradientDrawable d = roundRect(fill, radiusDp);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            GradientDrawable mask = roundRect(Color.WHITE, radiusDp);
            return new RippleDrawable(ColorStateList.valueOf(0x28FFFFFF), d, mask);
        }
        return d;
    }

    private Drawable ripplePill(int fill, int heightDp) {
        return rippleRect(fill, heightDp / 2);
    }

    private Drawable rippleCircle(int fill) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fill);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            GradientDrawable mask = new GradientDrawable();
            mask.setShape(GradientDrawable.OVAL);
            mask.setColor(Color.WHITE);
            return new RippleDrawable(ColorStateList.valueOf(0x38FFFFFF),
                    fill == Color.TRANSPARENT ? null : d, mask);
        }
        return d;
    }

    private static int parseIntOr(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private int dp(int val) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, getResources().getDisplayMetrics()));
    }
}
