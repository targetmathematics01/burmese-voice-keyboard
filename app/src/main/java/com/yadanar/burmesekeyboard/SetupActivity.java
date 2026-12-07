package com.yadanar.burmesekeyboard;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

public final class SetupActivity extends Activity {
    static final String REQUEST_MIC = "com.yadanar.burmesekeyboard.REQUEST_MIC";
    private static final int MICROPHONE_PERMISSION = 10;

    private boolean finishAfterMicGrant;
    private EditText practice;
    private TextView rajChip;
    private TextView aiChip;
    private volatile boolean rajDownloading;
    private final AtomicBoolean rajCancel = new AtomicBoolean(false);

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(Ui.PAPER);
        content.setPadding(dp(10), dp(8), dp(10), dp(4));
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            content.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
                view.setPadding(
                    safe.left + dp(10),
                    safe.top + dp(8),
                    safe.right + dp(10),
                    safe.bottom + dp(4));
                return WindowInsets.CONSUMED;
            });
        }
        setContentView(content, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));

        // Compact single-row header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(header, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(34)));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.HORIZONTAL);
        titleCol.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(titleCol, new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView title = Ui.label(this, getString(R.string.app_name), 16, Ui.INK, true);
        title.setSingleLine(true);
        titleCol.addView(title, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView dev = Ui.label(this, " · " + getString(R.string.developer_name), 11, Ui.MUTED, false);
        dev.setSingleLine(true);
        titleCol.addView(dev, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView picker = Ui.label(this, "⌨", 15, Ui.INK, false);
        picker.setContentDescription(getString(R.string.keyboard_picker));
        Ui.action(picker, Ui.CONTROL, 7, 0,
            () -> getSystemService(InputMethodManager.class).showInputMethodPicker());
        LinearLayout.LayoutParams pickerParams = new LinearLayout.LayoutParams(dp(32), dp(28));
        pickerParams.rightMargin = dp(6);
        header.addView(picker, pickerParams);

        if (RajSpeech.isCpuSupported()) {
            rajChip = Ui.label(this, "", 11, Ui.INK, true);
            Ui.action(rajChip, Ui.CONTROL, 7, 0, this::onRajChipClicked);
            LinearLayout.LayoutParams rajParams = new LinearLayout.LayoutParams(dp(64), dp(28));
            rajParams.rightMargin = dp(6);
            header.addView(rajChip, rajParams);
            refreshRajChip();
        }

        aiChip = Ui.label(this, "", 11, Ui.INK, true);
        Ui.action(aiChip, Ui.CONTROL, 7, 0, this::onAiChipClicked);
        LinearLayout.LayoutParams aiParams = new LinearLayout.LayoutParams(dp(48), dp(28));
        aiParams.rightMargin = dp(6);
        header.addView(aiChip, aiParams);
        refreshAiChip();

        TextView licenses = Ui.label(this, getString(R.string.setup_licenses), 11, Ui.MUTED, true);
        Ui.action(licenses, Ui.CONTROL, 7, 0, this::showLicenses);
        header.addView(licenses, new LinearLayout.LayoutParams(dp(58), dp(28)));

        // Full-height input box stretched all the way down flush to the top of the keyboard
        practice = new EditText(this);
        practice.setId(android.R.id.input);
        practice.setHint(R.string.setup_hint);
        practice.setTextSize(16);
        practice.setTextColor(Ui.INK);
        practice.setHintTextColor(Ui.MUTED);
        practice.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        practice.setTypeface(Typeface.DEFAULT);
        practice.setGravity(Gravity.TOP | Gravity.START);
        practice.setVerticalScrollBarEnabled(true);
        practice.setScrollBarStyle(View.SCROLLBARS_INSIDE_INSET);
        practice.setPadding(dp(12), dp(10), dp(12), dp(10));
        practice.setBackground(Ui.shape(this, Ui.SURFACE, 10, Ui.EDGE));
        LinearLayout.LayoutParams practiceParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        practiceParams.topMargin = dp(6);
        content.addView(practice, practiceParams);

        handleIntent(getIntent(), true);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent, false);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == MICROPHONE_PERMISSION) {
            if (results.length != 0) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("mic_asked", true).apply();
            }
            if (finishAfterMicGrant && results.length != 0
                    && results[0] == PackageManager.PERMISSION_GRANTED) {
                finishAfterMicGrant = false;
                finish();
            }
        }
    }

    private void handleIntent(Intent intent, boolean initialLaunch) {
        boolean requestedFromIme = intent != null && intent.getBooleanExtra(REQUEST_MIC, false);
        if (requestedFromIme) {
            intent.removeExtra(REQUEST_MIC);
            finishAfterMicGrant = true;
            practice.post(() -> requestMicrophone(true));
        } else {
            practice.requestFocus();
            if (initialLaunch
                    && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                    && !getPreferences(MODE_PRIVATE).getBoolean("mic_asked", false)) {
                practice.post(() -> requestMicrophone(false));
            }
        }
    }

    private void requestMicrophone(boolean openSettingsIfBlocked) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            if (finishAfterMicGrant) {
                finishAfterMicGrant = false;
                finish();
            }
            return;
        }
        if (openSettingsIfBlocked
                && getPreferences(MODE_PRIVATE).getBoolean("mic_asked", false)
                && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                     Uri.fromParts("package", getPackageName(), null)));
        } else {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MICROPHONE_PERMISSION);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshRajChip();
    }

    @Override
    protected void onDestroy() {
        rajCancel.set(true);
        super.onDestroy();
    }

    private void refreshRajChip() {
        if (rajChip == null || rajDownloading) {
            return;
        }
        boolean ready = RajAssets.findReadyDirectory(this) != null;
        rajChip.setText(ready ? R.string.raj_ready : R.string.raj_get);
        rajChip.setTextColor(ready ? Ui.DARK : Ui.INK);
        rajChip.setBackground(Ui.shape(this, ready ? Ui.ACTIVE : Ui.CONTROL, 7, 0));
    }

    private void onRajChipClicked() {
        if (rajDownloading) {
            rajCancel.set(true);
            rajDownloading = false;
            refreshRajChip();
            return;
        }
        if (RajAssets.findReadyDirectory(this) != null) {
            refreshRajChip();
            return;
        }
        new AlertDialog.Builder(this)
            .setTitle(R.string.raj_prompt_title)
            .setMessage(R.string.raj_prompt_body)
            .setPositiveButton(R.string.raj_download_btn, (d, w) -> startRajDownload())
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void startRajDownload() {
        rajCancel.set(false);
        rajDownloading = true;
        rajChip.setText("0%");
        new Thread(() -> {
            try {
                RajAssets.downloadAndVerify(this, rajCancel::get, (done, total) -> {
                    int pct = total > 0 ? (int) ((done * 100L) / total) : 0;
                    runOnUiThread(() -> {
                        if (rajChip != null && rajDownloading) {
                            rajChip.setText(pct + "%");
                        }
                    });
                });
                runOnUiThread(() -> {
                    rajDownloading = false;
                    refreshRajChip();
                });
            } catch (IOException error) {
                runOnUiThread(() -> {
                    rajDownloading = false;
                    refreshRajChip();
                    if (!rajCancel.get()) {
                        new AlertDialog.Builder(this)
                            .setTitle(R.string.raj_failed)
                            .setMessage(error.getMessage())
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                    }
                });
            }
        }, "RajModelDownload").start();
    }

    private void refreshAiChip() {
        if (aiChip == null) {
            return;
        }
        android.content.SharedPreferences prefs =
            getSharedPreferences(GeminiCorrector.PREFS, MODE_PRIVATE);
        boolean ready = !prefs.getString(GeminiCorrector.PREF_KEY, "").isEmpty()
            && !prefs.getString(GeminiCorrector.PREF_MODEL, "").isEmpty();
        aiChip.setText(ready ? "AI ✓" : "AI +");
        aiChip.setTextColor(ready ? Ui.DARK : Ui.INK);
        aiChip.setBackground(Ui.shape(this, ready ? Ui.ACTIVE : Ui.CONTROL, 7, 0));
    }

    private void onAiChipClicked() {
        android.content.SharedPreferences prefs =
            getSharedPreferences(GeminiCorrector.PREFS, MODE_PRIVATE);
        boolean hasKey = !prefs.getString(GeminiCorrector.PREF_KEY, "").isEmpty();
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint(hasKey ? R.string.ai_key_saved_hint : R.string.ai_key_hint);
        input.setSingleLine(true);
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(4), dp(20), 0);
        box.addView(input, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
            .setTitle(R.string.ai_title)
            .setMessage(R.string.ai_body)
            .setView(box)
            .setPositiveButton(R.string.ai_save_test, (d, w) -> {
                String typed = input.getText().toString().trim();
                String key = typed.isEmpty() ? prefs.getString(GeminiCorrector.PREF_KEY, "") : typed;
                testAndSaveKey(key);
            })
            .setNegativeButton(android.R.string.cancel, null);
        if (hasKey) {
            dialog.setNeutralButton(R.string.ai_remove, (d, w) -> {
                prefs.edit()
                    .remove(GeminiCorrector.PREF_KEY)
                    .remove(GeminiCorrector.PREF_MODEL)
                    .remove(GeminiCorrector.PREF_FALLBACK_MODEL)
                    .remove(GeminiCorrector.PREF_AUDIO_UPGRADED)
                    .apply();
                refreshAiChip();
            });
        }
        dialog.show();
    }

    private void testAndSaveKey(String rawKey) {
        String key = GeminiCorrector.sanitizeKey(rawKey);
        if (key.isEmpty()) {
            return;
        }
        aiChip.setText("…");
        new Thread(() -> {
            GeminiCorrector.TestResult result = GeminiCorrector.test(key);
            runOnUiThread(() -> {
                android.content.SharedPreferences.Editor edit =
                    getSharedPreferences(GeminiCorrector.PREFS, MODE_PRIVATE).edit();
                if (result.ok) {
                    edit.putString(GeminiCorrector.PREF_KEY, key)
                        .putString(GeminiCorrector.PREF_MODEL, result.model)
                        .putBoolean(GeminiCorrector.PREF_AUDIO_UPGRADED, true);
                    if (result.fallbackModel != null) {
                        edit.putString(GeminiCorrector.PREF_FALLBACK_MODEL, result.fallbackModel);
                    } else {
                        edit.remove(GeminiCorrector.PREF_FALLBACK_MODEL);
                    }
                    edit.apply();
                }
                // A failing key is never saved; a previously working key is left untouched.
                refreshAiChip();
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                new AlertDialog.Builder(this)
                    .setTitle(result.ok ? R.string.ai_ok : R.string.ai_failed)
                    .setMessage(result.message)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            });
        }, "GeminiKeyTest").start();
    }

    private void showLicenses() {
        StringBuilder notices = new StringBuilder();
        notices.append("Burmese Voice Keyboard\n")
               .append("Developer: targetmathematics\n")
               .append("License: MIT License\n\n")
               .append("Raj-0.6B Speech Model (aungzaythant/Raj-0.6B, Qwen/Qwen3-ASR-0.6B)\n")
               .append("License: Apache License 2.0\n\n")
               .append("llama.cpp & libmtmd\n")
               .append("License: MIT License\n\n");
        for (String name : new String[]{
                "nara/NOTICE", "nara/ATTRIBUTION.md", "nara/THIRD_PARTY.md", "nara/LICENSE",
                "nara/Meta-omniASR-LICENSE.txt", "nara/fairseq2-MIT.txt",
                "mboard/LICENSE", "mboard/BurmeseWords-LICENSE.txt", "mboard/Unicode-LICENSE.txt",
                "onnxruntime/LICENSE", "onnxruntime/ThirdPartyNotices.txt"}) {
            try (InputStream license = getAssets().open("licenses/" + name)) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] block = new byte[4096];
                for (int read; (read = license.read(block)) != -1; ) {
                    bytes.write(block, 0, read);
                }
                notices.append(new String(bytes.toByteArray(), StandardCharsets.UTF_8)).append("\n\n");
            } catch (IOException error) {
                notices.append(name).append("\n\n");
            }
        }
        new AlertDialog.Builder(this).setTitle(R.string.setup_licenses_title)
            .setMessage(notices).setPositiveButton(android.R.string.ok, null).show();
    }

    private int dp(int value) {
        return Ui.dp(this, value);
    }
}
