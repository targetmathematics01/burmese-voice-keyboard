package com.yadanar.burmesekeyboard;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

final class KeyboardView extends LinearLayout {
    enum Layout { BURMESE, ENGLISH, SYMBOLS }
    enum Voice { IDLE, LISTENING, PROCESSING }

    interface Actions {
        void type(String text);
        void delete();
        void enter();
        void toggleShift();
        void toggleLanguage();
        void toggleSymbols();
        void pickKeyboard();
        void microphone();
        void cancelVoice();
    }

    private static final String[] BURMESE = {
        "ဆ တ န မ အ ပ က င သ စ",
        "ေ ျ ိ ် ါ ့ ြ ု ူ း",
        "ဖ ထ ခ လ ဘ ည ာ ယ ရ ဝ",
        "ဟ ဂ ဒ ဇ ဗ ွ ှ ဲ"
    };
    private static final String[] BURMESE_SHIFT = {
        "ဃ ဈ ဉ ဋ ဌ ဍ ဎ ဏ ဓ ဠ",
        "ဣ ဤ ဥ ဦ ဧ ဩ ဪ ဿ ၌ ၍",
        "၎ ၏ ္ င်္ ဲ ံ ွ ှ ၊ ။",
        "“ ” ‘ ’ … — / :"
    };
    private static final String[] ENGLISH = {
        "1 2 3 4 5 6 7 8 9 0",
        "q w e r t y u i o p",
        "a s d f g h j k l",
        "z x c v b n m"
    };
    private static final String[] SYMBOLS = {
        "1 2 3 4 5 6 7 8 9 0",
        "၁ ၂ ၃ ၄ ၅ ၆ ၇ ၈ ၉ ၀",
        "@ # % & - + ( ) / :",
        "! ? ; ' \" , . ။"
    };

    private static final long BACKSPACE_INITIAL_DELAY_MS = 350L;
    private static final long BACKSPACE_REPEAT_MS = 55L;
    private static final long BACKSPACE_FAST_REPEAT_MS = 32L;

    private final Actions actions;
    private final AudioManager audioManager;
    private final Vibrator vibrator;
    private final LinearLayout keyRows;
    private final TextView status;
    private final TextView cancel;
    private final MicButton mic;
    private final int rowHeight;
    private final int bottomRowHeight;

    KeyboardView(Context context, Actions actions) {
        super(context);
        this.actions = actions;
        this.audioManager = context.getSystemService(AudioManager.class);
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager vm = context.getSystemService(VibratorManager.class);
            this.vibrator = vm != null ? vm.getDefaultVibrator() : null;
        } else {
            this.vibrator = context.getSystemService(Vibrator.class);
        }

        boolean landscape = getResources().getConfiguration().orientation
            == Configuration.ORIENTATION_LANDSCAPE;
        rowHeight = landscape ? 30 : 38;
        bottomRowHeight = landscape ? 29 : 36;
        setOrientation(VERTICAL);
        setPadding(dp(3), dp(2), dp(3), dp(2));
        setBackgroundColor(Ui.PAPER);

        LinearLayout toolbar = new LinearLayout(context);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        addView(toolbar, new LayoutParams(LayoutParams.MATCH_PARENT, dp(landscape ? 28 : 34)));

        TextView globe = Ui.label(context, "⌨", 16, Ui.INK, false);
        globe.setContentDescription(context.getString(R.string.keyboard_picker));
        Ui.action(globe, Ui.CONTROL, 7, 0, actions::pickKeyboard);
        attachTouchFeedback(globe, AudioManager.FX_KEYPRESS_STANDARD);
        LinearLayout.LayoutParams globeParams = new LayoutParams(dp(32), dp(26));
        globeParams.setMargins(dp(2), 0, dp(6), 0);
        toolbar.addView(globe, globeParams);

