package com.yadanar.burmesekeyboard;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.SurroundingText;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class BurmeseKeyboardService extends InputMethodService
        implements KeyboardView.Actions {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable clearMessage = () -> {
        message = 0;
        renderVoice();
    };
    private static final String PREFS = "burmese_keyboard";
    private static final String KEY_BURMESE_KEYMAP = "frozen_keymap_v2";

    private KeyboardView keyboard;
    private OfflineVoice voice;
    private volatile EmojiCatalog emojiCatalog;
    private OfflineVoice.Session session;
    private KeyboardView.Voice voiceState = KeyboardView.Voice.IDLE;
    private KeyboardView.Layout language = KeyboardView.Layout.BURMESE;
    private KeyboardView.Layout normalLanguage = KeyboardView.Layout.BURMESE;
    private BurmeseComposer.Mode burmeseMode = BurmeseComposer.Mode.UNICODE;
    private boolean symbols;
    private boolean shift;
    private boolean emojiMode;
    private int emojiCategory = -1;
    private boolean emojiSearchMode;
    private final StringBuilder emojiSearchQuery = new StringBuilder();
    private boolean password;
    private boolean inputVisible;
    private int message;
    private int processingMessage;
    private long ignoreSelectionUntil;
    private boolean sessionCommittedSegment;
    private boolean voiceComposing;
    private String composingPrebaseGuard = "";
    private boolean composingPrebaseActive;
    private long composingSetAtMs;

    @Override
    public void onCreate() {
        super.onCreate();
        String savedKeymap = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getString(KEY_BURMESE_KEYMAP, "unicode");
        burmeseMode = "zawcode".equals(savedKeymap)
            ? BurmeseComposer.Mode.ZAWCODE : BurmeseComposer.Mode.UNICODE;
        voice = new OfflineVoice(this);
        voice.registerNetworkListener(this::renderVoice);
        new Thread(() -> {
            voice.getPolisher();
            try {
                emojiCatalog = new EmojiCatalog(this);
                if (emojiMode || emojiSearchMode) {
                    main.post(() -> {
                        renderKeys();
                        refreshSuggestions();
                    });
                }
            } catch (IOException ignored) {}
        }, "DictationAssetsInit").start();
    }

    @Override
    public View onCreateInputView() {
        keyboard = new KeyboardView(this, this);
        renderKeys();
        renderVoice();
        return keyboard;
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public void onStartInput(EditorInfo info, boolean restarting) {
        super.onStartInput(info, restarting);
        cancelVoice();
        composingPrebaseGuard = "";
        composingPrebaseActive = false;
        composingSetAtMs = 0L;
        password = isPassword(info);
        language = password ? KeyboardView.Layout.ENGLISH : normalLanguage;
        symbols = !password && info != null
            && ((info.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER
            || (info.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_PHONE);
        shift = false;
        emojiMode = false;
        emojiSearchMode = false;
        emojiSearchQuery.setLength(0);
        renderKeys();
        renderVoice();
        refreshSuggestions();
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        inputVisible = true;
        if (!password) {
            voice.warmUp();
        }
        renderVoice();
        refreshSuggestions();
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        inputVisible = false;
        clearPrebaseComposing(getCurrentInputConnection());
        cancelVoice();
        super.onFinishInputView(finishingInput);
    }

    @Override
    public void onFinishInput() {
        inputVisible = false;
        composingPrebaseGuard = "";
        composingPrebaseActive = false;
        composingSetAtMs = 0L;
        cancelVoice();
        super.onFinishInput();
    }

    @Override
    public void onWindowHidden() {
        inputVisible = false;
        clearPrebaseComposing(getCurrentInputConnection());
        cancelVoice();
        super.onWindowHidden();
    }

    @Override
    public void onDestroy() {
        cancelVoice();
        voice.close();
        super.onDestroy();
    }

    @Override
    public void onUpdateSelection(int oldStart, int oldEnd, int newStart, int newEnd,
                                  int candidatesStart, int candidatesEnd) {
        super.onUpdateSelection(oldStart, oldEnd, newStart, newEnd, candidatesStart, candidatesEnd);
        if (!composingPrebaseGuard.isEmpty()) {
            boolean insideOwnComposing = candidatesStart >= 0 && candidatesEnd > candidatesStart
                && newStart == newEnd && newStart == candidatesEnd;
            if (newStart != newEnd
                    || (!insideOwnComposing && SystemClock.uptimeMillis() > ignoreSelectionUntil)) {
                clearPrebaseComposing(getCurrentInputConnection(), false);
            }
        }
        if (session != null && oldStart >= 0
                && SystemClock.uptimeMillis() > ignoreSelectionUntil
                && !(voiceComposing && candidatesStart >= 0 && candidatesEnd >= candidatesStart)
                && (oldStart != newStart || oldEnd != newEnd)) {
            cancelVoice();
        }
        refreshSuggestions();
    }

    @Override
    public void type(String text) {
        cancelVoice();
        if (emojiSearchMode) {
            if (!" ".equals(text) || emojiSearchQuery.length() > 0) {
                if (language == KeyboardView.Layout.BURMESE && !symbols && !" ".equals(text)) {
                    BurmeseComposer.Edit edit = BurmeseComposer.applyTap(
                        burmeseMode, emojiSearchQuery.toString(), text);
                    if (edit.deleteChars > 0) {
                        emojiSearchQuery.setLength(
                            Math.max(0, emojiSearchQuery.length() - edit.deleteChars));
                    }
                    emojiSearchQuery.append(edit.commitText);
                } else {
                    emojiSearchQuery.append(text);
                }
                refreshSuggestions();
            }
            clearOneShotShift(text);
            return;
        }
        InputConnection editor = getCurrentInputConnection();
        if (editor == null) {
            return;
        }
        ignoreSelectionUntil = SystemClock.uptimeMillis() + 250;
        boolean composeBurmese = language == KeyboardView.Layout.BURMESE && !symbols
            && !" ".equals(text) && !"၊".equals(text) && !"။".equals(text);
        if (composeBurmese) {
            long now = SystemClock.uptimeMillis();
            CharSequence rawBefore = editor.getTextBeforeCursor(24, 0);
            String rawStr = rawBefore != null ? rawBefore.toString() : "";
            String prevGuard = composingPrebaseGuard;
            String prevDisplay = BurmeseComposer.toDisplayGuard(prevGuard);
            boolean withinComposeGrace = composingSetAtMs > 0L && (now - composingSetAtMs) <= 250L;
            boolean hasActiveComposing = !prevGuard.isEmpty() && composingPrebaseActive
                && (rawStr.endsWith(prevDisplay) || withinComposeGrace);
            boolean keepUnshownPending = !prevGuard.isEmpty() && !composingPrebaseActive;
            if (!prevGuard.isEmpty() && !hasActiveComposing && !keepUnshownPending) {
                composingPrebaseGuard = "";
                composingPrebaseActive = false;
                composingSetAtMs = 0L;
                prevGuard = "";
            }

            String committedContext = (hasActiveComposing && rawStr.endsWith(prevDisplay))
                ? rawStr.substring(0, rawStr.length() - prevDisplay.length())
                : rawStr;
            String committedTail = BurmeseComposer.extractEditableTail(committedContext);
            String effectiveTail = committedTail + prevGuard;
            String updated = BurmeseComposer.compose(burmeseMode, effectiveTail, text);

            int newGuardLen = BurmeseComposer.trailingGuardLength(updated);
            String updatedCommitted = updated.substring(0, updated.length() - newGuardLen);
            String newGuard = updated.substring(updated.length() - newGuardLen);

            int common = BurmeseComposer.commonPrefixLength(committedTail, updatedCommitted);
            int deleteCommitted = committedTail.length() - common;
            String commitDelta = updatedCommitted.substring(common);

            applyBurmeseCompositionEdit(
                editor, hasActiveComposing, deleteCommitted, commitDelta, newGuard);
        } else {
            if (!composingPrebaseGuard.isEmpty()) {
                clearPrebaseComposing(editor, true);
            }
            CharSequence rawBefore = editor.getTextBeforeCursor(6, 0);
            int dangling = BurmeseComposer.trailingDanglingGuardLength(
                rawBefore != null ? rawBefore.toString() : "");
            if (dangling > 0) {
                editor.beginBatchEdit();
                editor.deleteSurroundingText(dangling, 0);
                editor.commitText(text, 1);
                editor.endBatchEdit();
            } else {
                editor.commitText(text, 1);
            }
        }
        clearOneShotShift(text);
        refreshSuggestions();
    }

    @Override
    public void moveCursor(int steps) {
        if (steps == 0 || emojiSearchMode) {
            return;
        }
        InputConnection editor = getCurrentInputConnection();
        if (editor == null) {
            return;
        }
        if (session != null || voiceComposing || voiceState != KeyboardView.Voice.IDLE) {
            cancelVoice();
        }
        if (!composingPrebaseGuard.isEmpty()) {
            boolean hadComposing = composingPrebaseActive;
            composingPrebaseGuard = "";
            composingPrebaseActive = false;
            composingSetAtMs = 0L;
            if (hadComposing) {
                ignoreSelectionUntil = SystemClock.uptimeMillis() + 250;
                editor.beginBatchEdit();
                editor.setComposingText("", 1);
                editor.finishComposingText();
                editor.endBatchEdit();
            }
        }
        int count = Math.min(32, Math.abs(steps));
        int keyCode = steps > 0 ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT;
        ignoreSelectionUntil = SystemClock.uptimeMillis() + 250;
        for (int i = 0; i < count; i++) {
            sendDownUpKeyEvents(keyCode);
        }
        refreshSuggestions();
    }

    private void applyBurmeseCompositionEdit(InputConnection editor, boolean hadActiveComposing,
                                             int deleteCommitted, String commitDelta,
                                             String newGuard) {
        String displayNewGuard = BurmeseComposer.toDisplayGuard(newGuard);
        if (newGuard.isEmpty()) {
            composingPrebaseGuard = "";
            composingPrebaseActive = false;
            composingSetAtMs = 0L;
            if (deleteCommitted == 0) {
                if (hadActiveComposing || !commitDelta.isEmpty()) {
                    editor.commitText(commitDelta, 1);
                }
            } else {
                editor.beginBatchEdit();
                if (hadActiveComposing) {
                    editor.setComposingText("", 1);
                    editor.finishComposingText();
                }
                editor.deleteSurroundingText(deleteCommitted, 0);
                if (!commitDelta.isEmpty()) {
                    editor.commitText(commitDelta, 1);
                }
                editor.endBatchEdit();
            }
            return;
        }

        if (hadActiveComposing && deleteCommitted == 0 && commitDelta.isEmpty()) {
            composingPrebaseGuard = newGuard;
            composingPrebaseActive = editor.setComposingText(displayNewGuard, 1);
            composingSetAtMs = composingPrebaseActive ? SystemClock.uptimeMillis() : 0L;
            return;
        }

        editor.beginBatchEdit();
        if (hadActiveComposing) {
            editor.setComposingText("", 1);
            editor.finishComposingText();
        }
        if (deleteCommitted > 0) {
            editor.deleteSurroundingText(deleteCommitted, 0);
        }
        if (!commitDelta.isEmpty()) {
            editor.commitText(commitDelta, 1);
        }
        boolean accepted = editor.setComposingText(displayNewGuard, 1);
        composingPrebaseGuard = newGuard;
        composingPrebaseActive = accepted;
        composingSetAtMs = accepted ? SystemClock.uptimeMillis() : 0L;
        editor.endBatchEdit();
    }

    private void clearPrebaseComposing(InputConnection editor) {
        clearPrebaseComposing(editor, true);
    }

    private void clearPrebaseComposing(InputConnection editor, boolean allowRecentClear) {
        if (composingPrebaseGuard.isEmpty()) {
            return;
        }
        String displayGuard = BurmeseComposer.toDisplayGuard(composingPrebaseGuard);
        boolean wasActive = composingPrebaseActive;
        boolean recent = composingSetAtMs > 0L && (SystemClock.uptimeMillis() - composingSetAtMs) <= 250L;
        composingPrebaseGuard = "";
        composingPrebaseActive = false;
        composingSetAtMs = 0L;
        if (editor != null && wasActive) {
            ignoreSelectionUntil = SystemClock.uptimeMillis() + 250;
            CharSequence before = editor.getTextBeforeCursor(displayGuard.length() + 2, 0);
            if ((before != null && before.toString().endsWith(displayGuard))
                    || (allowRecentClear && recent)) {
                editor.setComposingText("", 1);
                editor.finishComposingText();
            } else {
                editor.finishComposingText();
            }
        }
    }

    private void clearOneShotShift(String text) {
        boolean keepDigitShift = language == KeyboardView.Layout.BURMESE && !text.isEmpty()
            && text.charAt(0) >= '\u1040' && text.charAt(0) <= '\u1049';
        if (shift && !symbols && !" ".equals(text) && !keepDigitShift) {
            shift = false;
            renderKeys();
        }
    }

    @Override
    public void delete() {
        cancelVoice();
        if (emojiSearchMode) {
            int len = emojiSearchQuery.length();
            if (len > 0) {
                int before = Character.codePointBefore(emojiSearchQuery, len);
                emojiSearchQuery.setLength(len - Character.charCount(before));
                refreshSuggestions();
            } else {
                stopEmojiSearch();
            }
            return;
        }
        InputConnection editor = getCurrentInputConnection();
        if (editor == null) {
            return;
        }
        ignoreSelectionUntil = SystemClock.uptimeMillis() + 250;
        if (!composingPrebaseGuard.isEmpty()) {
            clearPrebaseComposing(editor);
            refreshSuggestions();
            return;
        }
        CharSequence selected = editor.getSelectedText(0);
        if (selected != null && selected.length() != 0) {
            editor.commitText("", 1);
        } else {
            CharSequence before = editor.getTextBeforeCursor(4, 0);
            int units = BurmeseComposer.backspaceUnitCount(before != null ? before.toString() : "");
            if (units > 1) {
                editor.deleteSurroundingText(units, 0);
            } else if (!editor.deleteSurroundingTextInCodePoints(1, 0)) {
                editor.deleteSurroundingText(1, 0);
            }
        }
        refreshSuggestions();
    }

    @Override
    public void enter() {
        cancelVoice();
        clearPrebaseComposing(getCurrentInputConnection());
        if (emojiSearchMode) {
            EmojiCatalog cat = emojiCatalog;
            if (cat != null) {
                List<String> hits = cat.search(emojiSearchQuery.toString(), 1);
                if (!hits.isEmpty()) {
                    pickEmoji(hits.get(0));
                    return;
                }
            }
            stopEmojiSearch();
            return;
        }
        if (!sendDefaultEditorAction(true)) {
            sendKeyChar('\n');
        }
    }

    @Override
    public void toggleShift() {
        shift = !shift;
        renderKeys();
    }

    @Override
    public void toggleLanguage() {
        clearPrebaseComposing(getCurrentInputConnection());
        language = language == KeyboardView.Layout.BURMESE
            ? KeyboardView.Layout.ENGLISH : KeyboardView.Layout.BURMESE;
        if (!password) {
            normalLanguage = language;
        }
        shift = false;
        symbols = false;
        emojiMode = false;
        renderKeys();
        renderVoice();
        refreshSuggestions();
    }

    @Override
    public void toggleBurmeseMode() {
        clearPrebaseComposing(getCurrentInputConnection());
        burmeseMode = burmeseMode == BurmeseComposer.Mode.UNICODE
            ? BurmeseComposer.Mode.ZAWCODE : BurmeseComposer.Mode.UNICODE;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
            .putString(KEY_BURMESE_KEYMAP,
                burmeseMode == BurmeseComposer.Mode.ZAWCODE ? "zawcode" : "unicode")
            .apply();
        language = KeyboardView.Layout.BURMESE;
        if (!password) {
            normalLanguage = KeyboardView.Layout.BURMESE;
        }
        shift = false;
        symbols = false;
        emojiMode = false;
        renderKeys();
        renderVoice();
        refreshSuggestions();
    }

    @Override
    public void toggleSymbols() {
        clearPrebaseComposing(getCurrentInputConnection());
        symbols = !symbols;
        shift = false;
        emojiMode = false;
        renderKeys();
        refreshSuggestions();
    }

    @Override
    public void toggleEmoji() {
        cancelVoice();
        clearPrebaseComposing(getCurrentInputConnection());
        if (emojiSearchMode) {
            stopEmojiSearch();
            return;
        }
        emojiMode = !emojiMode;
        if (emojiMode) {
            symbols = false;
        }
        renderKeys();
        refreshSuggestions();
    }

    @Override
    public void startEmojiSearch() {
        emojiMode = false;
        emojiSearchMode = true;
        emojiSearchQuery.setLength(0);
        renderKeys();
        refreshSuggestions();
    }

    @Override
    public void stopEmojiSearch() {
        emojiSearchMode = false;
        emojiSearchQuery.setLength(0);
        if (keyboard != null) {
            keyboard.hideEmojiSearch();
        }
        renderKeys();
        refreshSuggestions();
    }

    @Override
    public void selectEmojiCategory(int categoryIndex) {
        emojiCategory = categoryIndex;
        renderKeys();
    }

    @Override
    public void pickEmoji(String glyph) {
        cancelVoice();
        clearPrebaseComposing(getCurrentInputConnection());
        EmojiCatalog cat = emojiCatalog;
        if (cat != null) {
            cat.recordUsed(glyph);
        }
        InputConnection editor = getCurrentInputConnection();
        if (editor != null) {
            ignoreSelectionUntil = SystemClock.uptimeMillis() + 250;
            editor.commitText(glyph, 1);
        }
        if (emojiSearchMode) {
            stopEmojiSearch();
        } else if (emojiMode && emojiCategory < 0) {
            renderKeys();
        }
    }

    @Override
    public void pickSuggestion(KeyboardView.Suggestion item) {
        cancelVoice();
        clearPrebaseComposing(getCurrentInputConnection());
        InputConnection editor = getCurrentInputConnection();
        if (editor == null) {
            return;
        }
        ignoreSelectionUntil = SystemClock.uptimeMillis() + 250;
        if (item.replaceChars > 0) {
            editor.deleteSurroundingText(item.replaceChars, 0);
        }
        editor.commitText(item.appendSpace ? item.word + " " : item.word, 1);
        refreshSuggestions();
    }

    @Override
    public void pickKeyboard() {
        cancelVoice();
        getSystemService(InputMethodManager.class).showInputMethodPicker();
    }

    @Override
    public void microphone() {
        clearPrebaseComposing(getCurrentInputConnection());
        if (password) {
            showMessage(R.string.voice_password);
            return;
        }
        if (emojiSearchMode) {
            stopEmojiSearch();
        }
        if (emojiMode) {
            emojiMode = false;
            renderKeys();
        }
        if (voiceState == KeyboardView.Voice.LISTENING) {
            session.stop();
            voiceState = KeyboardView.Voice.PROCESSING;
            renderVoice();
            return;
        }
        if (voiceState == KeyboardView.Voice.PROCESSING) {
            cancelVoice();
            return;
        }
        InputConnection target = getCurrentInputConnection();
        if (!inputVisible || target == null) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            startActivity(new Intent(this, SetupActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(SetupActivity.REQUEST_MIC, true));
            return;
        }

        main.removeCallbacks(clearMessage);
        message = 0;
        processingMessage = 0;
        sessionCommittedSegment = false;
        voiceState = KeyboardView.Voice.LISTENING;
        DictationContext context = readDictationContext(target)
            .withBurmeseKeyboard(language == KeyboardView.Layout.BURMESE);
        session = voice.start(context, new OfflineVoice.Listener() {
            @Override
            public void onLevel(float level) {
                if (keyboard != null && voiceState == KeyboardView.Voice.LISTENING) {
                    keyboard.setVoiceLevel(level);
                }
            }

            @Override
            public void onPartialText(String text) {
                InputConnection editor = getCurrentInputConnection();
                if (session == null || voiceState == KeyboardView.Voice.IDLE
                        || !inputVisible || editor == null || password
                        || text == null || text.isEmpty()) {
                    return;
                }
                ignoreSelectionUntil = SystemClock.uptimeMillis() + 700;
                String shown;
                if (!voiceComposing) {
                    shown = formatSegmentForEditor(editor, text, sessionCommittedSegment);
                    composingHasLeadingSpace = shown.length() > text.length();
                } else {
                    // Keep the leading space chosen when composing started.
                    shown = composingHasLeadingSpace ? " " + text : text;
                }
                if (editor.setComposingText(shown, 1)) {
                    voiceComposing = true;
                }
            }

            @Override
            public void onSegmentText(String text) {
                InputConnection editor = getCurrentInputConnection();
                if (inputVisible && editor != null && !password) {
                    ignoreSelectionUntil = SystemClock.uptimeMillis() + 700;
                    editor.beginBatchEdit();
                    clearVoiceComposing(editor);
                    String toCommit = formatSegmentForEditor(editor, text, sessionCommittedSegment);
                    boolean ok = editor.commitText(toCommit, 1);
                    editor.endBatchEdit();
                    if (ok) {
                        sessionCommittedSegment = true;
                    } else {
                        showMessage(R.string.voice_failed);
                    }
                }
            }

            @Override
            public void onProcessing(int engineMessage) {
                if (session != null) {
                    processingMessage = engineMessage;
                    voiceState = KeyboardView.Voice.PROCESSING;
                    renderVoice();
                }
            }

            @Override
            public void onFinished(boolean producedText) {
                clearVoiceComposing(getCurrentInputConnection());
                session = null;
                processingMessage = 0;
                voiceState = KeyboardView.Voice.IDLE;
                renderVoice();
            }

            @Override
            public void onError(int error) {
                clearVoiceComposing(getCurrentInputConnection());
                session = null;
                processingMessage = 0;
                voiceState = KeyboardView.Voice.IDLE;
                showMessage(error);
            }
        });
        renderVoice();
    }

    private boolean composingHasLeadingSpace;

    /** Removes any underlined live voice preview so final text can be committed in its place. */
    private void clearVoiceComposing(InputConnection editor) {
        if (!voiceComposing) {
            return;
        }
        voiceComposing = false;
        composingHasLeadingSpace = false;
        if (editor != null) {
            ignoreSelectionUntil = SystemClock.uptimeMillis() + 700;
            editor.setComposingText("", 1);
            editor.finishComposingText();
        }
    }

    private static String formatSegmentForEditor(InputConnection editor, String text,
                                                 boolean afterPreviousSegment) {
        if (text.isEmpty()) {
            return text;
        }
        try {
            CharSequence before = editor.getTextBeforeCursor(2, 0);
            if (before != null && before.length() > 0) {
                char prev = before.charAt(before.length() - 1);
                char first = text.charAt(0);
                boolean openingBefore = Character.isWhitespace(prev)
                    || prev == '(' || prev == '[' || prev == '{' || prev == '"' || prev == '\''
                    || prev == '“' || prev == '‘' || prev == '-' || prev == '/' || prev == '@' || prev == '#';
                boolean closingFirst = first == '။' || first == '၊' || first == '.' || first == ','
                    || first == '?' || first == '!' || first == ')' || first == ']' || first == '}'
                    || first == ';' || first == ':' || Character.isWhitespace(first);
                if (!openingBefore && !closingFirst) {
                    return " " + text;
                }
            }
        } catch (RuntimeException ignored) {}
        return text;
    }

    private static boolean isBurmeseLetter(char c) {
        return NaraSyllables.isBurmeseScript(c) && c != '။' && c != '၊';
    }

    private DictationContext readDictationContext(InputConnection editor) {
        EditorInfo info = getCurrentInputEditorInfo();
        if (info == null || info.inputType == InputType.TYPE_NULL
                || (info.imeOptions & EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) {
            return DictationContext.EMPTY;
        }
        try {
            int beforeLimit = DictationContext.CONTEXT_BEFORE_CHARS;
            int afterLimit = DictationContext.CONTEXT_AFTER_CHARS;
            if (Build.VERSION.SDK_INT >= 31) {
                SurroundingText state = editor.getSurroundingText(beforeLimit, afterLimit, 0);
                if (state != null) {
                    CharSequence text = state.getText();
                    int start = Math.min(state.getSelectionStart(), state.getSelectionEnd());
                    int end = Math.max(state.getSelectionStart(), state.getSelectionEnd());
                    if (start >= 0 && end <= text.length()) {
                        return new DictationContext(
                            text.subSequence(Math.max(0, start - beforeLimit), start),
                            text.subSequence(end, Math.min(text.length(), end + afterLimit)));
                    }
                    return DictationContext.EMPTY;
                }
            }
            return new DictationContext(editor.getTextBeforeCursor(beforeLimit, 0),
                                        editor.getTextAfterCursor(afterLimit, 0));
        } catch (RuntimeException error) {
            return DictationContext.EMPTY;
        }
    }

    @Override
    public void cancelVoice() {
        main.removeCallbacks(clearMessage);
        message = 0;
        processingMessage = 0;
        if (session != null) {
            session.cancel();
            session = null;
        }
        clearVoiceComposing(getCurrentInputConnection());
        voiceState = KeyboardView.Voice.IDLE;
        renderVoice();
    }

    private void showMessage(int error) {
        main.removeCallbacks(clearMessage);
        message = error;
        renderVoice();
        main.postDelayed(clearMessage, 3200);
    }

    private void renderKeys() {
        if (keyboard == null) {
            return;
        }
        if (emojiMode) {
            keyboard.renderEmoji(emojiCatalog, emojiCategory, language);
            return;
        }
        keyboard.renderKeys(symbols ? KeyboardView.Layout.SYMBOLS : language,
                            language, burmeseMode, shift, editorActionLabel());
    }

    private void refreshSuggestions() {
        if (keyboard == null) {
            return;
        }
        if (emojiSearchMode) {
            EmojiCatalog cat = emojiCatalog;
            String q = emojiSearchQuery.toString();
            List<String> hits = cat != null ? cat.search(q, 24) : Collections.emptyList();
            keyboard.showEmojiSearch(q, hits);
            return;
        }
        if (password || emojiMode || voiceState != KeyboardView.Voice.IDLE
                || !composingPrebaseGuard.isEmpty()) {
            keyboard.setSuggestions(Collections.emptyList());
            return;
        }
        VoicePolisher p = voice != null ? voice.getPolisher() : null;
        InputConnection editor = getCurrentInputConnection();
        if (p == null || editor == null) {
            keyboard.setSuggestions(Collections.emptyList());
            return;
        }
        CharSequence rawBefore = editor.getTextBeforeCursor(40, 0);
        String before = rawBefore != null ? rawBefore.toString() : "";
        if (before.isEmpty()) {
            keyboard.setSuggestions(Collections.emptyList());
            return;
        }
        List<KeyboardView.Suggestion> list = new ArrayList<>(4);
        int end = before.length();
        char last = before.charAt(end - 1);

        if (NaraSyllables.isAsciiLetter(last)) {
            int start = end;
            while (start > 0 && NaraSyllables.isAsciiLetter(before.charAt(start - 1))) {
                start--;
            }
            String prefix = before.substring(start, end);
            if (prefix.length() >= 2) {
                for (String w : p.english.suggestPrefix(prefix, 4)) {
                    list.add(new KeyboardView.Suggestion(w, prefix.length(), true));
                }
            }
        } else if (last == ' ' && p.burmese != null) {
            String trimmed = before.trim();
            if (!trimmed.isEmpty() && NaraSyllables.isAsciiLetter(trimmed.charAt(trimmed.length() - 1))) {
                String[] parts = trimmed.split("\\s+");
                String prev1 = parts.length >= 1 ? parts[parts.length - 1].toLowerCase(Locale.ROOT) : null;
                String prev2 = parts.length >= 2
                    ? (parts[parts.length - 2] + " " + parts[parts.length - 1]).toLowerCase(Locale.ROOT)
                    : null;
                for (String w : p.burmese.suggestEnglishNext(prev2, prev1, 4)) {
                    list.add(new KeyboardView.Suggestion(w, 0, true));
                }
            }
        } else if (NaraSyllables.isBurmeseScript(last) && p.burmese != null) {
            int start = end;
            while (start > 0 && NaraSyllables.isBurmeseScript(before.charAt(start - 1)) && end - start < 10) {
                start--;
            }
            String span = before.substring(start, end);
            for (int prefLen = Math.min(5, span.length()); prefLen >= 2 && list.isEmpty(); prefLen--) {
                String pref = span.substring(span.length() - prefLen);
                for (String w : p.burmese.suggestPrefix(pref, 4)) {
                    if (!w.equals(pref)) {
                        list.add(new KeyboardView.Suggestion(w, prefLen, false));
                    }
                }
            }
        }
        keyboard.setSuggestions(list);
    }

    private void renderVoice() {
        if (keyboard == null) {
            return;
        }

        int label;
        OfflineVoice.EngineMode mode = voice != null
            ? voice.activeEngineHint() : OfflineVoice.EngineMode.NARA_OFFLINE;
        switch (voiceState) {
            case LISTENING:
                label = mode == OfflineVoice.EngineMode.GEMINI_ONLINE ? R.string.voice_listening_gemini
                    : mode == OfflineVoice.EngineMode.GOOGLE_ONLINE ? R.string.voice_listening_google
                    : mode == OfflineVoice.EngineMode.RAJ_OFFLINE ? R.string.voice_listening_raj
                    : R.string.voice_listening_nara;
                break;
            case PROCESSING:
                label = processingMessage != 0 ? processingMessage : R.string.voice_processing;
                break;
            default:
                label = message != 0 ? message
                    : password ? R.string.voice_password
                    : idleEngineStatusLabel(language, burmeseMode, mode);
        }
        keyboard.showVoice(voiceState, label, !password);
    }

    private static int idleEngineStatusLabel(KeyboardView.Layout lang, BurmeseComposer.Mode keymap,
                                             OfflineVoice.EngineMode mode) {
        if (lang != KeyboardView.Layout.BURMESE) {
            return mode == OfflineVoice.EngineMode.GEMINI_ONLINE ? R.string.english_status_gemini
                : mode == OfflineVoice.EngineMode.GOOGLE_ONLINE ? R.string.english_status_online
                : mode == OfflineVoice.EngineMode.RAJ_OFFLINE ? R.string.english_status_raj
                : R.string.english_status_nara;
        }
        if (keymap == BurmeseComposer.Mode.ZAWCODE) {
            return mode == OfflineVoice.EngineMode.GEMINI_ONLINE ? R.string.keyboard_status_zawcode_gemini
                : mode == OfflineVoice.EngineMode.GOOGLE_ONLINE ? R.string.keyboard_status_zawcode_online
                : mode == OfflineVoice.EngineMode.RAJ_OFFLINE ? R.string.keyboard_status_zawcode_raj
                : R.string.keyboard_status_zawcode_nara;
        }
        return mode == OfflineVoice.EngineMode.GEMINI_ONLINE ? R.string.keyboard_status_unicode_gemini
            : mode == OfflineVoice.EngineMode.GOOGLE_ONLINE ? R.string.keyboard_status_unicode_online
            : mode == OfflineVoice.EngineMode.RAJ_OFFLINE ? R.string.keyboard_status_unicode_raj
            : R.string.keyboard_status_unicode_nara;
    }

    private String editorActionLabel() {
        EditorInfo info = getCurrentInputEditorInfo();
        if (info == null || (info.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) {
            return getString(R.string.enter);
        }
        if (info.actionLabel != null) {
            return info.actionLabel.toString();
        }
        switch (info.imeOptions & EditorInfo.IME_MASK_ACTION) {
            case EditorInfo.IME_ACTION_DONE: return "ပြီးပြီ";
            case EditorInfo.IME_ACTION_GO: return "သွားရန်";
            case EditorInfo.IME_ACTION_NEXT: return "နောက်တစ်ခု";
            case EditorInfo.IME_ACTION_SEARCH: return "ရှာရန်";
            case EditorInfo.IME_ACTION_SEND: return "ပို့ရန်";
            default: return getString(R.string.enter);
        }
    }

    private static boolean isPassword(EditorInfo info) {
        if (info == null) {
            return false;
        }
        int type = info.inputType & (InputType.TYPE_MASK_CLASS | InputType.TYPE_MASK_VARIATION);
        return type == (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD)
            || type == (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
            || type == (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
            || type == (InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
    }
}
