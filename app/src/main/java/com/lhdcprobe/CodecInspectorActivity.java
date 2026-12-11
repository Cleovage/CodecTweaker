package com.lhdcprobe;

import android.Manifest;
import android.bluetooth.BluetoothDevice;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.List;

/**
 * Headphone Codec & Capability Detector screen with smooth radar-style scanning animation
 * and ArchiveTune-inspired Material 3 Expressive layout:
 * Displays live hardware capabilities of connected Bluetooth headphones, supported codecs,
 * sample rates, bit depths, channel modes, phone-only unsupported codecs, profiles, battery,
 * and one-tap codec switching.
 */
public class CodecInspectorActivity extends AppCompatActivity {

    private static final int REQ_BT_CONNECT = 301;
    private static final long MIN_RADAR_SWEEP_MS = 1150L;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private CodecCapabilityReport lastReport;
    private boolean appliedExpressive;
    private int scanGeneration = 0;

    private MaterialCardView statusBanner;
    private CodecRadarView radarView;
    private TextView statusText;
    private TextView subStatusText;
    private TextView audioFallbackText;
    private MaterialButton grantPermButton;
    private MaterialButton rescanButton;
    private View contentContainer;
    private MaterialCardView activeStreamCard;
    private ExpressiveHeroBackdropView heroBackdrop;
    private AudioWaveView inspectorWave;

    private TextView devName;
    private TextView devMac;
    private TextView devBattery;
    private TextView devTransport;
    private TextView devProfiles;
    private TextView devOptional;
    private TextView devAudioOut;
    private TextView devSource;

    private TextView activeCodec;
    private TextView activeSpecs;
    private TextView activeBitrate;

