package com.tinysip.dialer.ui;

import android.app.Activity;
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

/**
 * Google Pixel Material You Dark account settings screen with grouped cards
 * and collapsible advanced options.
 */
public final class SettingsActivity extends Activity {
    private static final int BG_CANVAS = 0xFF111318;
    private static final int BG_CARD = 0xFF1B1F27;
    private static final int BG_FIELD = 0xFF242A35;
    private static final int ACCENT_BLUE = 0xFFA8C7FA;
    private static final int CALL_GREEN = 0xFF1EA446;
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
    private Switch swAutoRegister;

    private boolean showPassword = false;
    private boolean advancedOpen = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SipAccount acc = SipAccount.load(this);

        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(BG_CANVAS);

        // Top App Bar (back arrow + title)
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
        btnBack.setOnClickListener(v -> finish());
        topBar.addView(btnBack);

        TextView title = new TextView(this);
        title.setText("SIP Account");
        title.setTextColor(TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(8), 0, 0, 0);
        topBar.addView(title);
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

        etServer = addField(acctCard, "SIP Server / Domain", acc.server, "pbx.example.com",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);

        // Port + Transport side-by-side
        LinearLayout portRow = new LinearLayout(this);
        portRow.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout portCol = new LinearLayout(this);
        portCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams pcLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        pcLp.rightMargin = dp(6);
        portCol.setLayoutParams(pcLp);
        etPort = addField(portCol, "Port", String.valueOf(acc.port), "5060", InputType.TYPE_CLASS_NUMBER);
        portRow.addView(portCol);

        LinearLayout transCol = new LinearLayout(this);
        transCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tcLp.leftMargin = dp(6);
        transCol.setLayoutParams(tcLp);
        spTransport = addSpinner(transCol, "Transport", TRANSPORTS, acc.transport);
        portRow.addView(transCol);
        acctCard.addView(portRow);

        etUsername = addField(acctCard, "Username / Extension", acc.username, "1001", InputType.TYPE_CLASS_TEXT);
        etPassword = addPasswordField(acctCard, "Password", acc.password);

        LinearLayout outRow = new LinearLayout(this);
        outRow.setOrientation(LinearLayout.HORIZONTAL);
        outRow.setGravity(Gravity.CENTER_VERTICAL);
        outRow.setPadding(dp(2), dp(10), 0, dp(2));

        LinearLayout outTextCol = new LinearLayout(this);
        outTextCol.setOrientation(LinearLayout.VERTICAL);
        outTextCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView tvOutTitle = new TextView(this);
        tvOutTitle.setText("Outgoing calls only");
        tvOutTitle.setTextColor(TEXT_PRIMARY);
        tvOutTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        outTextCol.addView(tvOutTitle);

        TextView tvOutSub = new TextView(this);
        tvOutSub.setText("No incoming registration or idle keep-alive");
        tvOutSub.setTextColor(TEXT_MUTED);
        tvOutSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        outTextCol.addView(tvOutSub);
        outRow.addView(outTextCol);

        swOutgoingOnly = new Switch(this);
        swOutgoingOnly.setChecked(acc.outgoingOnly);
        outRow.addView(swOutgoingOnly);
        acctCard.addView(outRow);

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

        etDisplayName = addField(advBody, "Display Name (optional)", acc.displayName, "Alice", InputType.TYPE_CLASS_TEXT);
        etAuthUser = addField(advBody, "Auth Username (optional)", acc.authUsername, "Same as username", InputType.TYPE_CLASS_TEXT);
        spCodec = addSpinner(advBody, "Audio Codec", CODECS, acc.preferredCodec);

        LinearLayout stunRow = new LinearLayout(this);
        stunRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout stunHostCol = new LinearLayout(this);
        stunHostCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f);
        shLp.rightMargin = dp(6);
        stunHostCol.setLayoutParams(shLp);
        etStunServer = addField(stunHostCol, "STUN Server (optional)", acc.stunServer, "stun.l.google.com",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        stunRow.addView(stunHostCol);

        LinearLayout stunPortCol = new LinearLayout(this);
        stunPortCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        spLp.leftMargin = dp(6);
        stunPortCol.setLayoutParams(spLp);
        etStunPort = addField(stunPortCol, "STUN Port", String.valueOf(acc.stunPort), "19302", InputType.TYPE_CLASS_NUMBER);
        stunRow.addView(stunPortCol);
        advBody.addView(stunRow);

        LinearLayout timerRow = new LinearLayout(this);
        timerRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout expCol = new LinearLayout(this);
        expCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ecLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        ecLp.rightMargin = dp(6);
        expCol.setLayoutParams(ecLp);
        etExpires = addField(expCol, "Expires (sec)", String.valueOf(acc.registerExpires), "300", InputType.TYPE_CLASS_NUMBER);
        timerRow.addView(expCol);

        LinearLayout kaCol = new LinearLayout(this);
        kaCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams kcLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        kcLp.leftMargin = dp(6);
        kaCol.setLayoutParams(kcLp);
        etKeepAlive = addField(kaCol, "Keep-Alive (sec)", String.valueOf(acc.keepAliveSec), "25", InputType.TYPE_CLASS_NUMBER);
        timerRow.addView(kaCol);
        advBody.addView(timerRow);

        LinearLayout autoRow = new LinearLayout(this);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.setPadding(0, dp(8), 0, dp(2));
        TextView tvAuto = new TextView(this);
        tvAuto.setText("Auto-register on startup");
        tvAuto.setTextColor(TEXT_PRIMARY);
        tvAuto.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tvAuto.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        autoRow.addView(tvAuto);

        swAutoRegister = new Switch(this);
        swAutoRegister.setChecked(acc.autoRegister);
        autoRow.addView(swAutoRegister);
        advBody.addView(autoRow);

        advToggleRow.setOnClickListener(v -> {
            advancedOpen = !advancedOpen;
            advBody.setVisibility(advancedOpen ? View.VISIBLE : View.GONE);
            tvAdvChevron.setText(advancedOpen ? "Hide  ▴" : "Codec · STUN · Timers  ▾");
        });
        advCard.addView(advBody);
        content.addView(advCard);

        // Save Pill
        final Button btnSave = new Button(this);
        btnSave.setText(acc.outgoingOnly ? "Save (Outgoing Only)" : "Save & Register");
        btnSave.setAllCaps(false);
        btnSave.setTextColor(Color.WHITE);
        btnSave.setTypeface(Typeface.DEFAULT_BOLD);
        btnSave.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        btnSave.setBackground(ripplePill(CALL_GREEN, 52));
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        saveLp.topMargin = dp(6);
        btnSave.setLayoutParams(saveLp);
        btnSave.setOnClickListener(v -> saveAndExit());
        swOutgoingOnly.setOnCheckedChangeListener((buttonView, isChecked) ->
                btnSave.setText(isChecked ? "Save (Outgoing Only)" : "Save & Register"));
        content.addView(btnSave);

        if (TelecomHelper.isSupported()) {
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

        setContentView(outer);
    }

    private void saveAndExit() {
        SipAccount a = new SipAccount();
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

        a.save(this);
        Intent svc = new Intent(this, SipService.class).setAction(SipService.ACTION_REGISTER);
        startService(svc);
        Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
        finish();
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

    private Drawable ripplePill(int fill, int heightDp) {
        GradientDrawable d = roundRect(fill, heightDp / 2);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            GradientDrawable mask = roundRect(Color.WHITE, heightDp / 2);
            return new RippleDrawable(ColorStateList.valueOf(0x38FFFFFF), d, mask);
        }
        return d;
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
