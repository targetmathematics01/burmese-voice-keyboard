package com.yadanar.burmesekeyboard;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

final class KeyboardView extends LinearLayout {
    enum Layout { BURMESE, ENGLISH, SYMBOLS }
    enum Voice { IDLE, LISTENING, PROCESSING }

    static final class Suggestion {
        final String word;
        final int replaceChars;
        final boolean appendSpace;

        Suggestion(String word, int replaceChars, boolean appendSpace) {
            this.word = word;
            this.replaceChars = replaceChars;
            this.appendSpace = appendSpace;
        }
    }

    interface Actions {
        void type(String text);
        void moveCursor(int steps);
        void delete();
        void enter();
        void toggleShift();
        void toggleLanguage();
        void toggleBurmeseMode();
        void toggleSymbols();
        void toggleEmoji();
        void startEmojiSearch();
        void stopEmojiSearch();
        void selectEmojiCategory(int categoryIndex);
        void pickEmoji(String glyph);
        void pickSuggestion(Suggestion suggestion);
        void pickKeyboard();
        void microphone();
        void cancelVoice();
    }

    private static final String[] ENGLISH = {
        "1 2 3 4 5 6 7 8 9 0",
        "q w e r t y u i o p",
        "a s d f g h j k l",
        "z x c v b n m"
    };
    private static final String[] SYMBOLS = {
        "1 2 3 4 5 6 7 8 9 0",
        "[ ] { } \\ | = _ * $",
        "@ # % & - + ( ) / :",
        "! ? ; ' \" , ."
    };
    private static final String[] SYMBOLS_ALT = {
        "~ ` ^ < > ≤ ≥ ≠ ≈ ∞",
        "× ÷ ± √ ∑ ∫ π θ α β",
        "€ £ ¥ ฿ ₹ ° ′ ″ ∠ ·",
        "« » — – … • ✓"
    };
    private static final String[] ENGLISH_DOT_ALTS = {"?", "!", ",", "'", "\"", ":"};

    private static final long LONG_PRESS_DELAY_MS = 240L;
    private static final long BACKSPACE_INITIAL_DELAY_MS = 350L;
    private static final long BACKSPACE_REPEAT_MS = 55L;
    private static final long BACKSPACE_FAST_REPEAT_MS = 32L;

    private final Actions actions;
    private final AudioManager audioManager;
    private final Vibrator vibrator;
    private final LinearLayout keyRows;
    private final TextView emojiToggle;
    private final TextView emojiSearchTrigger;
    private final TextView modeToggle;
    private final TextView status;
    private final HorizontalScrollView suggestionScroll;
    private final LinearLayout suggestionRow;
    private final LinearLayout emojiSearchBar;
    private final TextView emojiSearchLabel;
    private final LinearLayout emojiSearchResults;
    private final TextView cancel;
    private final MicButton mic;
    private final int rowHeight;
    private final int bottomRowHeight;

    private Voice currentVoice = Voice.IDLE;
    private List<Suggestion> currentSuggestions = Collections.emptyList();
    private boolean emojiSearchActive;
    private View activeTouchKey;
    private PopupWindow altPopup;
    private LinearLayout altPopupStrip;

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
        rowHeight = landscape ? 37 : 52;
        bottomRowHeight = landscape ? 35 : 47;
        setOrientation(VERTICAL);
        setMotionEventSplittingEnabled(false);
        setPadding(dp(3), dp(3), dp(3), dp(3));
        setBackgroundColor(Ui.PAPER);

        LinearLayout toolbar = new LinearLayout(context);
        toolbar.setMotionEventSplittingEnabled(false);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        addView(toolbar, new LayoutParams(LayoutParams.MATCH_PARENT, dp(landscape ? 30 : 38)));

        TextView globe = Ui.label(context, "⌨", 16, Ui.INK, false);
        globe.setContentDescription(context.getString(R.string.keyboard_picker));
        Ui.action(globe, Ui.CONTROL, 7, 0, actions::pickKeyboard);
        attachTouchFeedback(globe, AudioManager.FX_KEYPRESS_STANDARD);
        LinearLayout.LayoutParams globeParams = new LayoutParams(dp(30), dp(26));
        globeParams.setMargins(dp(2), 0, dp(4), 0);
        toolbar.addView(globe, globeParams);

        emojiToggle = Ui.label(context, "☺", 16, Ui.INK, false);
        emojiToggle.setContentDescription(context.getString(R.string.emoji_open));
        Ui.action(emojiToggle, Ui.CONTROL, 7, 0, actions::toggleEmoji);
        attachTouchFeedback(emojiToggle, AudioManager.FX_KEYPRESS_STANDARD);
        LinearLayout.LayoutParams emojiParams = new LayoutParams(dp(30), dp(26));
        emojiParams.setMargins(0, 0, dp(4), 0);
        toolbar.addView(emojiToggle, emojiParams);

        emojiSearchTrigger = Ui.label(context, "🔍", 14, Ui.INK, false);
        emojiSearchTrigger.setContentDescription(context.getString(R.string.emoji_search));
        Ui.action(emojiSearchTrigger, Ui.CONTROL, 7, 0, actions::startEmojiSearch);
        attachTouchFeedback(emojiSearchTrigger, AudioManager.FX_KEYPRESS_STANDARD);
        emojiSearchTrigger.setVisibility(GONE);
        LinearLayout.LayoutParams searchTriggerParams = new LayoutParams(dp(30), dp(26));
        searchTriggerParams.setMargins(0, 0, dp(4), 0);
        toolbar.addView(emojiSearchTrigger, searchTriggerParams);