    private LinearLayout supportedContainer;
    private ChipGroup phoneOnlyChips;
    private TextView phoneOnlyEmpty;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ExpressiveUi.applyTheme(this);
        super.onCreate(savedInstanceState);
        appliedExpressive = Config.isExpressiveUi(this);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_codec_inspector);

        statusBanner = findViewById(R.id.card_status_banner);
        radarView = findViewById(R.id.radar_view);
        statusText = findViewById(R.id.tv_inspector_status);
        subStatusText = findViewById(R.id.tv_inspector_substatus);
        audioFallbackText = findViewById(R.id.tv_inspector_audio_fallback);
        grantPermButton = findViewById(R.id.btn_grant_perm);
        rescanButton = findViewById(R.id.btn_rescan);
        contentContainer = findViewById(R.id.content_container);
        activeStreamCard = findViewById(R.id.card_active_stream);
        heroBackdrop = findViewById(R.id.inspector_hero_backdrop);
        inspectorWave = findViewById(R.id.inspector_wave);

        devName = findViewById(R.id.tv_dev_name);
        devMac = findViewById(R.id.tv_dev_mac);
        devBattery = findViewById(R.id.tv_dev_battery);
        devTransport = findViewById(R.id.tv_dev_transport);
        devProfiles = findViewById(R.id.tv_dev_profiles);
        devOptional = findViewById(R.id.tv_dev_optional);
        devAudioOut = findViewById(R.id.tv_dev_audio_out);
        devSource = findViewById(R.id.tv_dev_source);

        activeCodec = findViewById(R.id.tv_active_codec);
        activeSpecs = findViewById(R.id.tv_active_specs);
        activeBitrate = findViewById(R.id.tv_active_bitrate);

        supportedContainer = findViewById(R.id.supported_codecs_container);
        phoneOnlyChips = findViewById(R.id.phone_only_chips);
        phoneOnlyEmpty = findViewById(R.id.tv_phone_only_empty);

        applyExpressiveStyling();

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        rescanButton.setOnClickListener(v -> scanCapabilities());
        radarView.setOnClickListener(v -> scanCapabilities());
        findViewById(R.id.btn_copy_report).setOnClickListener(v -> copyReport());
        grantPermButton.setOnClickListener(v -> requestBtPermission());

        scanCapabilities();
    }

    private void applyExpressiveStyling() {
        boolean exp = appliedExpressive;
        ExpressiveUi.applyCardShape(statusBanner, 30f, 16f, exp);
        ExpressiveUi.applyCardShape(activeStreamCard, 30f, 16f, exp);
        ExpressiveUi.applyCardShape(findViewById(R.id.card_device_info), 26f, 16f, exp);
        ExpressiveUi.applyCardShape(findViewById(R.id.card_phone_only), 26f, 16f, exp);

        ExpressiveUi.styleIconBadge(findViewById(R.id.badge_inspector_headphone),
                com.google.android.material.R.attr.colorPrimaryContainer, exp);
        ExpressiveUi.stylePill(findViewById(R.id.tv_locked_pill),
                androidx.appcompat.R.attr.colorPrimary);

        int tileBg = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFFECE6F0);
        styleTile(findViewById(R.id.tile_dev_battery), tileBg, exp ? 18f : 12f);
        styleTile(findViewById(R.id.tile_dev_transport), tileBg, exp ? 18f : 12f);
        styleTile(findViewById(R.id.tile_dev_optional), tileBg, exp ? 18f : 12f);
        styleTile(findViewById(R.id.tile_dev_source), tileBg, exp ? 18f : 12f);

        radarView.setExpressiveMode(exp);
        heroBackdrop.setExpressiveMode(exp);

        ExpressiveUi.attachSpringPress(rescanButton, exp);
        ExpressiveUi.attachSpringPress(findViewById(R.id.btn_copy_report), exp);
        ExpressiveUi.attachSpringPress(radarView, exp);
    }

    private void styleTile(View v, int color, float radiusDp) {
        if (v == null) return;
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(ExpressiveUi.dp(this, radiusDp));
        v.setBackground(gd);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (appliedExpressive != Config.isExpressiveUi(this)) {
            recreate();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
    }

    private void requestBtPermission() {
        if (Build.VERSION.SDK_INT >= 31) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQ_BT_CONNECT);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BT_CONNECT) {
            boolean ok = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            toast(getString(ok ? R.string.toast_bt_perm_granted : R.string.toast_bt_perm_denied));
            if (ok) scanCapabilities();
        }
    }

    private void scanCapabilities() {
        final int gen = ++scanGeneration;
        final long startElapsed = SystemClock.elapsedRealtime();

        statusBanner.setVisibility(View.VISIBLE);
        contentContainer.setVisibility(View.GONE);
        radarView.setScanningState(CodecRadarView.STATE_SCANNING);
        statusText.setText(R.string.radar_scanning_title);
        subStatusText.setText(R.string.radar_scanning_subtitle);
        subStatusText.setVisibility(View.VISIBLE);
        audioFallbackText.setVisibility(View.GONE);
        grantPermButton.setVisibility(View.GONE);
        rescanButton.setEnabled(false);

        DirectorCore.get(this).requestCapabilityReport(report -> {
            long elapsed = SystemClock.elapsedRealtime() - startElapsed;
            long remaining = Math.max(0L, MIN_RADAR_SWEEP_MS - elapsed);
            ui.postDelayed(() -> {
                if (isDestroyed() || isFinishing() || gen != scanGeneration) return;
                rescanButton.setEnabled(true);
                lastReport = report;
                renderReport(report);
            }, remaining);
        });
    }

    private void renderReport(CodecCapabilityReport r) {
        if (!TextUtils.isEmpty(r.error)) {
            contentContainer.setVisibility(View.GONE);
            statusBanner.setVisibility(View.VISIBLE);
            radarView.setScanningState(CodecRadarView.STATE_IDLE);
            statusText.setText(r.error);
            subStatusText.setText(R.string.radar_idle_hint);
            subStatusText.setVisibility(View.VISIBLE);
            grantPermButton.setVisibility(r.missingPermission ? View.VISIBLE : View.GONE);
            if (!TextUtils.isEmpty(r.audioOutputSummary)) {
                audioFallbackText.setText(getString(R.string.inspector_label_audio_out,
                        r.audioOutputSummary));
                audioFallbackText.setVisibility(View.VISIBLE);
            } else {
                audioFallbackText.setVisibility(View.GONE);
            }
            return;
        }

        statusBanner.setVisibility(View.GONE);
        contentContainer.setVisibility(View.VISIBLE);
        radarView.setScanningState(CodecRadarView.STATE_CONNECTED);

        devName.setText(TextUtils.isEmpty(r.name) ? getString(R.string.unnamed_device) : r.name);
        devMac.setText(r.mac);
        devBattery.setText(r.batteryLevel >= 0 ? (r.batteryLevel + "%") : "—");
        devTransport.setText(transportLabel(r.transportType));
        devOptional.setText(optionalLabel(r.optionalCodecsSupported, r.optionalCodecsEnabled));
        devSource.setText(sourceShortLabel(r.detectionSource));
        devProfiles.setText(getString(R.string.inspector_label_profiles,
                r.profiles.isEmpty() ? "—" : TextUtils.join(" · ", r.profiles)));

        if (!TextUtils.isEmpty(r.audioOutputSummary)) {
            devAudioOut.setText(getString(R.string.inspector_label_audio_out, r.audioOutputSummary));
            devAudioOut.setVisibility(View.VISIBLE);
        } else {
            devAudioOut.setVisibility(View.GONE);
        }

        // Active stream card
        if (r.activeCodec != null) {
            activeStreamCard.setVisibility(View.VISIBLE);
            heroBackdrop.setLiveActive(true);
            inspectorWave.setActive(true);
            activeCodec.setText(r.activeCodec.name);
            List<String> specs = new ArrayList<>();
            if (!TextUtils.isEmpty(r.activeCodec.sampleRates) && !"—".equals(r.activeCodec.sampleRates)) {
                specs.add(r.activeCodec.sampleRates);
            }
            if (!TextUtils.isEmpty(r.activeCodec.bitsPerSample) && !"—".equals(r.activeCodec.bitsPerSample)) {
                specs.add(r.activeCodec.bitsPerSample);
            }
            if (!TextUtils.isEmpty(r.activeCodec.channelModes) && !"—".equals(r.activeCodec.channelModes)) {
                specs.add(r.activeCodec.channelModes);
            }
            activeSpecs.setText(specs.isEmpty() ? "—" : TextUtils.join(" · ", specs));
            String bitrateLine = getString(R.string.inspector_detail_bitrate,
                    TextUtils.isEmpty(r.activeCodec.bitrate) ? "—" : r.activeCodec.bitrate);
            if (!TextUtils.isEmpty(r.activeCodec.adaptive)) {
                bitrateLine += " (" + r.activeCodec.adaptive + ")";
            }
            activeBitrate.setText(bitrateLine);
        } else {
            activeStreamCard.setVisibility(View.GONE);
            inspectorWave.setActive(false);
        }

        // Supported codecs list (ArchiveTune segmented stack)
        supportedContainer.removeAllViews();
        if (r.supportedCodecs.isEmpty()) {
            MaterialCardView emptyCard = new MaterialCardView(this);
            emptyCard.setCardElevation(0);
            emptyCard.setStrokeWidth(0);
            emptyCard.setCardBackgroundColor(MaterialColors.getColor(
                    this, com.google.android.material.R.attr.colorSurfaceContainerLow, 0xFFF7F2FA));
            ExpressiveUi.applyCardShape(emptyCard, 24f, 14f, appliedExpressive);
            TextView empty = new TextView(this);
            empty.setText(R.string.inspector_no_selectable);
            empty.setTextSize(13);
            empty.setPadding(dp(16), dp(16), dp(16), dp(16));
            empty.setTextColor(MaterialColors.getColor(
                    empty, com.google.android.material.R.attr.colorOnSurfaceVariant));
            emptyCard.addView(empty);
            supportedContainer.addView(emptyCard);
        } else {
            int count = r.supportedCodecs.size();
            for (int i = 0; i < count; i++) {
                supportedContainer.addView(buildCodecRowCard(r.mac, r.supportedCodecs.get(i), i, count));
            }
        }

        // Phone-only codecs
        phoneOnlyChips.removeAllViews();
        if (r.phoneOnlyCodecs.isEmpty()) {
            phoneOnlyEmpty.setVisibility(View.VISIBLE);
            phoneOnlyEmpty.setText(r.supportedCodecs.isEmpty()
                    ? R.string.inspector_phone_only_unavailable
                    : R.string.inspector_all_phone_supported);
        } else {
            phoneOnlyEmpty.setVisibility(View.GONE);
            for (CodecCapabilityReport.CodecEntry entry : r.phoneOnlyCodecs) {
                Chip chip = new Chip(this);
                chip.setText(entry.name);
                chip.setClickable(false);
                chip.setCheckable(false);
                chip.setAlpha(0.76f);
                phoneOnlyChips.addView(chip);
            }
        }

        ExpressiveUi.animateEntrance((LinearLayout) contentContainer, appliedExpressive);
    }

    private View buildCodecRowCard(String mac, CodecCapabilityReport.CodecEntry entry,
                                   int index, int total) {
        MaterialCardView card = new MaterialCardView(this);
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(index == total - 1 ? 0 : 4);
        card.setLayoutParams(cardLp);
        card.setCardElevation(0);
        card.setStrokeWidth(0);
        int bgColor = MaterialColors.getColor(card, entry.isActive
                ? com.google.android.material.R.attr.colorSecondaryContainer
                : com.google.android.material.R.attr.colorSurfaceContainerLow);
        card.setCardBackgroundColor(bgColor);
        ExpressiveUi.applySegmentedShape(card, index, total, appliedExpressive);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        col.setPadding(pad, pad, pad, pad);

        // Header row: codec name + active/tier badges
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView nameTv = new TextView(this);
        nameTv.setText(entry.name);
        nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        nameTv.setTypeface(null, android.graphics.Typeface.BOLD);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(nameTv, nameLp);

        if (entry.isActive) {
            header.addView(buildBadge(getString(R.string.inspector_active_badge), true));
        }
        header.addView(buildBadge(tierLabel(entry.tier), false));
        col.addView(header);

        int subColor = MaterialColors.getColor(
                col, com.google.android.material.R.attr.colorOnSurfaceVariant);

        TextView ratesTv = new TextView(this);
        ratesTv.setText(getString(R.string.inspector_detail_rates, entry.sampleRates));
        ratesTv.setTextAppearance(R.style.TextAppearance_SoundAssistant_Mono);
        ratesTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        ratesTv.setTextColor(subColor);
        ratesTv.setPadding(0, dp(6), 0, 0);
        col.addView(ratesTv);

        TextView bitsTv = new TextView(this);
        bitsTv.setText(getString(R.string.inspector_detail_bits, entry.bitsPerSample)
                + " · " + getString(R.string.inspector_detail_channels, entry.channelModes));
        bitsTv.setTextAppearance(R.style.TextAppearance_SoundAssistant_Mono);
        bitsTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        bitsTv.setTextColor(subColor);
        bitsTv.setPadding(0, dp(3), 0, 0);
        col.addView(bitsTv);

        if (!entry.isActive && entry.configKey != null) {
            MaterialButton btn = new MaterialButton(this, null,
                    com.google.android.material.R.attr.materialButtonTonalStyle);
            LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            btnLp.topMargin = dp(10);
            btn.setLayoutParams(btnLp);
            btn.setMinHeight(dp(48));
            btn.setCornerRadius(dp(24));
            btn.setText(R.string.inspector_btn_apply_codec);
            ExpressiveUi.attachSpringPress(btn, appliedExpressive);
            btn.setOnClickListener(v -> {
                btn.setEnabled(false);
                DirectorCore.get(this).applyCodecNow(mac, entry.configKey, err -> ui.post(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    btn.setEnabled(true);
                    if (err == null) {
                        toast(getString(R.string.inspector_codec_applied, entry.name));
                        ui.postDelayed(this::scanCapabilities, 900);
                    } else {
                        toast(getString(R.string.inspector_codec_apply_failed, entry.name, err));
                    }
                }));
            });
            col.addView(btn);
        }

        card.addView(col);
        return card;
    }

    private TextView buildBadge(String text, boolean highlight) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(null, android.graphics.Typeface.BOLD);
        int bg = MaterialColors.getColor(tv, highlight
                ? androidx.appcompat.R.attr.colorPrimary
                : com.google.android.material.R.attr.colorSurfaceContainerHighest);
        int fg = MaterialColors.getColor(tv, highlight
                ? com.google.android.material.R.attr.colorOnPrimary
                : com.google.android.material.R.attr.colorOnSurfaceVariant);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bg);
        gd.setCornerRadius(dp(999));
        tv.setBackground(gd);
        tv.setTextColor(fg);
        tv.setPadding(dp(10), dp(4), dp(10), dp(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private String tierLabel(int tier) {
        if (tier == CodecCapabilityReport.TIER_HIRES) {
            return getString(R.string.inspector_tier_hires);
        }
        if (tier == CodecCapabilityReport.TIER_LOW_LATENCY) {
            return getString(R.string.inspector_tier_low_latency);
        }
        return getString(R.string.inspector_tier_standard);
    }

    private String transportLabel(int type) {
        switch (type) {
            case BluetoothDevice.DEVICE_TYPE_CLASSIC:
                return getString(R.string.inspector_transport_classic);
            case BluetoothDevice.DEVICE_TYPE_LE:
                return getString(R.string.inspector_transport_le);
            case BluetoothDevice.DEVICE_TYPE_DUAL:
                return getString(R.string.inspector_transport_dual);
            default:
                return getString(R.string.inspector_transport_unknown);
        }
    }

    private String optionalLabel(int supported, int enabled) {
        if (supported == 0) return getString(R.string.inspector_opt_unsupported);
        if (enabled == 1) return getString(R.string.inspector_opt_supported_on);
        if (enabled == 0) return getString(R.string.inspector_opt_supported_off);
        return getString(R.string.inspector_opt_unknown);
    }

    private String sourceShortLabel(int source) {
        switch (source) {
            case CodecCapabilityReport.SOURCE_DIRECT:
                return getString(R.string.inspector_source_direct_short);
            case CodecCapabilityReport.SOURCE_SHIZUKU:
                return getString(R.string.inspector_source_shizuku_short);
            default:
                return getString(R.string.inspector_source_am_short);
        }
    }

    private void copyReport() {
        CodecCapabilityReport r = lastReport;
        if (r == null || !TextUtils.isEmpty(r.error)) {
            toast(getString(R.string.inspector_report_empty));
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(r.name).append(" (").append(r.mac).append(")\n");
        if (r.batteryLevel >= 0) {
            sb.append(getString(R.string.inspector_label_battery, r.batteryLevel)).append("\n");
        }
        sb.append(getString(R.string.inspector_label_transport, transportLabel(r.transportType))).append("\n");
        sb.append(getString(R.string.inspector_label_profiles, TextUtils.join(" · ", r.profiles))).append("\n");
        sb.append(getString(R.string.inspector_label_optional_codecs,
                optionalLabel(r.optionalCodecsSupported, r.optionalCodecsEnabled))).append("\n");
        if (r.activeCodec != null) {
            sb.append("Active: ").append(r.activeCodec.name)
                    .append(" | ").append(r.activeCodec.sampleRates)
                    .append(" | ").append(r.activeCodec.bitsPerSample)
                    .append(" | ").append(r.activeCodec.bitrate).append("\n");
        }
        if (!r.supportedCodecs.isEmpty()) {
            sb.append("Supported by Headphones:\n");
            for (CodecCapabilityReport.CodecEntry e : r.supportedCodecs) {
                sb.append(" - ").append(e.name)
                        .append(e.isActive ? " [ACTIVE]" : "")
                        .append(" (").append(e.sampleRates)
                        .append(", ").append(e.bitsPerSample)
                        .append(", ").append(e.channelModes).append(")\n");
            }
        }
        if (!r.phoneOnlyCodecs.isEmpty()) {
            List<String> po = new ArrayList<>();
            for (CodecCapabilityReport.CodecEntry e : r.phoneOnlyCodecs) po.add(e.name);
            sb.append("Phone-Only: ").append(TextUtils.join(", ", po)).append("\n");
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(
                    getString(R.string.clip_label_capability_report), sb.toString().trim()));
            toast(getString(R.string.inspector_report_copied));
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