        status = Ui.label(context, "", 12, Ui.MUTED, true);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        toolbar.addView(status, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));

        cancel = Ui.label(context, context.getString(R.string.cancel), 11, Ui.INK, true);
        Ui.action(cancel, Ui.CONTROL, 7, 0, actions::cancelVoice);
        attachTouchFeedback(cancel, AudioManager.FX_KEYPRESS_STANDARD);
        LayoutParams cancelParams = new LayoutParams(dp(50), dp(26));
        cancelParams.setMargins(dp(3), 0, dp(3), 0);
        toolbar.addView(cancel, cancelParams);

        mic = new MicButton(context);
        mic.setOnClickListener(view -> actions.microphone());
        attachTouchFeedback(mic, AudioManager.FX_KEYPRESS_STANDARD);
        LayoutParams micParams = new LayoutParams(dp(42), dp(28));
        micParams.setMargins(dp(3), 0, dp(2), 0);
        toolbar.addView(mic, micParams);

        keyRows = new LinearLayout(context);
        keyRows.setOrientation(VERTICAL);
        addView(keyRows, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets safe = insets.getInsets(
                WindowInsets.Type.navigationBars() | WindowInsets.Type.displayCutout());
            setPadding(dp(3) + safe.left, dp(2), dp(3) + safe.right, dp(2) + safe.bottom);
        } else {
            setPadding(dp(3), dp(2), dp(3), dp(2) + insets.getSystemWindowInsetBottom());
        }
        return super.onApplyWindowInsets(insets);
    }

    void renderKeys(Layout layout, Layout language, boolean shift, String enterLabel) {
        keyRows.removeAllViews();
        String[] rows;
        switch (layout) {
            case ENGLISH: rows = ENGLISH; break;
            case SYMBOLS: rows = SYMBOLS; break;
            default: rows = shift ? BURMESE_SHIFT : BURMESE;
        }

        for (int i = 0; i < rows.length; i++) {
            LinearLayout row = row(rowHeight);
            boolean last = i == rows.length - 1;
            if (last && layout != Layout.SYMBOLS) {
                key(row, "⇧", getContext().getString(R.string.shift), shift ? Ui.ACTIVE : Ui.CONTROL,
                    shift ? Ui.DARK : Ui.INK, 1.05f, AudioManager.FX_KEYPRESS_STANDARD,
                    actions::toggleShift);
            }
            for (String value : rows[i].split(" ")) {
                String text = layout == Layout.ENGLISH && shift ? value.toUpperCase(Locale.ROOT) : value;
                String cap = isMyanmarMark(text) ? "◌" + text : text;
                key(row, cap, text, Ui.SURFACE, Ui.INK, 1f, AudioManager.FX_KEYPRESS_STANDARD,
                    () -> actions.type(text));
            }
            if (last) {
                backspaceKey(row, 1.05f);
            }
        }

        LinearLayout bottom = row(bottomRowHeight);
        String symbols = layout == Layout.SYMBOLS ? (language == Layout.BURMESE ? "မြန်" : "ABC") : "123";
        key(bottom, symbols, null, Ui.CONTROL, Ui.INK, 1.1f, AudioManager.FX_KEYPRESS_STANDARD,
            actions::toggleSymbols);
        String languageLabel = language == Layout.BURMESE ? "EN" : "မြန်";
        key(bottom, languageLabel, getContext().getString(R.string.language_switch),
            Ui.CONTROL, Ui.INK, 1.1f, AudioManager.FX_KEYPRESS_STANDARD, actions::toggleLanguage);
        String punctuation = language == Layout.BURMESE ? "၊" : ",";
        key(bottom, punctuation, null, Ui.SURFACE, Ui.INK, 0.85f, AudioManager.FX_KEYPRESS_STANDARD,
            () -> actions.type(punctuation));
        String space = language == Layout.BURMESE ? "မြန်မာ" : "English";
        key(bottom, space, getContext().getString(R.string.space), Ui.SURFACE, Ui.MUTED, 3.7f,
            AudioManager.FX_KEYPRESS_SPACEBAR, () -> actions.type(" "));
        String stop = language == Layout.BURMESE ? "။" : ".";
        key(bottom, stop, null, Ui.SURFACE, Ui.INK, 0.85f, AudioManager.FX_KEYPRESS_STANDARD,
            () -> actions.type(stop));
        key(bottom, "↵", enterLabel, Ui.ACTIVE, Ui.DARK, 1.2f, AudioManager.FX_KEYPRESS_RETURN,
            actions::enter);
    }

    void showVoice(Voice voice, int message, boolean enabled) {
        status.setText(message);
        status.setTextColor(voice == Voice.IDLE ? Ui.MUTED : Ui.INK);
        cancel.setVisibility(voice == Voice.LISTENING ? VISIBLE : GONE);
        mic.setState(voice, enabled);
    }

    void setVoiceLevel(float level) {
        mic.setLevel(level);
    }

    private LinearLayout row(int heightDp) {
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER);
        keyRows.addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, dp(heightDp)));
        return row;
    }

    private TextView createKeyView(LinearLayout row, String text, String description,
                                   int fill, int foreground, float weight) {
        float size = text.length() > 2 ? 12.5f : 16.5f;
        if (isMyanmarMark(text.substring(text.startsWith("◌") ? 1 : 0))) {
            size = 15f;
        }
        TextView key = Ui.label(getContext(), text, Math.round(size), foreground, false);
        key.setTextSize(size);
        if (description != null && !description.equals(text) && !text.startsWith("◌")) {
            key.setContentDescription(description);
        }
        key.setSingleLine(true);
        key.setPadding(0, 0, 0, 0);
        key.setGravity(Gravity.CENTER);
        key.setBackground(new RippleDrawable(
            ColorStateList.valueOf(fill == Ui.ACTIVE ? 0x22000000 : 0x2AFFFFFF),
            Ui.shape(getContext(), fill, 6, fill == Ui.SURFACE ? Ui.EDGE : 0), null));
        key.setFocusable(true);
        key.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Button.class.getName());
            }
        });
        LayoutParams params = new LayoutParams(0, LayoutParams.MATCH_PARENT, weight);
        int hMargin = Math.max(1, Math.round(1.4f * getResources().getDisplayMetrics().density));
        int vMargin = Math.max(1, Math.round(1.3f * getResources().getDisplayMetrics().density));
        params.setMargins(hMargin, vMargin, hMargin, vMargin);
        row.addView(key, params);
        return key;
    }

    private void key(LinearLayout row, String text, String description,
                     int fill, int foreground, float weight, int soundEffect, Runnable press) {
        TextView key = createKeyView(row, text, description, fill, foreground, weight);
        key.setOnClickListener(view -> press.run());
        attachTouchFeedback(key, soundEffect);
    }

    private void backspaceKey(LinearLayout row, float weight) {
        TextView key = createKeyView(row, "⌫", getContext().getString(R.string.delete),
            Ui.CONTROL, Ui.INK, weight);
        final int[] repeatTicks = {0};
        final Runnable repeatDelete = new Runnable() {
            @Override
            public void run() {
                if (!key.isAttachedToWindow() || !key.isPressed()) {
                    return;
                }
                repeatTicks[0]++;
                playKeyFeedback(key, AudioManager.FX_KEYPRESS_DELETE, true);
                actions.delete();
                if (repeatTicks[0] > 18) {
                    actions.delete();
                }
                long nextDelay = repeatTicks[0] < 8 ? BACKSPACE_REPEAT_MS : BACKSPACE_FAST_REPEAT_MS;
                key.postDelayed(this, nextDelay);
            }
        };

        key.setOnClickListener(view -> {
            // Accessibility / keyboard activation fallback (touch path handles deletion directly)
            if (repeatTicks[0] == -1) {
                playKeyFeedback(key, AudioManager.FX_KEYPRESS_DELETE, false);
                actions.delete();
            }
            repeatTicks[0] = -1;
        });
        repeatTicks[0] = -1;

        final int slop = dp(24);
        key.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    repeatTicks[0] = 0;
                    view.setPressed(true);
                    if (view.getBackground() != null) {
                        view.getBackground().setHotspot(event.getX(), event.getY());
                    }
                    playKeyFeedback(view, AudioManager.FX_KEYPRESS_DELETE, false);
                    actions.delete();
                    view.removeCallbacks(repeatDelete);
                    view.postDelayed(repeatDelete, BACKSPACE_INITIAL_DELAY_MS);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float x = event.getX();
                    float y = event.getY();
                    if (x < -slop || x > view.getWidth() + slop
                            || y < -slop || y > view.getHeight() + slop) {
                        view.removeCallbacks(repeatDelete);
                        view.setPressed(false);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    view.removeCallbacks(repeatDelete);
                    view.setPressed(false);
                    repeatTicks[0] = -1;
                    return true;
                default:
                    return false;
            }
        });
    }

    private void attachTouchFeedback(View view, int soundEffect) {
        view.setOnTouchListener((v, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN && v.isEnabled()) {
                playKeyFeedback(v, soundEffect, false);
            }
            return false;
        });
    }

    private void playKeyFeedback(View view, int soundEffect, boolean lightRepeat) {
        // 1. Tactile key vibration
        boolean vibrated = false;
        if (vibrator != null && vibrator.hasVibrator()) {
            try {
                VibrationEffect effect = VibrationEffect.createOneShot(
                    lightRepeat ? 6L : 14L,
                    lightRepeat ? 65 : 130);
                if (Build.VERSION.SDK_INT >= 33) {
                    vibrator.vibrate(effect,
                        VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH));
                } else {
                    vibrator.vibrate(effect);
                }
                vibrated = true;
            } catch (RuntimeException ignored) {}
        }
        if (!vibrated) {
            view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP,
                HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
        }

        // 2. Key click sound (automatically respects Silent/Vibrate ringer mode)
        if (audioManager != null) {
            try {
                audioManager.playSoundEffect(soundEffect, lightRepeat ? 0.28f : 0.55f);
            } catch (RuntimeException ignored) {}
        }
    }

    private int dp(int value) {
        return Ui.dp(getContext(), value);
    }

    private static boolean isMyanmarMark(String value) {
        int first = value.codePointAt(0);
        return first >= 0x102B && first <= 0x103E;
    }

    private static final class MicButton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Voice voice = Voice.IDLE;
        private float level;

        MicButton(Context context) {
            super(context);
            setFocusable(true);
        }

        void setState(Voice state, boolean enabled) {
            voice = state;
            if (state != Voice.LISTENING) {
                level = 0f;
            }
            int fill = state == Voice.IDLE ? Ui.ACTIVE : Ui.CONTROL;
            setBackground(new RippleDrawable(
                ColorStateList.valueOf(state == Voice.IDLE ? 0x22000000 : 0x33FFFFFF),
                Ui.shape(getContext(), fill, 8, state == Voice.IDLE ? 0 : Ui.EDGE), null));
            int description = state == Voice.LISTENING ? R.string.mic_stop
                : state == Voice.PROCESSING ? R.string.mic_cancel : R.string.mic_start;
            setContentDescription(getContext().getString(description));
            setEnabled(enabled);
            setAlpha(enabled ? 1f : 0.45f);
            invalidate();
        }

        void setLevel(float value) {
            if (voice == Voice.LISTENING && Math.abs(level - value) > 0.02f) {
                level = value;
                invalidate();
            }
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(android.widget.Button.class.getName());
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.save();
            canvas.translate(getWidth() / 2f, getHeight() / 2f);
            float density = getResources().getDisplayMetrics().density;
            canvas.scale(density, density);
            if (voice == Voice.LISTENING && level > 0.03f) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x38FFFFFF);
                float r = 6.5f + level * 5.0f;
                canvas.drawCircle(0, 0, r, paint);
            }
            paint.setColor(voice == Voice.IDLE ? Ui.DARK : Ui.INK);
            paint.setStyle(Paint.Style.FILL);
            if (voice == Voice.LISTENING) {
                canvas.drawRoundRect(-5.2f, -5.2f, 5.2f, 5.2f, 1.8f, 1.8f, paint);
            } else if (voice == Voice.PROCESSING) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.8f);
                paint.setStrokeCap(Paint.Cap.ROUND);
                canvas.drawLine(-4.2f, -4.2f, 4.2f, 4.2f, paint);
                canvas.drawLine(-4.2f, 4.2f, 4.2f, -4.2f, paint);
            } else {
                canvas.drawRoundRect(-3.2f, -8.8f, 3.2f, 1.5f, 3.2f, 3.2f, paint);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setStrokeWidth(1.7f);
                canvas.drawArc(new RectF(-6.0f, -5.0f, 6.0f, 4.8f), 0, 180, false, paint);
                canvas.drawLine(0, 4.8f, 0, 8.0f, paint);
                canvas.drawLine(-3.2f, 8.0f, 3.2f, 8.0f, paint);
            }
            canvas.restore();
        }
    }
}
