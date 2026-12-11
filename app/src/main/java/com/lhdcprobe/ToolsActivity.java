package com.lhdcprobe;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.materialswitch.MaterialSwitch;

import rikka.shizuku.Shizuku;

/**
 * Settings & Advanced screen with ArchiveTune-inspired Material 3 Expressive segmented groups:
 * Material 3 Expressive / Classic UI toggle, Language toggle (English / Chinese),
 * Accessibility UI fallback, custom profile / flow parameters, testing and logs.
 */
public class ToolsActivity extends AppCompatActivity {

    private static final String TAG = "LHDCProbe";
    private static final int REQ_SHIZUKU = 1001;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private boolean appliedExpressive;
    private MaterialButtonToggleGroup toggleUiStyle;
    private MaterialButtonToggleGroup toggleLanguage;
    private MaterialSwitch swUiFlow;
    private MaterialSwitch swScreenOn;
    private MaterialSwitch swExitDev;
    private MaterialSwitch swResumeMusic;
    private TextView shizukuStatus;
    private TextView a11yStatus;
    private TextView logView;
    private ScrollView logScroll;
    private EditText codecRowEdit;
    private EditText codecOptionEdit;
    private EditText qualityRowEdit;
    private EditText qualityOptionEdit;
    private EditText delayEdit;
    private boolean loadingUi;

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            refreshStatus();
            refreshLog();
            ui.postDelayed(this, 2000);
        }
    };

    private final Shizuku.OnRequestPermissionResultListener shizukuListener =
            (requestCode, grantResult) -> {
                if (requestCode != REQ_SHIZUKU) return;
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    ShellExec.bind(ToolsActivity.this);
                    toast(getString(R.string.toast_shizuku_granted));
                } else {
                    toast(getString(R.string.toast_shizuku_denied));
                }
                refreshStatus();
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ExpressiveUi.applyTheme(this);
        super.onCreate(savedInstanceState);
        appliedExpressive = Config.isExpressiveUi(this);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_tools);

        toggleUiStyle = findViewById(R.id.toggle_ui_style);
        toggleLanguage = findViewById(R.id.toggle_language);
        swUiFlow = findViewById(R.id.sw_ui_flow);
        shizukuStatus = findViewById(R.id.tv_shizuku_status);
        a11yStatus = findViewById(R.id.tv_a11y_status);
        logView = findViewById(R.id.tv_log);
        logScroll = findViewById(R.id.log_scroll);
        swScreenOn = findViewById(R.id.sw_screen_on);
        swExitDev = findViewById(R.id.sw_exit_dev);
        swResumeMusic = findViewById(R.id.sw_resume_music);
        codecRowEdit = findViewById(R.id.et_codec_row);
        codecOptionEdit = findViewById(R.id.et_codec_option);
        qualityRowEdit = findViewById(R.id.et_quality_row);
        qualityOptionEdit = findViewById(R.id.et_quality_option);
        delayEdit = findViewById(R.id.et_delay);

        applyExpressiveStyling();

        loadingUi = true;
        toggleUiStyle.check(appliedExpressive ? R.id.btn_style_expressive : R.id.btn_style_classic);
        toggleLanguage.check(LocaleHelper.isChinese(this) ? R.id.btn_lang_zh : R.id.btn_lang_en);
        loadingUi = false;

        toggleUiStyle.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (loadingUi || !isChecked) return;
            boolean wantExpressive = checkedId == R.id.btn_style_expressive;
            if (wantExpressive != Config.isExpressiveUi(this)) {
                Config.setExpressiveUi(this, wantExpressive);
                toast(getString(wantExpressive
                        ? R.string.toast_ui_style_expressive
                        : R.string.toast_ui_style_classic));
                recreate();
            }
        });

        toggleLanguage.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (loadingUi || !isChecked) return;
            String newLang = checkedId == R.id.btn_lang_zh
                    ? LocaleHelper.LANG_ZH : LocaleHelper.LANG_EN;
            if (!newLang.equals(LocaleHelper.getLanguage(this))) {
                LocaleHelper.setLanguage(this, newLang);
                toast(LocaleHelper.getString(this, R.string.toast_lang_switched));
            }
        });

        swUiFlow.setOnCheckedChangeListener((v, isChecked) -> {
            if (loadingUi) return;
            Config.setUiFlowEnabled(this, isChecked);
            toast(getString(isChecked
                    ? R.string.toast_ui_flow_enabled
                    : R.string.toast_ui_flow_disabled));
        });
        swScreenOn.setOnCheckedChangeListener((v, isChecked) -> {
            if (loadingUi) return;
            Config.setScreenOnRequired(this, isChecked);
        });
        swExitDev.setOnCheckedChangeListener((v, isChecked) -> {
            if (loadingUi) return;
            Config.setExitSettingsAfterDone(this, isChecked);
        });
        swResumeMusic.setOnCheckedChangeListener((v, isChecked) -> {
            if (loadingUi) return;
            Config.setResumeMusicAfterDone(this, isChecked);
        });

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_save_advanced).setOnClickListener(v -> saveAdvanced());
        findViewById(R.id.btn_shizuku).setOnClickListener(v -> shizukuAction());
        findViewById(R.id.btn_a11y).setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        findViewById(R.id.btn_app_details).setOnClickListener(v -> startActivity(
                new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()))));
        findViewById(R.id.btn_test_trigger).setOnClickListener(v -> testTrigger());
        findViewById(R.id.btn_diagnostics).setOnClickListener(v ->
                startActivity(new Intent(this, A2dpTestActivity.class)));
        findViewById(R.id.btn_diagnostics).setOnLongClickListener(v -> {
            startActivity(new Intent(this, CodecDirectorActivity.class));
            return true;
        });
        findViewById(R.id.btn_copy_log).setOnClickListener(v -> copyLog());
        findViewById(R.id.btn_clear_log).setOnClickListener(v -> clearLog());

        try {
            Shizuku.addRequestPermissionResultListener(shizukuListener);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to register Shizuku listener", t);
        }

        loadConfigIntoUi();
        refreshStatus();
        refreshLog();
        loadCrashReportIntoLog();
        ExpressiveUi.animateEntrance(findViewById(R.id.tools_content_root), appliedExpressive);
    }

    private void applyExpressiveStyling() {
        boolean exp = appliedExpressive;

        // Appearance group (2 segmented cards)
        ExpressiveUi.applySegmentedShape((MaterialCardView) findViewById(R.id.card_ui_style), 0, 2, exp);
        ExpressiveUi.applySegmentedShape((MaterialCardView) findViewById(R.id.card_language), 1, 2, exp);

        // Automation group (2 segmented cards)
        ExpressiveUi.applySegmentedShape((MaterialCardView) findViewById(R.id.card_ui_fallback), 0, 2, exp);
        ExpressiveUi.applySegmentedShape((MaterialCardView) findViewById(R.id.card_env_actions), 1, 2, exp);

        // Standalone rounded cards
        ExpressiveUi.applyCardShape((MaterialCardView) findViewById(R.id.card_custom_params), 26f, 14f, exp);
        ExpressiveUi.applyCardShape((MaterialCardView) findViewById(R.id.card_test_log), 26f, 14f, exp);

        // ArchiveTune leading squircle icon badges
        ExpressiveUi.styleIconBadge(findViewById(R.id.badge_ui_style),
                com.google.android.material.R.attr.colorPrimaryContainer, exp);
        ExpressiveUi.styleIconBadge(findViewById(R.id.badge_language),
                com.google.android.material.R.attr.colorSecondaryContainer, exp);
        ExpressiveUi.styleIconBadge(findViewById(R.id.badge_ui_fallback),
                com.google.android.material.R.attr.colorTertiaryContainer, exp);
        ExpressiveUi.styleIconBadge(findViewById(R.id.badge_custom_params),
                com.google.android.material.R.attr.colorPrimaryContainer, exp);
        ExpressiveUi.styleIconBadge(findViewById(R.id.badge_terminal),
                com.google.android.material.R.attr.colorSecondaryContainer, exp);

        ExpressiveUi.attachSpringPress(findViewById(R.id.btn_save_advanced), exp);
        ExpressiveUi.attachSpringPress(findViewById(R.id.btn_test_trigger), exp);
        ExpressiveUi.attachSpringPress(findViewById(R.id.btn_diagnostics), exp);
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.removeCallbacks(refreshRunnable);
        ui.post(refreshRunnable);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(refreshRunnable);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacks(refreshRunnable);
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuListener);
        } catch (Throwable ignored) {
        }
    }

    // ---------- Config UI ----------

    private void loadConfigIntoUi() {
        loadingUi = true;
        swUiFlow.setChecked(Config.isUiFlowEnabled(this));
        swScreenOn.setChecked(Config.isScreenOnRequired(this));
        swExitDev.setChecked(Config.isExitSettingsAfterDone(this));
        swResumeMusic.setChecked(Config.isResumeMusicAfterDone(this));
        loadingUi = false;
        loadAdvancedFields();
        updateAdvancedVisibility();
    }

    private void updateAdvancedVisibility() {
        boolean custom = Config.isCustom(this);
        codecRowEdit.setVisibility(custom ? View.VISIBLE : View.GONE);
        codecOptionEdit.setVisibility(custom ? View.VISIBLE : View.GONE);
        qualityRowEdit.setVisibility(custom ? View.VISIBLE : View.GONE);
        qualityOptionEdit.setVisibility(custom ? View.VISIBLE : View.GONE);
    }

    private void loadAdvancedFields() {
        codecRowEdit.setText(Config.getCustomCodecRow(this));
        codecOptionEdit.setText(Config.getCustomCodecOption(this));
        qualityRowEdit.setText(Config.getCustomQualityRow(this));
        qualityOptionEdit.setText(Config.getCustomQualityOption(this));
        delayEdit.setText(String.valueOf(Config.getTriggerDelayMs(this)));
        swScreenOn.setChecked(Config.isScreenOnRequired(this));
    }

    private void saveAdvanced() {
        long delay = 2500;
        try {
            delay = Long.parseLong(delayEdit.getText().toString().trim());
        } catch (Exception ignored) {
        }
        if (delay < 500) delay = 500;
        Config.saveCustom(this,
                codecRowEdit.getText().toString().trim(),
                codecOptionEdit.getText().toString().trim(),
                qualityRowEdit.getText().toString().trim(),
                qualityOptionEdit.getText().toString().trim(),
                delay, swScreenOn.isChecked());
        String mac = Config.getActiveMac(this);
        if (mac != null) {
            Config.setDevicePreset(this, mac, Config.CODEC_CUSTOM,
                    qualityOptionEdit.getText().toString().trim());
        }
        toast(getString(R.string.toast_custom_saved));
    }

    // ---------- Environment ----------

    private boolean isAccessibilityEnabled() {
        ComponentName cn = new ComponentName(this, LhdcAutoService.class);
        String enabled = Settings.Secure.getString(getContentResolver(),
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (enabled == null) return false;
        return enabled.contains(cn.flattenToString());
    }

    private void refreshStatus() {
        String shizuku;
        try {
            boolean ping = Shizuku.pingBinder();
            boolean granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
            shizuku = getString(R.string.status_shizuku_format,
                    getString(ping ? R.string.state_running : R.string.state_not_running),
                    getString(granted ? R.string.state_granted : R.string.state_not_granted));
        } catch (Throwable t) {
            shizuku = getString(R.string.status_shizuku_unavailable);
        }
        shizukuStatus.setText(shizuku);
        a11yStatus.setText(getString(R.string.status_a11y_format,
                getString(isAccessibilityEnabled()
                        ? R.string.state_enabled : R.string.state_disabled)));
    }

    private void shizukuAction() {
        try {
            if (!Shizuku.pingBinder()) {
                toast(getString(R.string.toast_shizuku_not_running));
                openShizukuManager();
                return;
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(REQ_SHIZUKU);
            } else {
                ShellExec.bind(this);
                toast(getString(R.string.toast_shizuku_ready));
                refreshStatus();
            }
        } catch (Throwable t) {
            toast(getString(R.string.toast_shizuku_request_failed, String.valueOf(t.getMessage())));
        }
    }

    private void openShizukuManager() {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage("moe.shizuku.manager");
            if (i != null) {
                startActivity(i);
            } else {
                Intent i2 = getPackageManager().getLaunchIntentForPackage(
                        "moe.shizuku.privileged.api");
                if (i2 != null) {
                    startActivity(i2);
                } else {
                    toast(getString(R.string.toast_shizuku_not_installed));
                }
            }
        } catch (Throwable t) {
            toast(getString(R.string.toast_shizuku_open_failed, String.valueOf(t.getMessage())));
        }
    }

    private void testTrigger() {
        if (!isAccessibilityEnabled()) {
            toast(getString(R.string.toast_enable_a11y_first));
            return;
        }
        if (LhdcAutoService.instance == null) {
            toast(getString(R.string.toast_a11y_not_running));
            return;
        }
        LhdcAutoService.trigger(this);
        toast(getString(R.string.toast_triggered_check_log));
    }

    // ---------- Logs ----------

    private void refreshLog() {
        String h = Config.sp(this).getString(Config.KEY_LOG_HISTORY, "");
        String fix = DirectorCore.lastLog(this);
        logView.setText(TextUtils.isEmpty(h)
                ? getString(R.string.log_api_fix_prefix, fix) : h);
        logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void copyLog() {
        String h = Config.sp(this).getString(Config.KEY_LOG_HISTORY, "");
        if (h.isEmpty()) {
            toast(getString(R.string.toast_log_empty));
            return;
        }
        android.content.ClipboardManager cm =
                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(android.content.ClipData.newPlainText(
                getString(R.string.clip_label_app_log), h));
        toast(getString(R.string.toast_log_copied));
    }

    private void clearLog() {
        Config.sp(this).edit().remove(Config.KEY_LOG_HISTORY).apply();
        refreshLog();
    }

    private void loadCrashReportIntoLog() {
        java.io.File f = App.crashFile(this);
        if (!f.exists()) return;
        try {
            byte[] data = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) break;
                off += n;
            }
            in.close();
            String content = new String(data, "UTF-8");
            android.content.SharedPreferences sp = Config.sp(this);
            String h = sp.getString(Config.KEY_LOG_HISTORY, "")
                    + getString(R.string.crash_report_header) + content + "\n";
            sp.edit().putString(Config.KEY_LOG_HISTORY, h).apply();
            f.delete();
            refreshLog();
        } catch (Exception ignored) {
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
