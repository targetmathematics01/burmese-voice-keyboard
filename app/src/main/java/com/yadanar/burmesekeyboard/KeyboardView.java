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
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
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

    // Gboard / mboard 4-row Myanmar Unicode layout (all consonants + vowels including ီ).
    private static final String[] BURMESE_UNICODE = {
        "ဈ ဝ ဋ ုံ ော ဪ ရ ဂ ဟ ၏",
        "ဆ တ န မ အ ပ က င သ စ",
        "ေ ျ ိ ် ါ ့ ြ ု ူ း",
        "ဖ ထ ခ လ ဘ ည ာ ယ"
    };
    private static final String[] BURMESE_UNICODE_SHIFT = {
        "၁ ၂ ၃ ၄ ၅ ၆ ၇ ၈ ၉ ၀",
        "ဍ ဏ္ဍ ဣ ၎င်း ဤ ၌ ဥ ၍ ဿ ဏ",
        "ဗ ှ ီ ္ ွ ံ ဲ ဒ ဓ င်္",
        "ဇ ဌ ဃ ဠ ဎ ဉ ဦ ဧ"
    };
    // KeyMagic ZawCode 4-row layout (visual Zawgyi key positions producing canonical Unicode).
    private static final String[] BURMESE_ZAWCODE = {
        "၁ ၂ ၃ ၄ ၅ ၆ ၇ ၈ ၉ ၀",
        "ဆ တ န မ အ ပ က င သ စ",
        "ေ ျ ိ ် ါ ့ ြ ု ူ း",
        "ဖ ထ ခ လ ဘ ည ာ ယ"
    };
    private static final String[] BURMESE_ZAWCODE_SHIFT = {
        "ဍ ဏ္ဍ ဋ ၌ ဩ ဪ ရ ဂ ဝ ဟ",
        "ဣ ဤ ဥ ဦ ဧ ဿ ၍ ၎င်း ဏ ၏",
        "ဗ ှ ီ င်္ ွ ံ ဲ ဒ ဓ ါ်",
        "ဇ ဌ ဃ ဠ ဎ ဉ ဈ ္"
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
    private final TextView emojiToggle;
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
        rowHeight = landscape ? 36 : 50;
        bottomRowHeight = landscape ? 34 : 45;
        setOrientation(VERTICAL);
        setPadding(dp(2), dp(3), dp(2), dp(3));
        setBackgroundColor(Ui.PAPER);

        LinearLayout toolbar = new LinearLayout(context);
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
        emojiParams.setMargins(0, 0, dp(5), 0);
        toolbar.addView(emojiToggle, emojiParams);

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
        addView(keyRows, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        refreshCenterToolbar();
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
        emojiToggle.setBackground(Ui.shape(getContext(), Ui.CONTROL, 7, 0));
        emojiToggle.setTextColor(Ui.INK);
        keyRows.removeAllViews();
        boolean isZawcode = burmeseMode == BurmeseComposer.Mode.ZAWCODE;
        String[] rows;
        switch (layout) {
            case ENGLISH: rows = ENGLISH; break;
            case SYMBOLS: rows = SYMBOLS; break;
            default:
                rows = isZawcode
                    ? (shift ? BURMESE_ZAWCODE_SHIFT : BURMESE_ZAWCODE)
                    : (shift ? BURMESE_UNICODE_SHIFT : BURMESE_UNICODE);
        }

        for (int i = 0; i < rows.length; i++) {
            LinearLayout row = row(rowHeight);
            boolean last = i == rows.length - 1;
            if (last && layout != Layout.SYMBOLS) {
                key(row, "⇧", getContext().getString(R.string.shift), shift ? Ui.ACTIVE : Ui.CONTROL,
                    shift ? Ui.DARK : Ui.INK, 1.15f, AudioManager.FX_KEYPRESS_STANDARD,
                    actions::toggleShift);
            }
            for (String value : rows[i].split(" ")) {
                String text = layout == Layout.ENGLISH && shift ? value.toUpperCase(Locale.ROOT) : value;
                String cap = isMyanmarMark(text) ? "◌" + text : text;
                key(row, cap, text, Ui.SURFACE, Ui.INK, 1f, AudioManager.FX_KEYPRESS_STANDARD,
                    () -> actions.type(text));
            }
            if (last) {
                backspaceKey(row, 1.15f);
            }
        }

        LinearLayout bottom = row(bottomRowHeight);
        String symbols = layout == Layout.SYMBOLS ? (language == Layout.BURMESE ? "မြန်" : "ABC") : "123";
        if (language == Layout.BURMESE) {
            key(bottom, symbols, null, Ui.CONTROL, Ui.INK, 1.0f, AudioManager.FX_KEYPRESS_STANDARD,
                actions::toggleSymbols);
            key(bottom, "EN", getContext().getString(R.string.language_switch),
                Ui.CONTROL, Ui.INK, 0.9f, AudioManager.FX_KEYPRESS_STANDARD, actions::toggleLanguage);
            key(bottom, isZawcode ? "ZAW" : "UNI", getContext().getString(R.string.burmese_mode_switch),
                isZawcode ? Ui.ACTIVE : Ui.CONTROL, isZawcode ? Ui.DARK : Ui.INK,
                1.05f, AudioManager.FX_KEYPRESS_STANDARD, actions::toggleBurmeseMode);
            key(bottom, "၊", null, Ui.SURFACE, Ui.INK, 0.75f, AudioManager.FX_KEYPRESS_STANDARD,
                () -> actions.type("၊"));
            key(bottom, isZawcode ? "ZawCode" : "Unicode", getContext().getString(R.string.space),
                Ui.SURFACE, Ui.MUTED, 3.15f, AudioManager.FX_KEYPRESS_SPACEBAR,
                () -> actions.type(" "));
            key(bottom, "။", null, Ui.SURFACE, Ui.INK, 0.75f, AudioManager.FX_KEYPRESS_STANDARD,
                () -> actions.type("။"));
            key(bottom, "↵", enterLabel, Ui.ACTIVE, Ui.DARK, 1.2f, AudioManager.FX_KEYPRESS_RETURN,
                actions::enter);
        } else {
            key(bottom, symbols, null, Ui.CONTROL, Ui.INK, 1.1f, AudioManager.FX_KEYPRESS_STANDARD,
                actions::toggleSymbols);
            key(bottom, "မြန်", getContext().getString(R.string.language_switch),
                Ui.CONTROL, Ui.INK, 1.1f, AudioManager.FX_KEYPRESS_STANDARD, actions::toggleLanguage);
            key(bottom, ",", null, Ui.SURFACE, Ui.INK, 0.85f, AudioManager.FX_KEYPRESS_STANDARD,
                () -> actions.type(","));
            key(bottom, "English", getContext().getString(R.string.space), Ui.SURFACE, Ui.MUTED, 3.7f,
                AudioManager.FX_KEYPRESS_SPACEBAR, () -> actions.type(" "));
            key(bottom, ".", null, Ui.SURFACE, Ui.INK, 0.85f, AudioManager.FX_KEYPRESS_STANDARD,
                () -> actions.type("."));
            key(bottom, "↵", enterLabel, Ui.ACTIVE, Ui.DARK, 1.2f, AudioManager.FX_KEYPRESS_RETURN,
                actions::enter);
        }
    }

    void renderEmoji(EmojiCatalog catalog, int selectedCat, Layout language) {
        emojiToggle.setBackground(Ui.shape(getContext(), Ui.ACTIVE, 7, 0));
        emojiToggle.setTextColor(Ui.DARK);
        keyRows.removeAllViews();

        int totalHeightPx = dp(rowHeight * 4 + bottomRowHeight);
        int headerH = dp(32);
        int footerH = dp(bottomRowHeight);
        int gridH = Math.max(dp(64), totalHeightPx - headerH - footerH);

        LinearLayout tabRow = new LinearLayout(getContext());
        tabRow.setGravity(Gravity.CENTER_VERTICAL);
        keyRows.addView(tabRow, new LayoutParams(LayoutParams.MATCH_PARENT, headerH));

        TextView searchBtn = Ui.label(getContext(), "🔍", 14, Ui.INK, false);
        searchBtn.setContentDescription(getContext().getString(R.string.emoji_search));
        Ui.action(searchBtn, Ui.CONTROL, 6, 0, actions::startEmojiSearch);
        attachTouchFeedback(searchBtn, AudioManager.FX_KEYPRESS_STANDARD);
        LayoutParams sbParams = new LayoutParams(dp(34), dp(26));
        sbParams.setMargins(dp(2), 0, dp(4), 0);
        tabRow.addView(searchBtn, sbParams);

        HorizontalScrollView catScroll = new HorizontalScrollView(getContext());
        catScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout catStrip = new LinearLayout(getContext());
        catStrip.setOrientation(HORIZONTAL);
        catStrip.setGravity(Gravity.CENTER_VERTICAL);
        catScroll.addView(catStrip, new FrameLayout.LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT));
        tabRow.addView(catScroll, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1));

        addCatTab(catStrip, "🕒", -1, selectedCat == -1);
        List<EmojiCatalog.Category> cats = catalog != null ? catalog.categories() : Collections.emptyList();
        for (int i = 0; i < cats.size(); i++) {
            addCatTab(catStrip, cats.get(i).icon, i, selectedCat == i);
        }

        ScrollView scroll = new ScrollView(getContext());
        scroll.setVerticalScrollBarEnabled(true);
        LinearLayout grid = new LinearLayout(getContext());
        grid.setOrientation(VERTICAL);
        grid.setPadding(dp(2), dp(2), dp(2), dp(2));
        scroll.addView(grid, new FrameLayout.LayoutParams(
            LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        keyRows.addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, gridH));

        String catTitle = "Recents";
        List<String> glyphs;
        if (catalog == null) {
            glyphs = Collections.emptyList();
        } else if (selectedCat < 0 || selectedCat >= cats.size()) {
            glyphs = catalog.recents();
        } else {
            EmojiCatalog.Category cat = cats.get(selectedCat);
            catTitle = cat.title;
            glyphs = new java.util.ArrayList<>(cat.items.size());
            for (EmojiCatalog.Item item : cat.items) {
                glyphs.add(item.glyph);
            }
        }

        final int cols = 7;
        for (int i = 0; i < glyphs.size(); i += cols) {
            LinearLayout gRow = new LinearLayout(getContext());
            gRow.setOrientation(HORIZONTAL);
            gRow.setGravity(Gravity.CENTER_VERTICAL);
            grid.addView(gRow, new LayoutParams(LayoutParams.MATCH_PARENT, dp(38)));
            for (int c = 0; c < cols; c++) {
                int idx = i + c;
                if (idx < glyphs.size()) {
                    String glyph = glyphs.get(idx);
                    TextView cell = Ui.label(getContext(), glyph, 22, Ui.INK, false);
                    cell.setBackground(new RippleDrawable(
                        ColorStateList.valueOf(0x2AFFFFFF),
                        Ui.shape(getContext(), Ui.PAPER, 6, 0), null));
                    cell.setOnClickListener(v -> actions.pickEmoji(glyph));
                    attachTouchFeedback(cell, AudioManager.FX_KEYPRESS_STANDARD);
                    gRow.addView(cell, new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
                } else {
                    gRow.addView(new View(getContext()), new LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
                }
            }
        }

        LinearLayout bottom = row(bottomRowHeight);
        String backLabel = language == Layout.BURMESE ? "မြန်" : "ABC";
        key(bottom, backLabel, null, Ui.CONTROL, Ui.INK, 1.3f, AudioManager.FX_KEYPRESS_STANDARD,
            actions::toggleEmoji);
        TextView titleView = Ui.label(getContext(), catTitle, 11, Ui.MUTED, false);
        titleView.setGravity(Gravity.CENTER);
        bottom.addView(titleView, new LayoutParams(0, LayoutParams.MATCH_PARENT, 3.2f));
        backspaceKey(bottom, 1.3f);
    }

    private void addCatTab(LinearLayout strip, String icon, int index, boolean selected) {
        TextView tab = Ui.label(getContext(), icon, 15, selected ? Ui.DARK : Ui.INK, false);
        tab.setBackground(new RippleDrawable(
            ColorStateList.valueOf(0x2AFFFFFF),
            Ui.shape(getContext(), selected ? Ui.ACTIVE : Ui.PAPER, 6, 0), null));
        tab.setOnClickListener(v -> actions.selectEmojiCategory(index));
        attachTouchFeedback(tab, AudioManager.FX_KEYPRESS_STANDARD);
        LayoutParams lp = new LayoutParams(dp(34), dp(26));
        lp.setMargins(dp(1), 0, dp(1), 0);
        strip.addView(tab, lp);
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
        row.setGravity(Gravity.CENTER);
        keyRows.addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, dp(heightDp)));
        return row;
    }

    private TextView createKeyView(LinearLayout row, String text, String description,
                                   int fill, int foreground, float weight) {
        boolean asciiWord = text.length() > 1 && text.codePointAt(0) < 128;
        float size = (asciiWord || text.length() > 2) ? 13.5f : 19f;
        if (isMyanmarMark(text.substring(text.startsWith("◌") ? 1 : 0))) {
            size = 17f;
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
            Ui.shape(getContext(), fill, 7, fill == Ui.SURFACE ? Ui.EDGE : 0), null));
        key.setFocusable(true);
        key.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(android.widget.Button.class.getName());
            }
        });
        LayoutParams params = new LayoutParams(0, LayoutParams.MATCH_PARENT, weight);
        int hMargin = Math.max(1, Math.round(1.5f * getResources().getDisplayMetrics().density));
        int vMargin = Math.max(2, Math.round(2.0f * getResources().getDisplayMetrics().density));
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
