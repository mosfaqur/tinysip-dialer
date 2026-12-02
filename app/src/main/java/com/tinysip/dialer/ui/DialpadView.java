package com.tinysip.dialer.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.widget.GridLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Google Pixel Phone style Material You tonal pill dialpad.
 */
public final class DialpadView extends GridLayout {
    public interface OnKeyListener {
        void onDigitPressed(char digit);
    }

    private static final String[] DIGITS = {
            "1", "2", "3",
            "4", "5", "6",
            "7", "8", "9",
            "*", "0", "#"
    };

    private static final String[] SUBS = {
            "", "ABC", "DEF",
            "GHI", "JKL", "MNO",
            "PQRS", "TUV", "WXYZ",
            "", "+", ""
    };

    private OnKeyListener keyListener;

    public DialpadView(Context context) {
        this(context, false);
    }

    public DialpadView(Context context, boolean compact) {
        super(context);
        setColumnCount(3);
        setRowCount(4);
        initKeys(context, compact);
    }

    public DialpadView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setColumnCount(3);
        setRowCount(4);
        initKeys(context, false);
    }

    public void setOnKeyListener(OnKeyListener listener) {
        this.keyListener = listener;
    }

    private void initKeys(Context ctx, boolean compact) {
        int keyHeight = dp(ctx, compact ? 54 : 64);
        int marginV = dp(ctx, compact ? 4 : 5);
        int marginH = dp(ctx, 5);
        int digitSp = compact ? 22 : 28;

        for (int i = 0; i < DIGITS.length; i++) {
            final String digit = DIGITS[i];
            final String sub = SUBS[i];

            LinearLayout pillBtn = new LinearLayout(ctx);
            pillBtn.setOrientation(LinearLayout.VERTICAL);
            pillBtn.setGravity(Gravity.CENTER);
            pillBtn.setClickable(true);
            pillBtn.setFocusable(true);
            pillBtn.setBackground(makePillKeyBg(ctx, compact, keyHeight));

            GridLayout.LayoutParams glp = new GridLayout.LayoutParams();
            glp.width = 0;
            glp.height = keyHeight;
            glp.columnSpec = GridLayout.spec(i % 3, 1f);
            glp.rowSpec = GridLayout.spec(i / 3, 1f);
            glp.setMargins(marginH, marginV, marginH, marginV);
            pillBtn.setLayoutParams(glp);

            TextView mainTv = new TextView(ctx);
            mainTv.setText(digit);
            mainTv.setTextColor(0xFFE3E3E3);
            mainTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, digitSp);
            mainTv.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
            mainTv.setIncludeFontPadding(false);
            mainTv.setGravity(Gravity.CENTER);
            pillBtn.addView(mainTv);

            if (!compact || !sub.isEmpty()) {
                TextView subTv = new TextView(ctx);
                subTv.setText(sub.isEmpty() ? " " : sub);
                subTv.setTextColor(0xFF9AA0A6);
                subTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
                subTv.setLetterSpacing(0.12f);
                subTv.setIncludeFontPadding(false);
                subTv.setGravity(Gravity.CENTER);
                pillBtn.addView(subTv);
            }

            pillBtn.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                if (keyListener != null) {
                    keyListener.onDigitPressed(digit.charAt(0));
                }
            });

            if ("0".equals(digit)) {
                pillBtn.setOnLongClickListener(v -> {
                    v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    if (keyListener != null) {
                        keyListener.onDigitPressed('+');
                    }
                    return true;
                });
            }

            addView(pillBtn);
        }
    }

    private static Drawable makePillKeyBg(Context ctx, boolean compact, int keyHeightPx) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(compact ? 0xFF282D37 : 0xFF222731);
        shape.setCornerRadius(keyHeightPx / 2f);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            return new RippleDrawable(ColorStateList.valueOf(0x38A8C7FA), shape, null);
        }
        return shape;
    }

    private static int dp(Context ctx, int val) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, val, ctx.getResources().getDisplayMetrics()));
    }
}
