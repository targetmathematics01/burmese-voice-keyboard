package com.yadanar.burmesekeyboard;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.widget.TextView;

final class Ui {
    static final int PAPER = 0xFF080808;
    static final int SURFACE = 0xFF191919;
    static final int ACTIVE = Color.WHITE;
    static final int INK = 0xFFF5F5F5;
    static final int MUTED = 0xFFC2C2C2;
    static final int DARK = 0xFF080808;
    static final int CONTROL = 0xFF2B2B2B;
    static final int EDGE = 0xFF343434;

    private Ui() {}

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static TextView label(Context context, CharSequence text, int size, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        if (bold) {
            view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return view;
    }

    static GradientDrawable shape(Context context, int fill, int radius, int border) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(context, radius));
        if (border != 0) {
            shape.setStroke(dp(context, 1), border);
        }
        return shape;
    }

    static void action(TextView button, int fill, int radius, int border, Runnable press) {
        button.setGravity(Gravity.CENTER);
        button.setBackground(new RippleDrawable(
            ColorStateList.valueOf(fill == ACTIVE ? 0x22000000 : 0x2AFFFFFF), shape(button.getContext(), fill, radius, border), null));
        button.setFocusable(true);
        button.setAccessibilityDelegate(new android.view.View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(
                    android.view.View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Button.class.getName());
            }
        });
        button.setOnClickListener(view -> press.run());
    }
}
