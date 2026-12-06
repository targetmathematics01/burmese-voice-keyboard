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
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.SurroundingText;

public final class BurmeseKeyboardService extends InputMethodService
        implements KeyboardView.Actions {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable clearMessage = () -> {
        message = 0;
        renderVoice();
    };
    private KeyboardView keyboard;
    private OfflineVoice voice;
    private OfflineVoice.Session session;
    private KeyboardView.Voice voiceState = KeyboardView.Voice.IDLE;
    private KeyboardView.Layout language = KeyboardView.Layout.BURMESE;
    private KeyboardView.Layout normalLanguage = KeyboardView.Layout.BURMESE;
    private boolean symbols;
    private boolean shift;
    private boolean password;
    private boolean inputVisible;
    private int message;
    private long ignoreSelectionUntil;
    private boolean sessionCommittedSegment;

    @Override
    public void onCreate() {
        super.onCreate();
        voice = new OfflineVoice(this);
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
        password = isPassword(info);
        language = password ? KeyboardView.Layout.ENGLISH : normalLanguage;
        symbols = !password && info != null
            && ((info.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER
            || (info.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_PHONE);
        shift = false;
        renderKeys();
        renderVoice();
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        inputVisible = true;
        if (!password) {
            voice.warmUp();
        }
        renderVoice();
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        inputVisible = false;
        cancelVoice();
        super.onFinishInputView(finishingInput);
    }

    @Override
    public void onFinishInput() {
        inputVisible = false;
        cancelVoice();
        super.onFinishInput();
    }

    @Override
    public void onWindowHidden() {
        inputVisible = false;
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
        if (session != null && oldStart >= 0
                && SystemClock.uptimeMillis() > ignoreSelectionUntil
                && (oldStart != newStart || oldEnd != newEnd)) {
            cancelVoice();
        }
    }

    @Override
    public void type(String text) {
        cancelVoice();
        InputConnection editor = getCurrentInputConnection();
        if (editor == null) {
            return;
        }
        editor.commitText(text, 1);
        if (shift && language == KeyboardView.Layout.ENGLISH && !symbols && !text.equals(" ")) {
            shift = false;
            renderKeys();
        }
    }

    @Override
    public void delete() {
        cancelVoice();
        InputConnection editor = getCurrentInputConnection();
        if (editor == null) {
            return;
        }
        CharSequence selected = editor.getSelectedText(0);
        if (selected != null && selected.length() != 0) {
            editor.commitText("", 1);
        } else if (!editor.deleteSurroundingTextInCodePoints(1, 0)) {
            CharSequence before = editor.getTextBeforeCursor(2, 0);
            int length = before == null ? 0 : before.length();
            int units = length > 1 && Character.isSurrogatePair(
                before.charAt(length - 2), before.charAt(length - 1)) ? 2 : 1;
            editor.deleteSurroundingText(units, 0);
        }
    }

    @Override
    public void enter() {
        cancelVoice();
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
        language = language == KeyboardView.Layout.BURMESE
            ? KeyboardView.Layout.ENGLISH : KeyboardView.Layout.BURMESE;
        if (!password) {
            normalLanguage = language;
        }
        shift = false;
        symbols = false;
        renderKeys();
        renderVoice();
    }

    @Override
    public void toggleSymbols() {
        symbols = !symbols;
        shift = false;
        renderKeys();
    }

    @Override
    public void pickKeyboard() {
        cancelVoice();
        getSystemService(InputMethodManager.class).showInputMethodPicker();
    }

    @Override
    public void microphone() {
        if (password) {
            showMessage(R.string.voice_password);
            return;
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
            public void onSegmentText(String text) {
                InputConnection editor = getCurrentInputConnection();
                if (inputVisible && editor != null && !password) {
                    String toCommit = formatSegmentForEditor(editor, text, sessionCommittedSegment);
                    ignoreSelectionUntil = SystemClock.uptimeMillis() + 500;
                    if (editor.commitText(toCommit, 1)) {
                        sessionCommittedSegment = true;
                    } else {
                        showMessage(R.string.voice_failed);
                    }
                }
            }

            @Override
            public void onProcessing() {
                if (session != null) {
                    voiceState = KeyboardView.Voice.PROCESSING;
                    renderVoice();
                }
            }

            @Override
            public void onFinished(boolean producedText) {
                session = null;
                voiceState = KeyboardView.Voice.IDLE;
                renderVoice();
            }

            @Override
            public void onError(int error) {
                session = null;
                voiceState = KeyboardView.Voice.IDLE;
                showMessage(error);
            }
        });
        renderVoice();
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
        if (session != null) {
            session.cancel();
            session = null;
        }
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
        keyboard.renderKeys(symbols ? KeyboardView.Layout.SYMBOLS : language,
                            language, shift, editorActionLabel());
    }

    private void renderVoice() {
        if (keyboard == null) {
            return;
        }

        int label;
        switch (voiceState) {
            case LISTENING: label = R.string.voice_listening; break;
            case PROCESSING: label = R.string.voice_processing; break;
            default:
                label = message != 0 ? message
                    : password ? R.string.voice_password
                    : language == KeyboardView.Layout.BURMESE
                        ? R.string.keyboard_status : R.string.english_status;
        }
        keyboard.showVoice(voiceState, label, !password);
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