        modeToggle = Ui.label(context, "UNI", 10, Ui.INK, true);
        modeToggle.setContentDescription(context.getString(R.string.burmese_mode_switch));
        Ui.action(modeToggle, Ui.CONTROL, 7, 0, actions::toggleBurmeseMode);
        attachTouchFeedback(modeToggle, AudioManager.FX_KEYPRESS_STANDARD);
        LinearLayout.LayoutParams modeParams = new LayoutParams(dp(36), dp(26));
        modeParams.setMargins(0, 0, dp(5), 0);
        toolbar.addView(modeToggle, modeParams);

        FrameLayout centerHost = new FrameLayout(context);
        toolbar.addView(centerHost, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));

        status = Ui.label(context, "", 12, Ui.MUTED, true);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        centerHost.addView(status, new FrameLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        suggestionScroll = new HorizontalScrollView(context);
        suggestionScroll.setHorizontalScrollBarEnabled(false);
        suggestionRow = new LinearLayout(context);
        suggestionRow.setOrientation(HORIZONTAL);
        suggestionRow.setGravity(Gravity.CENTER_VERTICAL);
        suggestionScroll.addView(suggestionRow, new FrameLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        centerHost.addView(suggestionScroll, new FrameLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        emojiSearchBar = new LinearLayout(context);
        emojiSearchBar.setOrientation(HORIZONTAL);
        emojiSearchBar.setGravity(Gravity.CENTER_VERTICAL);

        emojiSearchLabel = Ui.label(context, "🔍", 11, Ui.DARK, true);
        emojiSearchLabel.setSingleLine(true);
        emojiSearchLabel.setMaxWidth(dp(96));
        emojiSearchLabel.setEllipsize(TextUtils.TruncateAt.START);
        emojiSearchLabel.setPadding(dp(7), 0, dp(7), 0);
        emojiSearchLabel.setBackground(Ui.shape(context, Ui.ACTIVE, 7, 0));
        emojiSearchLabel.setOnClickListener(v -> actions.stopEmojiSearch());
        LayoutParams qParams = new LayoutParams(LayoutParams.WRAP_CONTENT, dp(24));
        qParams.setMargins(0, 0, dp(4), 0);
        emojiSearchBar.addView(emojiSearchLabel, qParams);

        HorizontalScrollView emojiMatchScroll = new HorizontalScrollView(context);
        emojiMatchScroll.setHorizontalScrollBarEnabled(false);
        emojiSearchResults = new LinearLayout(context);
        emojiSearchResults.setOrientation(HORIZONTAL);
        emojiSearchResults.setGravity(Gravity.CENTER_VERTICAL);
        emojiMatchScroll.addView(emojiSearchResults, new FrameLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        emojiSearchBar.addView(emojiMatchScroll, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));
        centerHost.addView(emojiSearchBar, new FrameLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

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
        keyRows.setMotionEventSplittingEnabled(false);
        addView(keyRows, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        refreshCenterToolbar();
    }

    @Override
    protected void onDetachedFromWindow() {
        dismissAltPopup();
        activeTouchKey = null;
        super.onDetachedFromWindow();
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

    void renderKeys(Layout layout, Layout language, BurmeseComposer.Mode burmeseMode,
                    boolean shift, String enterLabel) {
        dismissAltPopup();
        activeTouchKey = null;
        emojiToggle.setBackground(Ui.shape(getContext(), Ui.CONTROL, 7, 0));
        emojiToggle.setTextColor(Ui.INK);
        emojiSearchTrigger.setVisibility(GONE);
        boolean isZawcode = burmeseMode == BurmeseComposer.Mode.ZAWCODE;
        modeToggle.setVisibility(language == Layout.BURMESE ? VISIBLE : GONE);
        modeToggle.setText(isZawcode ? "ZAW" : "UNI");
        modeToggle.setTextColor(isZawcode ? Ui.DARK : Ui.INK);
        modeToggle.setBackground(new RippleDrawable(
            ColorStateList.valueOf(isZawcode ? 0x22000000 : 0x2AFFFFFF),
            Ui.shape(getContext(), isZawcode ? Ui.ACTIVE : Ui.CONTROL, 7, 0), null));

        keyRows.removeAllViews();

        if (layout == Layout.BURMESE) {
            FrozenKeymap.KeySpec[][] bRows = FrozenKeymap.burmeseRows(shift);
            for (int i = 0; i < bRows.length; i++) {
                LinearLayout row = row(rowHeight);
                boolean last = i == bRows.length - 1;
                if (last) {
                    controlKey(row, "⇧", getContext().getString(R.string.shift),
                        shift ? Ui.ACTIVE : Ui.CONTROL, shift ? Ui.DARK : Ui.INK,
                        1.5f, AudioManager.FX_KEYPRESS_STANDARD, actions::toggleShift);
                }
                for (FrozenKeymap.KeySpec spec : bRows[i]) {
                    charKey(row, spec, 1f);
                }
                if (last) {
                    backspaceKey(row, 1.5f);
                }
            }
        } else {
            String[] rows = layout == Layout.ENGLISH ? ENGLISH : (shift ? SYMBOLS_ALT : SYMBOLS);
            for (int i = 0; i < rows.length; i++) {
                LinearLayout row = row(rowHeight);
                boolean last = i == rows.length - 1;
                if (last) {
                    if (layout == Layout.SYMBOLS) {
                        controlKey(row, shift ? "123" : "=\\<",
                            getContext().getString(R.string.symbols_page),
                            shift ? Ui.ACTIVE : Ui.CONTROL, shift ? Ui.DARK : Ui.INK,
                            1.5f, AudioManager.FX_KEYPRESS_STANDARD, actions::toggleShift);
                    } else {
                        controlKey(row, "⇧", getContext().getString(R.string.shift),
                            shift ? Ui.ACTIVE : Ui.CONTROL, shift ? Ui.DARK : Ui.INK,
                            1.5f, AudioManager.FX_KEYPRESS_STANDARD, actions::toggleShift);
                    }
                }
                for (String value : rows[i].split(" ")) {
                    FrozenKeymap.KeySpec spec;
                    if (layout == Layout.ENGLISH) {
                        String text = shift ? value.toUpperCase(Locale.ROOT) : value;
                        spec = new FrozenKeymap.KeySpec(text, text, null);
                    } else {
                        spec = symbolSpecFor(value);
                    }
                    charKey(row, spec, 1f);
                }
                if (last) {
                    backspaceKey(row, 1.5f);
                }
            }
        }

        // Row 5 (Bottom Row): Exact Frozen Keyboard layout
        LinearLayout bottom = row(bottomRowHeight);
        if (layout == Layout.BURMESE) {
            // 123 | ABC | ရ (shift: ဂ) | Space | ဟ (shift: ၊) | ယ (shift: ။) | ↵
            controlKey(bottom, "123", null, Ui.CONTROL, Ui.INK, 1.1f,
                AudioManager.FX_KEYPRESS_STANDARD, actions::toggleSymbols);
            controlKey(bottom, "ABC", getContext().getString(R.string.language_switch),
                Ui.CONTROL, Ui.INK, 1.1f, AudioManager.FX_KEYPRESS_STANDARD, actions::toggleLanguage);
            charKey(bottom, FrozenKeymap.bottomLeftConsonant(shift), 1.0f);
            spaceKey(bottom, isZawcode ? "မြန်မာ · Zaw" : "မြန်မာ", 3.5f);
            charKey(bottom, FrozenKeymap.bottomRightConsonant1(shift), 1.0f);
            charKey(bottom, FrozenKeymap.bottomRightConsonant2(shift), 1.0f);
            controlKey(bottom, "↵", enterLabel, Ui.ACTIVE, Ui.DARK, 1.3f,
                AudioManager.FX_KEYPRESS_RETURN, actions::enter);
        } else if (layout == Layout.ENGLISH) {
            // ကခ | 123 | , | English | . (long-press ? ! , ' " :) | ↵
            controlKey(bottom, "ကခ", getContext().getString(R.string.language_switch),
                Ui.CONTROL, Ui.INK, 1.15f, AudioManager.FX_KEYPRESS_STANDARD, actions::toggleLanguage);
            controlKey(bottom, "123", null, Ui.CONTROL, Ui.INK, 1.1f,
                AudioManager.FX_KEYPRESS_STANDARD, actions::toggleSymbols);
            charKey(bottom, new FrozenKeymap.KeySpec(",", ",", null), 0.9f);
            spaceKey(bottom, "English", 4.65f);
            charKey(bottom, new FrozenKeymap.KeySpec(".", ".", "?", ENGLISH_DOT_ALTS), 0.9f);
            controlKey(bottom, "↵", enterLabel, Ui.ACTIVE, Ui.DARK, 1.3f,
                AudioManager.FX_KEYPRESS_RETURN, actions::enter);
        } else {
            // SYMBOLS bottom row
            String backLabel = language == Layout.BURMESE ? "ကခ" : "ABC";
            String switchLang = language == Layout.BURMESE ? "ABC" : "ကခ";
            controlKey(bottom, backLabel, null, Ui.CONTROL, Ui.INK, 1.15f,
                AudioManager.FX_KEYPRESS_STANDARD, actions::toggleSymbols);
            controlKey(bottom, switchLang, getContext().getString(R.string.language_switch),
                Ui.CONTROL, Ui.INK, 1.1f, AudioManager.FX_KEYPRESS_STANDARD, actions::toggleLanguage);
            charKey(bottom, new FrozenKeymap.KeySpec("၊", "၊", null), 0.9f);
            String spaceLabel = language == Layout.BURMESE
                ? (isZawcode ? "မြန်မာ · Zaw" : "မြန်မာ") : "English";
            spaceKey(bottom, spaceLabel, 4.65f);
            charKey(bottom, new FrozenKeymap.KeySpec("။", "။", null), 0.9f);
            controlKey(bottom, "↵", enterLabel, Ui.ACTIVE, Ui.DARK, 1.3f,
                AudioManager.FX_KEYPRESS_RETURN, actions::enter);
        }
    }

    private static FrozenKeymap.KeySpec symbolSpecFor(String value) {
        switch (value) {
            case "1": return new FrozenKeymap.KeySpec(value, value, null, "¹", "½", "⅓", "¼");
            case "2": return new FrozenKeymap.KeySpec(value, value, null, "²", "⅔");
            case "3": return new FrozenKeymap.KeySpec(value, value, null, "³", "¾");
            case "0": return new FrozenKeymap.KeySpec(value, value, null, "⁰", "°");
            case "(": return new FrozenKeymap.KeySpec(value, value, null, "[", "{", "<");
            case ")": return new FrozenKeymap.KeySpec(value, value, null, "]", "}", ">");
            case "/": return new FrozenKeymap.KeySpec(value, value, null, "\\", "÷");
            case "-": return new FrozenKeymap.KeySpec(value, value, null, "_", "–", "—");
            case "+": return new FrozenKeymap.KeySpec(value, value, null, "±", "×");
            case "=": return new FrozenKeymap.KeySpec(value, value, null, "≠", "≈", "≤", "≥");
            case "*": return new FrozenKeymap.KeySpec(value, value, null, "×", "·", "•");
            case "%": return new FrozenKeymap.KeySpec(value, value, null, "‰");
            case "<": return new FrozenKeymap.KeySpec(value, value, null, "≤", "«", "‹");
            case ">": return new FrozenKeymap.KeySpec(value, value, null, "≥", "»", "›");
            case "'": return new FrozenKeymap.KeySpec(value, value, null, "’", "‘", "`");
            case "\"": return new FrozenKeymap.KeySpec(value, value, null, "”", "“", "«", "»");
            case "?": return new FrozenKeymap.KeySpec(value, value, null, "¿");
            case "!": return new FrozenKeymap.KeySpec(value, value, null, "¡");
            default: return new FrozenKeymap.KeySpec(value, value, null);
        }
    }

    private static final EmojiTabIconView.Kind[] CATEGORY_ICONS = {
        EmojiTabIconView.Kind.SMILEYS,
        EmojiTabIconView.Kind.PEOPLE,
        EmojiTabIconView.Kind.NATURE,
        EmojiTabIconView.Kind.FOOD,
        EmojiTabIconView.Kind.TRAVEL,
        EmojiTabIconView.Kind.ACTIVITIES,
        EmojiTabIconView.Kind.OBJECTS,
        EmojiTabIconView.Kind.SYMBOLS,
        EmojiTabIconView.Kind.FLAGS
    };

    void renderEmoji(EmojiCatalog catalog, int selectedCat, Layout language) {
        dismissAltPopup();
        activeTouchKey = null;
        emojiToggle.setBackground(Ui.shape(getContext(), Ui.ACTIVE, 7, 0));
        emojiToggle.setTextColor(Ui.DARK);
        emojiSearchTrigger.setVisibility(VISIBLE);
        modeToggle.setVisibility(GONE);
        keyRows.removeAllViews();

        boolean landscape = getResources().getConfiguration().orientation
            == Configuration.ORIENTATION_LANDSCAPE;
        int totalHeightPx = dp(rowHeight * 4 + bottomRowHeight);
        int headerH = dp(landscape ? 34 : 40);
        int dividerH = dp(1);
        int gridH = Math.max(dp(80), totalHeightPx - headerH - dividerH);

        LinearLayout header = new LinearLayout(getContext());
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Ui.SURFACE);
        keyRows.addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, headerH));

        String backLabel = language == Layout.BURMESE ? "ကခ" : "ABC";
        TextView backBtn = Ui.label(getContext(), backLabel, 13, Ui.INK, true);
        backBtn.setGravity(Gravity.CENTER);
        backBtn.setContentDescription(backLabel);
        backBtn.setBackground(new RippleDrawable(
            ColorStateList.valueOf(0x2AFFFFFF), null, null));
        backBtn.setOnClickListener(v -> actions.toggleEmoji());
        attachTouchFeedback(backBtn, AudioManager.FX_KEYPRESS_STANDARD);
        header.addView(backBtn, new LayoutParams(dp(44), LayoutParams.MATCH_PARENT));

        header.addView(verticalDivider(dp(22)));

        LinearLayout tabStrip = new LinearLayout(getContext());
        tabStrip.setOrientation(HORIZONTAL);
        tabStrip.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(tabStrip, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));

        addEmojiTab(tabStrip, EmojiTabIconView.Kind.RECENTS, "Recents", -1, selectedCat == -1);
        List<EmojiCatalog.Category> cats = catalog != null ? catalog.categories() : Collections.emptyList();
        for (int i = 0; i < cats.size() && i < CATEGORY_ICONS.length; i++) {
            addEmojiTab(tabStrip, CATEGORY_ICONS[i], cats.get(i).title, i, selectedCat == i);
        }

        header.addView(verticalDivider(dp(22)));

        TextView delBtn = Ui.label(getContext(), "⌫", 18, Ui.INK, false);
        delBtn.setGravity(Gravity.CENTER);
        delBtn.setContentDescription(getContext().getString(R.string.delete));
        delBtn.setBackground(new RippleDrawable(
            ColorStateList.valueOf(0x2AFFFFFF), null, null));
        attachBackspaceBehavior(delBtn);
        header.addView(delBtn, new LayoutParams(dp(44), LayoutParams.MATCH_PARENT));

        View bottomRule = new View(getContext());
        bottomRule.setBackgroundColor(Ui.EDGE);
        keyRows.addView(bottomRule, new LayoutParams(LayoutParams.MATCH_PARENT, dividerH));

        ScrollView scroll = new ScrollView(getContext());
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setBackgroundColor(Ui.PAPER);
        LinearLayout grid = new LinearLayout(getContext());
        grid.setOrientation(VERTICAL);
        grid.setPadding(dp(2), dp(4), dp(2), dp(4));
        scroll.addView(grid, new FrameLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        keyRows.addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, gridH));

        List<String> glyphs;
        if (catalog == null) {
            glyphs = Collections.emptyList();
        } else if (selectedCat < 0 || selectedCat >= cats.size()) {
            glyphs = catalog.recents();
        } else {
            EmojiCatalog.Category cat = cats.get(selectedCat);
            glyphs = new java.util.ArrayList<>(cat.items.size());
            for (EmojiCatalog.Item item : cat.items) {
                glyphs.add(item.glyph);
            }
        }

        final int cols = 7;
        final int cellHeight = dp(landscape ? 38 : 46);
        final int cellTextSp = landscape ? 21 : 25;
        for (int i = 0; i < glyphs.size(); i += cols) {
            LinearLayout gRow = new LinearLayout(getContext());
            gRow.setOrientation(HORIZONTAL);
            gRow.setGravity(Gravity.CENTER_VERTICAL);
            grid.addView(gRow, new LayoutParams(LayoutParams.MATCH_PARENT, cellHeight));
            for (int c = 0; c < cols; c++) {
                int idx = i + c;
                if (idx < glyphs.size()) {
                    String glyph = glyphs.get(idx);
                    TextView cell = Ui.label(getContext(), glyph, cellTextSp, Ui.INK, false);
                    cell.setGravity(Gravity.CENTER);
                    cell.setBackground(new RippleDrawable(
                        ColorStateList.valueOf(0x2AFFFFFF),
                        Ui.shape(getContext(), Ui.PAPER, 8, 0), null));
                    cell.setOnClickListener(v -> {
                        dismissAltPopup();
                        actions.pickEmoji(glyph);
                    });
                    String[] tones = catalog != null ? catalog.skinToneVariants(glyph) : null;
                    if (tones != null && tones.length >= 2) {
                        cell.setOnLongClickListener(v -> {
                            playKeyFeedback(v, AudioManager.FX_KEYPRESS_STANDARD, true);
                            showSkinTonePopup(v, tones);
                            return true;
                        });
                    }
                    attachTouchFeedback(cell, AudioManager.FX_KEYPRESS_STANDARD);
                    gRow.addView(cell, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
                } else {
                    gRow.addView(new View(getContext()), new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
                }
            }
        }
    }

    private View verticalDivider(int heightPx) {
        View divider = new View(getContext());
        divider.setBackgroundColor(Ui.EDGE);
        divider.setLayoutParams(new LayoutParams(dp(1), heightPx));
        return divider;
    }

    private void addEmojiTab(LinearLayout strip, EmojiTabIconView.Kind kind,
                             String description, int index, boolean selected) {
        EmojiTabIconView tab = new EmojiTabIconView(getContext(), kind, selected);
        tab.setContentDescription(description);
        tab.setOnClickListener(v -> actions.selectEmojiCategory(index));
        attachTouchFeedback(tab, AudioManager.FX_KEYPRESS_STANDARD);
        strip.addView(tab, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
    }

    private void showSkinTonePopup(View anchor, String[] variants) {
        dismissAltPopup();
        LinearLayout strip = new LinearLayout(getContext());
        strip.setOrientation(HORIZONTAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setPadding(dp(4), dp(4), dp(4), dp(4));
        strip.setBackground(Ui.shape(getContext(), Ui.SURFACE, 10, Ui.EDGE));
        strip.setElevation(dp(8));

        for (String variant : variants) {
            TextView cell = Ui.label(getContext(), variant, 24, Ui.INK, false);
            cell.setGravity(Gravity.CENTER);
            cell.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x2AFFFFFF),
                Ui.shape(getContext(), Ui.CONTROL, 7, 0), null));
            cell.setOnClickListener(v -> {
                dismissAltPopup();
                actions.pickEmoji(variant);
            });
            attachTouchFeedback(cell, AudioManager.FX_KEYPRESS_STANDARD);
            LayoutParams lp = new LayoutParams(dp(40), dp(40));
            lp.setMargins(dp(2), 0, dp(2), 0);
            strip.addView(cell, lp);
        }

        strip.measure(
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int popW = strip.getMeasuredWidth();
        int popH = strip.getMeasuredHeight();

        PopupWindow popup = new PopupWindow(strip, popW, popH, false);
        popup.setTouchable(true);
        popup.setOutsideTouchable(true);
        popup.setClippingEnabled(true);
        popup.setElevation(dp(8));
        int xOff = (anchor.getWidth() - popW) / 2;
        int yOff = -(anchor.getHeight() + popH + dp(4));
        try {
            popup.showAsDropDown(anchor, xOff, yOff);
            altPopup = popup;
            altPopupStrip = strip;
        } catch (RuntimeException ignored) {}
    }

    void setSuggestions(List<Suggestion> suggestions) {
        currentSuggestions = suggestions != null ? suggestions : Collections.emptyList();
        suggestionRow.removeAllViews();
        for (Suggestion item : currentSuggestions) {
            TextView pill = Ui.label(getContext(), item.word, 12, Ui.INK, true);
            pill.setSingleLine(true);
            pill.setPadding(dp(9), 0, dp(9), 0);
            pill.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x2AFFFFFF),
                Ui.shape(getContext(), Ui.CONTROL, 7, 0), null));
            pill.setOnClickListener(v -> actions.pickSuggestion(item));
            attachTouchFeedback(pill, AudioManager.FX_KEYPRESS_STANDARD);
            LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, dp(25));
            lp.setMargins(0, 0, dp(4), 0);
            suggestionRow.addView(pill, lp);
        }
        refreshCenterToolbar();
    }

    void showEmojiSearch(String query, List<String> matches) {
        emojiSearchActive = true;
        String display = query == null || query.isEmpty() ? "🔍  …" : "🔍 " + query + "  ✕";
        emojiSearchLabel.setText(display);
        emojiSearchResults.removeAllViews();
        if (matches != null) {
            for (String glyph : matches) {
                TextView btn = Ui.label(getContext(), glyph, 19, Ui.INK, false);
                btn.setPadding(dp(6), 0, dp(6), 0);
                btn.setBackground(new RippleDrawable(
                    ColorStateList.valueOf(0x2AFFFFFF),
                    Ui.shape(getContext(), Ui.SURFACE, 6, 0), null));
                btn.setOnClickListener(v -> actions.pickEmoji(glyph));
                attachTouchFeedback(btn, AudioManager.FX_KEYPRESS_STANDARD);
                LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, dp(26));
                lp.setMargins(0, 0, dp(3), 0);
                emojiSearchResults.addView(btn, lp);
            }
        }
        refreshCenterToolbar();
    }

    void hideEmojiSearch() {
        emojiSearchActive = false;
        refreshCenterToolbar();
    }

    void showVoice(Voice voice, int message, boolean enabled) {
        currentVoice = voice;
        status.setText(message);
        status.setTextColor(voice == Voice.IDLE ? Ui.MUTED : Ui.INK);
        cancel.setVisibility(voice == Voice.LISTENING ? VISIBLE : GONE);
        mic.setState(voice, enabled);
        refreshCenterToolbar();
    }

    private void refreshCenterToolbar() {
        boolean showVoiceStatus = currentVoice != Voice.IDLE;
        boolean showEmojiSearch = !showVoiceStatus && emojiSearchActive;
        boolean showSuggestions = !showVoiceStatus && !showEmojiSearch && !currentSuggestions.isEmpty();
        emojiSearchBar.setVisibility(showEmojiSearch ? VISIBLE : GONE);
        suggestionScroll.setVisibility(showSuggestions ? VISIBLE : GONE);
        status.setVisibility(!showEmojiSearch && !showSuggestions ? VISIBLE : GONE);
    }

    void setVoiceLevel(float level) {
        mic.setLevel(level);
    }

    private LinearLayout row(int heightDp) {
        LinearLayout row = new LinearLayout(getContext());
        row.setMotionEventSplittingEnabled(false);
        row.setGravity(Gravity.CENTER);
        keyRows.addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, dp(heightDp)));
        return row;
    }

    private LayoutParams keyLayoutParams(float weight) {
        LayoutParams params = new LayoutParams(0, LayoutParams.MATCH_PARENT, weight);
        float density = getResources().getDisplayMetrics().density;
        int hMargin = Math.max(2, Math.round(2.2f * density));
        int vMargin = Math.max(2, Math.round(2.5f * density));
        params.setMargins(hMargin, vMargin, hMargin, vMargin);
        return params;
    }

    private TextView createControlKeyView(LinearLayout row, String text, String description,
                                          int fill, int foreground, float weight) {
        boolean asciiWord = text.length() > 1 && text.codePointAt(0) < 128;
        float size = (asciiWord || text.length() > 2) ? 13f : 17.5f;
        TextView key = Ui.label(getContext(), text, Math.round(size), foreground, false);
        key.setTextSize(size);
        if (description != null && !description.equals(text)) {
            key.setContentDescription(description);
        }
        key.setSingleLine(true);
        key.setPadding(0, 0, 0, 0);
        key.setGravity(Gravity.CENTER);
        key.setBackground(new RippleDrawable(
            ColorStateList.valueOf(fill == Ui.ACTIVE ? 0x22000000 : 0x2AFFFFFF),
            Ui.shape(getContext(), fill, 7, fill == Ui.SURFACE ? Ui.EDGE : 0), null));
        key.setFocusable(true);
        key.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Button.class.getName());
            }
        });
        row.addView(key, keyLayoutParams(weight));
        return key;
    }

    private void controlKey(LinearLayout row, String text, String description,
                            int fill, int foreground, float weight, int soundEffect, Runnable press) {
        TextView key = createControlKeyView(row, text, description, fill, foreground, weight);
        bindAntiSnagTap(key, soundEffect, press);
    }

    private void spaceKey(LinearLayout row, String labelText, float weight) {
        TextView key = createControlKeyView(row, labelText,
            getContext().getString(R.string.space), Ui.SURFACE, Ui.MUTED, weight);
        key.setTextSize(12.5f);
        bindSpacebar(key);
    }

    /**
     * Supports standard single-tap space insertion on release while turning horizontal glides
     * across the spacebar into left/right cursor steps without ever inserting accidental spaces.
     */
    private void bindSpacebar(View key) {
        key.setOnClickListener(v -> actions.type(" "));
        final int dragSlopPx = dp(12);
        final int stepPx = dp(14);
        final int slopY = dp(10);
        final float[] downX = {0f};
        final float[] downY = {0f};
        final boolean[] cursorDrag = {false};
        final int[] stepsSent = {0};
        final boolean[] cancelled = {false};

        key.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (activeTouchKey != null && activeTouchKey != view) {
                        return true;
                    }
                    activeTouchKey = view;
                    downX[0] = event.getRawX();
                    downY[0] = event.getRawY();
                    cursorDrag[0] = false;
                    stepsSent[0] = 0;
                    cancelled[0] = false;
                    view.setPressed(true);
                    if (view.getBackground() != null) {
                        view.getBackground().setHotspot(event.getX(), event.getY());
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (activeTouchKey != view || cancelled[0]) {
                        return true;
                    }
                    float dx = event.getRawX() - downX[0];
                    float dy = event.getRawY() - downY[0];
                    if (!cursorDrag[0]) {
                        if (Math.abs(dx) >= dragSlopPx && Math.abs(dx) > Math.abs(dy)) {
                            cursorDrag[0] = true;
                            view.setPressed(false);
                        } else if (event.getY() < -slopY || event.getY() > view.getHeight() + slopY
                                || Math.abs(dy) > slopY) {
                            cancelled[0] = true;
                            view.setPressed(false);
                            return true;
                        }
                    }
                    if (cursorDrag[0]) {
                        int targetSteps = (int) (dx / stepPx);
                        int delta = targetSteps - stepsSent[0];
                        if (delta != 0) {
                            stepsSent[0] = targetSteps;
                            actions.moveCursor(delta);
                            triggerKeyHaptic(view, true);
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (activeTouchKey == view) {
                        activeTouchKey = null;
                    }
                    boolean fireTap = !cursorDrag[0] && !cancelled[0] && view.isPressed();
                    cursorDrag[0] = false;
                    view.setPressed(false);
                    if (fireTap) {
                        playKeyFeedback(view, AudioManager.FX_KEYPRESS_SPACEBAR, false);
                        actions.type(" ");
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (activeTouchKey == view) {
                        activeTouchKey = null;
                    }
                    cancelled[0] = true;
                    cursorDrag[0] = false;
                    view.setPressed(false);
                    return true;
                default:
                    return true;
            }
        });
    }

    private void bindAntiSnagTap(View key, int soundEffect, Runnable press) {
        key.setOnClickListener(v -> press.run());
        final int slopX = dp(8);
        final int slopY = dp(10);
        final boolean[] cancelled = {false};
        key.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (activeTouchKey != null && activeTouchKey != view) {
                        return true;
                    }
                    activeTouchKey = view;
                    cancelled[0] = false;
                    view.setPressed(true);
                    if (view.getBackground() != null) {
                        view.getBackground().setHotspot(event.getX(), event.getY());
                    }
                    playKeyFeedback(view, soundEffect, false);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (activeTouchKey != view || cancelled[0]) {
                        return true;
                    }
                    float x = event.getX();
                    float y = event.getY();
                    if (x < -slopX || x > view.getWidth() + slopX
                            || y < -slopY || y > view.getHeight() + slopY) {
                        cancelled[0] = true;
                        view.setPressed(false);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (activeTouchKey == view) {
                        activeTouchKey = null;
                    }
                    boolean fire = view.isPressed() && !cancelled[0];
                    view.setPressed(false);
                    if (fire) {
                        press.run();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    if (activeTouchKey == view) {
                        activeTouchKey = null;
                    }
                    cancelled[0] = true;
                    view.setPressed(false);
                    return true;
                default:
                    return false;
            }
        });
    }

    private void charKey(LinearLayout row, FrozenKeymap.KeySpec spec, float weight) {
        KeyCapView key = new KeyCapView(getContext(), spec.label, spec.hint);
        key.setContentDescription(spec.commit);
        key.setBackground(new RippleDrawable(
            ColorStateList.valueOf(0x2AFFFFFF),
            Ui.shape(getContext(), Ui.SURFACE, 7, Ui.EDGE), null));
        row.addView(key, keyLayoutParams(weight));

        // Accessibility click fallback (TalkBack / Switch Access)
        key.setOnClickListener(v -> actions.type(spec.commit));

        final int slopX = dp(8);
        final int slopY = dp(10);
        final boolean[] cancelled = {false};
        final boolean[] longPressed = {false};
        final int[] selectedAlt = {0};
        final float[] popupAnchorRawX = {0f};

        final Runnable triggerLongPress = () -> {
            if (activeTouchKey != key || cancelled[0] || !key.isAttachedToWindow() || !key.isPressed()) {
                return;
            }
            if (spec.alternates.length == 0) {
                return;
            }
            longPressed[0] = true;
            selectedAlt[0] = 0;
            playKeyFeedback(key, AudioManager.FX_KEYPRESS_STANDARD, true);
            showAltPopup(key, spec.alternates, 0);
        };

        key.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (activeTouchKey != null && activeTouchKey != view) {
                        return true;
                    }
                    activeTouchKey = view;
                    cancelled[0] = false;
                    longPressed[0] = false;
                    selectedAlt[0] = 0;
                    popupAnchorRawX[0] = event.getRawX();
                    view.setPressed(true);
                    if (view.getBackground() != null) {
                        view.getBackground().setHotspot(event.getX(), event.getY());
                    }
                    playKeyFeedback(view, AudioManager.FX_KEYPRESS_STANDARD, false);
                    view.removeCallbacks(triggerLongPress);
                    if (spec.alternates.length > 0) {
                        view.postDelayed(triggerLongPress, LONG_PRESS_DELAY_MS);
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (activeTouchKey != view || cancelled[0]) {
                        return true;
                    }
                    float x = event.getX();
                    float y = event.getY();
                    if (!longPressed[0]) {
                        if (x < -slopX || x > view.getWidth() + slopX
                                || y < -slopY || y > view.getHeight() + slopY) {
                            cancelled[0] = true;
                            view.removeCallbacks(triggerLongPress);
                            view.setPressed(false);
                        }
                    } else {
                        if (y < -dp(72) || y > view.getHeight() + dp(48)) {
                            cancelled[0] = true;
                            dismissAltPopup();
                            view.setPressed(false);
                        } else if (spec.alternates.length > 1) {
                            int stepPx = Math.max(dp(28), dp(38));
                            int deltaIdx = Math.round((event.getRawX() - popupAnchorRawX[0]) / stepPx);
                            int nextIdx = Math.max(0, Math.min(spec.alternates.length - 1, deltaIdx));
                            if (nextIdx != selectedAlt[0]) {
                                selectedAlt[0] = nextIdx;
                                updateAltPopupSelection(nextIdx);
                                playKeyFeedback(view, AudioManager.FX_KEYPRESS_STANDARD, true);
                            }
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    view.removeCallbacks(triggerLongPress);
                    if (activeTouchKey == view) {
                        activeTouchKey = null;
                    }
                    boolean shouldCommit = !cancelled[0] && view.isPressed();
                    boolean wasLong = longPressed[0];
                    int chosen = selectedAlt[0];
                    dismissAltPopup();
                    view.setPressed(false);
                    if (shouldCommit) {
                        String commit = (wasLong && spec.alternates.length > 0)
                            ? spec.alternates[Math.max(0, Math.min(spec.alternates.length - 1, chosen))]
                            : spec.commit;
                        actions.type(commit);
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    view.removeCallbacks(triggerLongPress);
                    if (activeTouchKey == view) {
                        activeTouchKey = null;
                    }
                    cancelled[0] = true;
                    dismissAltPopup();
                    view.setPressed(false);
                    return true;
                default:
                    return false;
            }
        });
    }

    private void showAltPopup(View anchorKey, String[] alternates, int selectedIdx) {
        dismissAltPopup();
        if (alternates == null || alternates.length == 0 || anchorKey.getWindowToken() == null) {
            return;
        }
        Context ctx = getContext();
        LinearLayout strip = new LinearLayout(ctx);
        strip.setOrientation(HORIZONTAL);
        strip.setGravity(Gravity.CENTER);
        int pad = dp(4);
        strip.setPadding(pad, pad, pad, pad);
        strip.setBackground(Ui.shape(ctx, 0xFF242424, 10, 0xFF5A5A5A));

        int cellW = dp(40);
        int cellH = dp(42);
        for (int i = 0; i < alternates.length; i++) {
            String label = FrozenKeymap.displayLabel(alternates[i]);
            boolean active = i == selectedIdx;
            TextView cell = Ui.label(ctx, label, label.length() > 3 ? 14 : 18,
                active ? Ui.DARK : Ui.INK, true);
            cell.setSingleLine(true);
            cell.setGravity(Gravity.CENTER);
            cell.setBackground(Ui.shape(ctx, active ? Ui.ACTIVE : 0xFF242424, 7, 0));
            LayoutParams lp = new LayoutParams(cellW, cellH);
            if (i > 0) {
                lp.leftMargin = dp(2);
            }
            strip.addView(cell, lp);
        }

        int popupW = pad * 2 + alternates.length * cellW + Math.max(0, alternates.length - 1) * dp(2);
        int popupH = pad * 2 + cellH;
        PopupWindow popup = new PopupWindow(strip, popupW, popupH, false);
        popup.setTouchable(false);
        popup.setFocusable(false);
        popup.setClippingEnabled(false);

        int[] loc = new int[2];
        anchorKey.getLocationInWindow(loc);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        // Align index 0 directly over anchorKey so lifting without dragging selects index 0 cleanly;
        // clamp horizontally so edge keys never clip off-screen.
        int desiredX = loc[0] + (anchorKey.getWidth() - cellW) / 2 - pad;
        int clampedX = Math.max(dp(4), Math.min(screenW - popupW - dp(4), desiredX));
        int desiredY = Math.max(dp(2), loc[1] - popupH - dp(6));

        try {
            popup.showAtLocation(this, Gravity.NO_GRAVITY, clampedX, desiredY);
            altPopup = popup;
            altPopupStrip = strip;
        } catch (RuntimeException ignored) {}
    }

    private void updateAltPopupSelection(int selectedIdx) {
        if (altPopupStrip == null) {
            return;
        }
        int count = altPopupStrip.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = altPopupStrip.getChildAt(i);
            if (child instanceof TextView) {
                TextView tv = (TextView) child;
                boolean active = i == selectedIdx;
                tv.setTextColor(active ? Ui.DARK : Ui.INK);
                tv.setBackground(Ui.shape(getContext(), active ? Ui.ACTIVE : 0xFF242424, 7, 0));
            }
        }
    }

    private void dismissAltPopup() {
        if (altPopup != null) {
            try {
                altPopup.dismiss();
            } catch (RuntimeException ignored) {}
            altPopup = null;
        }
        altPopupStrip = null;
    }

    private void backspaceKey(LinearLayout row, float weight) {
        TextView key = createControlKeyView(row, "⌫", getContext().getString(R.string.delete),
            Ui.CONTROL, Ui.INK, weight);
        attachBackspaceBehavior(key);
    }

    private void attachBackspaceBehavior(TextView key) {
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
            if (repeatTicks[0] == -1) {
                playKeyFeedback(key, AudioManager.FX_KEYPRESS_DELETE, false);
                actions.delete();
            }
            repeatTicks[0] = -1;
        });
        repeatTicks[0] = -1;

        final int slop = dp(14);
        key.setOnTouchListener((view, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (activeTouchKey != null && activeTouchKey != view) {
                        return true;
                    }
                    activeTouchKey = view;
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
                    if (activeTouchKey != view) {
                        return true;
                    }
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
                    if (activeTouchKey == view) {
                        activeTouchKey = null;
                    }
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

    private void triggerKeyHaptic(View view, boolean lightRepeat) {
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
    }

    private void playKeyFeedback(View view, int soundEffect, boolean lightRepeat) {
        triggerKeyHaptic(view, lightRepeat);

        if (audioManager != null) {
            try {
                audioManager.playSoundEffect(soundEffect, lightRepeat ? 0.28f : 0.55f);
            } catch (RuntimeException ignored) {}
        }
    }

    private int dp(int value) {
        return Ui.dp(getContext(), value);
    }

    /**
     * Lightweight single-view Frozen Keyboard key cap displaying the centered primary glyph
     * and a subtle top-right long-press hint (e.g. patsint ◌္တ, ◌္က, ◌္ဘ or paired vowel).
     */
    private static final class KeyCapView extends View {
        private final String mainText;
        private final String hintText;
        private final Paint mainPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        KeyCapView(Context context, String mainText, String hintText) {
            super(context);
            this.mainText = mainText != null ? mainText : "";
            this.hintText = hintText;
            setFocusable(true);

            boolean dottedMark = this.mainText.startsWith("◌");
            boolean multiGlyph = !dottedMark && this.mainText.length() > 2;
            float mainSp = multiGlyph ? 14f : (dottedMark ? 17.5f : 19.5f);
            mainPaint.setColor(Ui.INK);
            mainPaint.setTextAlign(Paint.Align.CENTER);
            mainPaint.setTypeface(Typeface.DEFAULT);
            mainPaint.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, mainSp, context.getResources().getDisplayMetrics()));

            hintPaint.setColor(0x9ECFCFCF);
            hintPaint.setTextAlign(Paint.Align.RIGHT);
            hintPaint.setTypeface(Typeface.DEFAULT);
            hintPaint.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 9.0f, context.getResources().getDisplayMetrics()));
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName(android.widget.Button.class.getName());
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float density = getResources().getDisplayMetrics().density;

            if (hintText != null && !hintText.isEmpty()) {
                Paint.FontMetrics hfm = hintPaint.getFontMetrics();
                float hx = w - 3.2f * density;
                float hy = 2.2f * density - hfm.ascent * 0.88f;
                canvas.drawText(hintText, hx, hy, hintPaint);
            }

            Paint.FontMetrics fm = mainPaint.getFontMetrics();
            float cy = h * 0.54f - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(mainText, w * 0.5f, cy, mainPaint);
        }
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
