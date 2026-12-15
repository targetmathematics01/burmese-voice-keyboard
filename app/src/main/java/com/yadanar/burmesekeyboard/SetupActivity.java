package com.yadanar.burmesekeyboard;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.view.textservice.SpellCheckerInfo;
import android.view.textservice.TextServicesManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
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
    private TextView updateChip;
    private TextView spellStrip;
    private volatile boolean rajDownloading;
    private final AtomicBoolean rajCancel = new AtomicBoolean(false);
    private volatile boolean updateChecking;
    private volatile boolean updateDownloading;
    private volatile AppUpdater.ReleaseInfo latestUpdateInfo;
    private File pendingInstallApk;
    private final AtomicBoolean updateCancel = new AtomicBoolean(false);
    private Dialog activeAiDialog;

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

        TextView title = Ui.label(this, getString(R.string.app_name), 15, Ui.INK, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleCol.addView(title, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView picker = Ui.label(this, "⌨", 15, Ui.INK, false);
        picker.setContentDescription(getString(R.string.keyboard_picker));
        Ui.action(picker, Ui.CONTROL, 7, 0,
            () -> getSystemService(InputMethodManager.class).showInputMethodPicker());
        LinearLayout.LayoutParams pickerParams = new LinearLayout.LayoutParams(dp(30), dp(28));
        pickerParams.rightMargin = dp(5);
        header.addView(picker, pickerParams);

        if (RajSpeech.isCpuSupported()) {
            rajChip = Ui.label(this, "", 10, Ui.INK, true);
            Ui.action(rajChip, Ui.CONTROL, 7, 0, this::onRajChipClicked);
            LinearLayout.LayoutParams rajParams = new LinearLayout.LayoutParams(dp(56), dp(28));
            rajParams.rightMargin = dp(5);
            header.addView(rajChip, rajParams);
            refreshRajChip();
        }

        aiChip = Ui.label(this, "", 10, Ui.INK, true);
        Ui.action(aiChip, Ui.CONTROL, 7, 0, this::onAiChipClicked);
        LinearLayout.LayoutParams aiParams = new LinearLayout.LayoutParams(dp(44), dp(28));
        aiParams.rightMargin = dp(5);
        header.addView(aiChip, aiParams);
        refreshAiChip();

        updateChip = Ui.label(this, getString(R.string.update_btn), 10, Ui.INK, true);
        Ui.action(updateChip, Ui.CONTROL, 7, 0, this::onUpdateChipClicked);
        LinearLayout.LayoutParams updateParams = new LinearLayout.LayoutParams(dp(58), dp(28));
        updateParams.rightMargin = dp(5);
        header.addView(updateChip, updateParams);
        refreshUpdateChip();

        TextView licenses = Ui.label(this, getString(R.string.setup_licenses), 10, Ui.MUTED, true);
        Ui.action(licenses, Ui.CONTROL, 7, 0, this::showLicenses);
        header.addView(licenses, new LinearLayout.LayoutParams(dp(52), dp(28)));

        spellStrip = Ui.label(this, "", 11, Ui.MUTED, false);
        spellStrip.setSingleLine(true);
        spellStrip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        spellStrip.setPadding(dp(10), 0, dp(10), 0);
        Ui.action(spellStrip, Ui.CONTROL, 7, 0, this::onSpellStripClicked);
        LinearLayout.LayoutParams spellParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(26));
        spellParams.topMargin = dp(5);
        content.addView(spellStrip, spellParams);
        refreshSpellStrip();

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
            if (initialLaunch) {
                checkForUpdates(false);
            }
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
        refreshUpdateChip();
        refreshSpellStrip();
        if (pendingInstallApk != null && pendingInstallApk.isFile()
                && getPackageManager().canRequestPackageInstalls()) {
            File apk = pendingInstallApk;
            pendingInstallApk = null;
            launchApkInstaller(apk);
        }
    }

    @Override
    protected void onDestroy() {
        rajCancel.set(true);
        updateCancel.set(true);
        if (activeAiDialog != null && activeAiDialog.isShowing()) {
            activeAiDialog.dismiss();
        }
        activeAiDialog = null;
        super.onDestroy();
    }

    private void refreshUpdateChip() {
        if (updateChip == null || updateDownloading || updateChecking) {
            return;
        }
        AppUpdater.ReleaseInfo info = latestUpdateInfo;
        boolean hasNew = info != null && info.newer;
        updateChip.setText(hasNew ? R.string.update_new_btn : R.string.update_btn);
        updateChip.setTextColor(hasNew ? Ui.DARK : Ui.INK);
        updateChip.setBackground(Ui.shape(this, hasNew ? Ui.ACTIVE : Ui.CONTROL, 7, 0));
    }

    private void onUpdateChipClicked() {
        if (updateDownloading) {
            updateCancel.set(true);
            updateDownloading = false;
            refreshUpdateChip();
            return;
        }
        if (updateChecking) {
            return;
        }
        checkForUpdates(true);
    }

    private void checkForUpdates(boolean manual) {
        if (updateChecking || updateDownloading) {
            return;
        }
        updateChecking = true;
        if (manual && updateChip != null) {
            updateChip.setText("…");
        }
        new Thread(() -> {
            try {
                AppUpdater.ReleaseInfo info = AppUpdater.checkLatest(this);
                latestUpdateInfo = info;
                runOnUiThread(() -> {
                    updateChecking = false;
                    refreshUpdateChip();
                    if (isFinishing() || isDestroyed()) {
                        return;
                    }
                    if (info.newer) {
                        showUpdateAvailableDialog(info);
                    } else if (manual) {
                        String cur = AppUpdater.installedVersionName(this);
                        new AlertDialog.Builder(this)
                            .setTitle(R.string.update_up_to_date_title)
                            .setMessage(getString(R.string.update_up_to_date_body, cur))
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                    }
                });
            } catch (IOException error) {
                runOnUiThread(() -> {
                    updateChecking = false;
                    refreshUpdateChip();
                    if (manual && !isFinishing() && !isDestroyed()) {
                        new AlertDialog.Builder(this)
                            .setTitle(R.string.update_failed_title)
                            .setMessage(error.getMessage())
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                    }
                });
            }
        }, "GitHubUpdateCheck").start();
    }

    private void showUpdateAvailableDialog(AppUpdater.ReleaseInfo info) {
        File cached = AppUpdater.cachedApkFor(this, info);
        StringBuilder msg = new StringBuilder();
        String sizeLabel = AppUpdater.formatSizeMb(info.sizeBytes);
        msg.append("လက်ရှိ ဗားရှင်း: v").append(AppUpdater.installedVersionName(this))
           .append("\nဗားရှင်းအသစ်: v").append(info.version);
        if (!sizeLabel.isEmpty()) {
            msg.append(" (").append(sizeLabel).append(")");
        }
        if (info.notes != null && !info.notes.isEmpty()) {
            msg.append("\n\n").append(info.notes);
        }
        new AlertDialog.Builder(this)
            .setTitle(getString(R.string.update_available_title, "v" + info.version))
            .setMessage(msg.toString())
            .setPositiveButton(
                cached != null ? R.string.update_ready_install_btn : R.string.update_install_btn,
                (d, w) -> {
                    if (cached != null) {
                        installDownloadedApk(cached);
                    } else {
                        startUpdateDownload(info);
                    }
                })
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void startUpdateDownload(AppUpdater.ReleaseInfo info) {
        updateCancel.set(false);
        updateDownloading = true;
        if (updateChip != null) {
            updateChip.setText("0%");
            updateChip.setTextColor(Ui.DARK);
            updateChip.setBackground(Ui.shape(this, Ui.ACTIVE, 7, 0));
        }
        new Thread(() -> {
            try {
                File apk = AppUpdater.downloadApk(this, info, updateCancel::get, (done, total) -> {
                    int pct = total > 0 ? (int) Math.min(100L, (done * 100L) / total) : 0;
                    runOnUiThread(() -> {
                        if (updateChip != null && updateDownloading) {
                            updateChip.setText(pct + "%");
                        }
                    });
                });
                runOnUiThread(() -> {
                    updateDownloading = false;
                    refreshUpdateChip();
                    if (!isFinishing() && !isDestroyed()) {
                        installDownloadedApk(apk);
                    }
                });
            } catch (IOException error) {
                runOnUiThread(() -> {
                    updateDownloading = false;
                    refreshUpdateChip();
                    if (!updateCancel.get() && !isFinishing() && !isDestroyed()) {
                        new AlertDialog.Builder(this)
                            .setTitle(R.string.update_failed_title)
                            .setMessage(error.getMessage())
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                    }
                });
            }
        }, "GitHubApkDownload").start();
    }

    private void installDownloadedApk(File apkFile) {
        if (!getPackageManager().canRequestPackageInstalls()) {
            pendingInstallApk = apkFile;
            new AlertDialog.Builder(this)
                .setTitle(R.string.update_allow_install_title)
                .setMessage(R.string.update_allow_install_body)
                .setPositiveButton(android.R.string.ok, (d, w) -> startActivity(
                    new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", getPackageName(), null))))
                .setNegativeButton(android.R.string.cancel, (d, w) -> pendingInstallApk = null)
                .show();
            return;
        }
        launchApkInstaller(apkFile);
    }

    private void launchApkInstaller(File apkFile) {
        try {
            startActivity(AppUpdater.createInstallIntent(apkFile));
        } catch (RuntimeException error) {
            new AlertDialog.Builder(this)
                .setTitle(R.string.update_failed_title)
                .setMessage(error.getMessage())
                .setPositiveButton(android.R.string.ok, null)
                .show();
        }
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
        if (activeAiDialog != null && activeAiDialog.isShowing()) {
            activeAiDialog.dismiss();
        }
        android.content.SharedPreferences prefs =
            getSharedPreferences(GeminiCorrector.PREFS, MODE_PRIVATE);
        boolean hasKey = !prefs.getString(GeminiCorrector.PREF_KEY, "").isEmpty();

        Dialog dialog = new Dialog(this, R.style.AiDialogTheme);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(true);
        activeAiDialog = dialog;

        Window window = dialog.getWindow();
        if (window != null) {
            window.requestFeature(Window.FEATURE_NO_TITLE);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.65f);
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
            if (Build.VERSION.SDK_INT >= 29) {
                window.setStatusBarContrastEnforced(false);
                window.setNavigationBarContrastEnforced(false);
            }
        }

        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(Color.TRANSPARENT);
        scrim.setSoundEffectsEnabled(false);
        scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        scrim.setOnClickListener(v -> dialog.dismiss());

        DialogCard card = new DialogCard(this, dp(460));
        card.setBackground(Ui.shape(this, Ui.SURFACE, 14, Ui.EDGE));
        card.setClipToOutline(true);
        card.setElevation(dp(12));
        card.setClickable(true);
        card.setSoundEffectsEnabled(false);
        card.setFocusableInTouchMode(true);

        ScrollView scrollView = new ScrollView(this);
        scrollView.setVerticalScrollBarEnabled(true);
        scrollView.setScrollbarFadingEnabled(false);
        scrollView.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        scrollView.setScrollIndicators(View.SCROLL_INDICATOR_TOP | View.SCROLL_INDICATOR_BOTTOM);
        scrollView.setFillViewport(false);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(18), dp(20), dp(16));

        TextView dialogTitle = Ui.label(this, getString(R.string.ai_title), 18, Ui.INK, true);
        dialogTitle.setPadding(0, 0, 0, dp(10));
        body.addView(dialogTitle, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView dialogMessage = Ui.label(this, getString(R.string.ai_body), 14, Ui.MUTED, false);
        dialogMessage.setLineSpacing(0f, 1.18f);
        dialogMessage.setPadding(0, 0, 0, dp(14));
        body.addView(dialogMessage, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint(hasKey ? R.string.ai_key_saved_hint : R.string.ai_key_hint);
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE
            | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setTextSize(14);
        input.setTextColor(Ui.INK);
        input.setHintTextColor(Ui.MUTED);
        input.setMinimumHeight(dp(46));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        input.setBackground(Ui.shape(this, Ui.PAPER, 8, Ui.EDGE));
        body.addView(input, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout speedRow = new LinearLayout(this);
        speedRow.setOrientation(LinearLayout.HORIZONTAL);
        speedRow.setBaselineAligned(false);
        LinearLayout.LayoutParams speedRowParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        speedRowParams.topMargin = dp(12);
        body.addView(speedRow, speedRowParams);

        String[] modes = {
            GeminiCorrector.SPEED_FAST,
            GeminiCorrector.SPEED_BALANCED,
            GeminiCorrector.SPEED_ACCURATE
        };
        int[] labels = {
            R.string.ai_speed_fast,
            R.string.ai_speed_balanced,
            R.string.ai_speed_accurate
        };
        TextView[] pills = new TextView[modes.length];
        Runnable refreshSpeedPills = () -> {
            String cur = GeminiCorrector.normalizeSpeedMode(
                prefs.getString(GeminiCorrector.PREF_SPEED_MODE, GeminiCorrector.SPEED_BALANCED));
            for (int i = 0; i < modes.length; i++) {
                boolean selected = cur.equals(modes[i]);
                pills[i].setTextColor(selected ? Ui.DARK : Ui.INK);
                pills[i].setBackground(Ui.shape(
                    this, selected ? Ui.ACTIVE : Ui.CONTROL, 7, selected ? Ui.EDGE : 0));
            }
        };
        for (int i = 0; i < modes.length; i++) {
            final String chosenMode = modes[i];
            TextView pill = Ui.label(this, getString(labels[i]), 11, Ui.INK, true);
            pill.setMinimumHeight(dp(40));
            pill.setMaxLines(2);
            pill.setEllipsize(TextUtils.TruncateAt.END);
            pill.setPadding(dp(6), dp(8), dp(6), dp(8));
            Ui.action(pill, Ui.CONTROL, 7, 0, () -> {
                prefs.edit().putString(GeminiCorrector.PREF_SPEED_MODE, chosenMode).apply();
                refreshSpeedPills.run();
            });
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            if (i + 1 < modes.length) {
                pp.rightMargin = dp(6);
            }
            speedRow.addView(pill, pp);
            pills[i] = pill;
        }
        refreshSpeedPills.run();

        scrollView.addView(body, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        Runnable submitSave = () -> {
            String typed = input.getText().toString().trim();
            String key = typed.isEmpty() ? prefs.getString(GeminiCorrector.PREF_KEY, "") : typed;
            dialog.dismiss();
            testAndSaveKey(key);
        };
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submitSave.run();
                return true;
            }
            return false;
        });

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.VERTICAL);
        View divider = new View(this);
        divider.setBackgroundColor(Ui.EDGE);
        footer.addView(divider, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));

        LinearLayout buttonRow = new LinearLayout(this);
        buttonRow.setOrientation(LinearLayout.HORIZONTAL);
        buttonRow.setBaselineAligned(false);
        buttonRow.setPadding(dp(12), dp(10), dp(12), dp(10));
        footer.addView(buttonRow, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        if (hasKey) {
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            rp.rightMargin = dp(8);
            buttonRow.addView(dialogButton(getString(R.string.ai_remove), Ui.CONTROL, Ui.MUTED, () -> {
                prefs.edit()
                    .remove(GeminiCorrector.PREF_KEY)
                    .remove(GeminiCorrector.PREF_MODEL)
                    .remove(GeminiCorrector.PREF_FALLBACK_MODEL)
                    .remove(GeminiCorrector.PREF_AUDIO_UPGRADED)
                    .apply();
                refreshAiChip();
                dialog.dismiss();
            }), rp);
        }

        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        cp.rightMargin = dp(8);
        buttonRow.addView(dialogButton(getString(android.R.string.cancel), Ui.CONTROL, Ui.INK, dialog::dismiss), cp);

        buttonRow.addView(dialogButton(getString(R.string.ai_save_test), Ui.ACTIVE, Ui.DARK, submitSave),
            new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.25f));

        card.addView(scrollView);
        card.addView(footer);
        card.requestFocus();

        FrameLayout.LayoutParams cardParams = new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER);
        cardParams.setMargins(dp(16), dp(16), dp(16), dp(16));
        scrim.addView(card, cardParams);

        dialog.setContentView(scrim, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final ViewTreeObserver.OnGlobalLayoutListener globalListener =
            window != null ? installDialogInsets(window, scrim) : null;

        dialog.setOnShowListener(d -> {
            input.clearFocus();
            card.requestFocus();
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) {
                imm.hideSoftInputFromWindow(card.getWindowToken(), 0);
            }
        });
        dialog.setOnDismissListener(d -> {
            if (activeAiDialog == dialog) {
                activeAiDialog = null;
            }
            if (globalListener != null && window != null) {
                View decor = window.getDecorView();
                if (decor.getViewTreeObserver().isAlive()) {
                    decor.getViewTreeObserver().removeOnGlobalLayoutListener(globalListener);
                }
            }
        });
        dialog.show();
    }

    private TextView dialogButton(String text, int fill, int textColor, Runnable action) {
        TextView btn = Ui.label(this, text, 12, textColor, true);
        btn.setMinimumHeight(dp(44));
        btn.setMaxLines(2);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setPadding(dp(6), dp(8), dp(6), dp(8));
        Ui.action(btn, fill, 8, 0, action);
        return btn;
    }

    private ViewTreeObserver.OnGlobalLayoutListener installDialogInsets(Window window, View scrim) {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false);
            scrim.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    | WindowInsets.Type.ime());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return WindowInsets.CONSUMED;
            });
            return null;
        }
        View decor = window.getDecorView();
        final int[] sysInsets = new int[4];
        final int[] appliedPad = {-1, -1, -1, -1};
        Runnable applyPad = () -> {
            Rect visible = new Rect();
            decor.getWindowVisibleDisplayFrame(visible);
            int[] loc = new int[2];
            decor.getLocationOnScreen(loc);
            int covered = decor.getHeight() > 0
                ? Math.max(0, loc[1] + decor.getHeight() - visible.bottom) : 0;
            int bottom = Math.max(sysInsets[3], covered);
            if (sysInsets[0] != appliedPad[0] || sysInsets[1] != appliedPad[1]
                    || sysInsets[2] != appliedPad[2] || bottom != appliedPad[3]) {
                appliedPad[0] = sysInsets[0];
                appliedPad[1] = sysInsets[1];
                appliedPad[2] = sysInsets[2];
                appliedPad[3] = bottom;
                scrim.setPadding(sysInsets[0], sysInsets[1], sysInsets[2], bottom);
            }
        };
        scrim.setOnApplyWindowInsetsListener((view, insets) -> {
            sysInsets[0] = insets.getSystemWindowInsetLeft();
            sysInsets[1] = insets.getSystemWindowInsetTop();
            sysInsets[2] = insets.getSystemWindowInsetRight();
            sysInsets[3] = insets.getSystemWindowInsetBottom();
            applyPad.run();
            return insets.consumeSystemWindowInsets();
        });
        ViewTreeObserver.OnGlobalLayoutListener listener = applyPad::run;
        decor.getViewTreeObserver().addOnGlobalLayoutListener(listener);
        return listener;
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

    private void refreshSpellStrip() {
        if (spellStrip == null) {
            return;
        }
        int label = R.string.spell_status_legacy;
        int textColor = Ui.MUTED;
        int fill = Ui.CONTROL;
        if (Build.VERSION.SDK_INT >= 31) {
            TextServicesManager tsm = getSystemService(TextServicesManager.class);
            if (tsm == null || !tsm.isSpellCheckerEnabled()) {
                label = R.string.spell_status_off;
                textColor = Ui.DARK;
                fill = Ui.ACTIVE;
            } else {
                SpellCheckerInfo current = tsm.getCurrentSpellCheckerInfo();
                if (current != null && getPackageName().equals(current.getPackageName())) {
                    label = R.string.spell_status_ours;
                    textColor = Ui.DARK;
                    fill = Ui.ACTIVE;
                } else {
                    label = R.string.spell_status_system_on;
                    textColor = Ui.INK;
                }
            }
        }
        spellStrip.setText(label);
        spellStrip.setTextColor(textColor);
        spellStrip.setBackground(Ui.shape(this, fill, 7, 0));
    }

    private void onSpellStripClicked() {
        new AlertDialog.Builder(this)
            .setTitle(R.string.spell_dialog_title)
            .setMessage(R.string.spell_dialog_body)
            .setPositiveButton(R.string.spell_open_settings, (d, w) -> openSpellCheckerSettings())
            .setNegativeButton(android.R.string.cancel, null)
            .show();
    }

    private void openSpellCheckerSettings() {
        for (String action : new String[]{
                "android.settings.SPELL_CHECKER_SETTINGS",
                Settings.ACTION_INPUT_METHOD_SETTINGS,
                Settings.ACTION_SETTINGS}) {
            try {
                startActivity(new Intent(action));
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {}
        }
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

    /** Two-child modal container: pins the footer row first and constrains the scrollable body above it. */
    private static final class DialogCard extends ViewGroup {
        private final int maxWidthPx;

        DialogCard(Context context, int maxWidthPx) {
            super(context);
            this.maxWidthPx = maxWidthPx;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int maxW = MeasureSpec.getSize(widthMeasureSpec);
            int widthMode = MeasureSpec.getMode(widthMeasureSpec);
            int cardW = maxWidthPx > 0 ? Math.min(maxW, maxWidthPx) : maxW;
            if (widthMode == MeasureSpec.EXACTLY && maxW < cardW) {
                cardW = maxW;
            }
            int availH = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED
                ? Integer.MAX_VALUE : MeasureSpec.getSize(heightMeasureSpec);

            int padW = getPaddingLeft() + getPaddingRight();
            int padH = getPaddingTop() + getPaddingBottom();
            int innerW = Math.max(0, cardW - padW);
            int innerAvailH = availH == Integer.MAX_VALUE
                ? Integer.MAX_VALUE : Math.max(0, availH - padH);
            int childWSpec = MeasureSpec.makeMeasureSpec(innerW, MeasureSpec.EXACTLY);

            int footerH = 0;
            if (getChildCount() > 1) {
                View footer = getChildAt(1);
                int footerHSpec = innerAvailH == Integer.MAX_VALUE
                    ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                    : MeasureSpec.makeMeasureSpec(innerAvailH, MeasureSpec.AT_MOST);
                footer.measure(childWSpec, footerHSpec);
                footerH = footer.getMeasuredHeight();
            }

            int bodyH = 0;
            if (getChildCount() > 0) {
                View body = getChildAt(0);
                int remH = innerAvailH == Integer.MAX_VALUE
                    ? 0 : Math.max(0, innerAvailH - footerH);
                int bodyHSpec = innerAvailH == Integer.MAX_VALUE
                    ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                    : MeasureSpec.makeMeasureSpec(remH, MeasureSpec.AT_MOST);
                body.measure(childWSpec, bodyHSpec);
                bodyH = body.getMeasuredHeight();
            }

            int totalH = Math.min(availH, padH + bodyH + footerH);
            setMeasuredDimension(cardW, totalH);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int left = getPaddingLeft();
            int right = Math.max(left, (r - l) - getPaddingRight());
            int y = getPaddingTop();
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                int h = child.getMeasuredHeight();
                child.layout(left, y, right, y + h);
                y += h;
            }
        }
    }
}
