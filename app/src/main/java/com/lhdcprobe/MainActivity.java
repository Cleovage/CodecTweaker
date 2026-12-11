package com.lhdcprobe;

import android.Manifest;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.MaterialAutoCompleteTextView;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Sound Assistant main screen with ArchiveTune-inspired Material 3 Expressive design
 * (and toggleable Classic M3 mode):
 * Live audio hero banner with dynamic mesh backdrop, mini radar scanner & squiggly waveform;
 * segmented auto-switch & codec profile cards; saved headphone presets with cached codecs.
 */
public class MainActivity extends AppCompatActivity {

    private static final String TAG = "LHDCProbe";
    private static final int REQ_BT_PERMS = 100;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<BluetoothDevice> pickerDevices = new ArrayList<>();
    private final Map<String, BluetoothDevice> pickerSeen = new LinkedHashMap<>();
    private ArrayAdapter<String> pickerAdapter;

    private boolean loadingUi = false;
    private String appliedLanguage;
    private boolean appliedExpressive;
    private BluetoothAdapter btAdapter;

    private LinearLayout rememberedList;
    private TextView fixStatus;
    private TextView heroStatusPill;
    private TextView liveName;
    private TextView liveBattery;
    private TextView liveCodec;
    private TextView statRate;
    private TextView statDepth;
    private TextView liveBitrate;
    private TextView liveAdaptive;
    private TextView liveSelectable;
    private ChipGroup liveCodecChips;
    private CodecRadarView miniRadar;
    private ExpressiveHeroBackdropView heroBackdrop;
    private AudioWaveView heroAudioWave;
    private String lastCodecChipsKey = "";
    private MaterialSwitch swAuto;
    private MaterialAutoCompleteTextView spCodec;
    private MaterialAutoCompleteTextView spQuality;
    private TextInputLayout tilCodec;
    private TextInputLayout tilQuality;
    private boolean codecDropdownOpen;
    private boolean qualityDropdownOpen;

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            refreshFixStatus();
            refreshLive();
            renderRememberedDevices();
            ui.postDelayed(this, 2000);
        }
    };

    private final BroadcastReceiver discoveryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!BluetoothDevice.ACTION_FOUND.equals(intent.getAction())) return;
            BluetoothDevice d = Build.VERSION.SDK_INT >= 33
                    ? intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class)
                    : intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (d == null || d.getAddress() == null) return;
            if (pickerSeen.containsKey(d.getAddress())) return;
            pickerSeen.put(d.getAddress(), d);
            pickerDevices.add(d);
            pickerAdapter.add(deviceLabel(d));
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ExpressiveUi.applyTheme(this);
        super.onCreate(savedInstanceState);
        appliedLanguage = LocaleHelper.getLanguage(this);
        appliedExpressive = Config.isExpressiveUi(this);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);

        rememberedList = findViewById(R.id.remembered_list);
        fixStatus = findViewById(R.id.tv_fix_status);
        heroStatusPill = findViewById(R.id.tv_hero_status_pill);
        liveName = findViewById(R.id.tv_live_name);
        liveBattery = findViewById(R.id.tv_live_battery);
        liveCodec = findViewById(R.id.tv_live_codec);
        statRate = findViewById(R.id.tv_stat_rate);
        statDepth = findViewById(R.id.tv_stat_depth);
        liveBitrate = findViewById(R.id.tv_live_bitrate);
        liveAdaptive = findViewById(R.id.tv_live_adaptive);
        liveSelectable = findViewById(R.id.tv_live_selectable);
        liveCodecChips = findViewById(R.id.live_codec_chips);
        miniRadar = findViewById(R.id.mini_radar);
        heroBackdrop = findViewById(R.id.hero_backdrop);
        heroAudioWave = findViewById(R.id.hero_audio_wave);
        swAuto = findViewById(R.id.sw_auto);
        spCodec = findViewById(R.id.sp_codec);
        spQuality = findViewById(R.id.sp_quality);
        tilCodec = findViewById(R.id.til_codec);
        tilQuality = findViewById(R.id.til_quality);

        applyExpressiveStyling();

        BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        btAdapter = bm != null ? bm.getAdapter() : null;
        pickerAdapter = new ArrayAdapter<>(
                this, R.layout.item_device_picker, android.R.id.text1);

        spCodec.setAdapter(new ArrayAdapter<>(
                this, R.layout.item_dropdown, android.R.id.text1,
                Config.codecDisplayLabels(this)));
        spQuality.setAdapter(new ArrayAdapter<>(
                this, R.layout.item_dropdown, android.R.id.text1, new String[0]));

        swAuto.setOnCheckedChangeListener((v, isChecked) -> {
            if (loadingUi) return;
            Config.setEnabled(this, isChecked);
            toast(getString(isChecked ? R.string.toast_auto_enabled : R.string.toast_auto_disabled));
        });
        spCodec.setOnItemClickListener((parent, view, position, id) -> {
            if (loadingUi) return;
            if (position < 0 || position >= Config.CODECS.length) return;
            String codecKey = Config.CODECS[position];
            Config.setCodecLabel(MainActivity.this, codecKey);
            String mac = Config.getActiveMac(this);
            if (mac != null) {
                Config.setDevicePreset(this, mac, codecKey,
                        Config.presetQuality(this, mac));
            }
            codecDropdownOpen = false;
            updateQualitySpinner();
            toast(getString(R.string.toast_codec_selected,
                    Config.codecDisplayLabel(this, codecKey)));
        });
        spQuality.setOnItemClickListener((parent, view, position, id) -> {
            if (loadingUi) return;
            String[] opts = Config.qualityOptionsFor(Config.getCodecLabel(this));
            if (position < 0 || position >= opts.length) return;
            String qKey = opts[position];
            Config.setQualityLabel(MainActivity.this, qKey);
            String mac = Config.getActiveMac(this);
            if (mac != null) {
                Config.setDevicePreset(this, mac,
                        Config.presetCodec(this, mac), qKey);
            }
            qualityDropdownOpen = false;
        });
        setupDropdownToggle(spCodec, tilCodec);
        setupDropdownToggle(spQuality, tilQuality);

        View.OnClickListener openRadar = v ->
                startActivity(new Intent(this, CodecInspectorActivity.class));
        View.OnClickListener openSettings = v ->
                startActivity(new Intent(this, ToolsActivity.class));

        findViewById(R.id.btn_top_radar).setOnClickListener(openRadar);
        findViewById(R.id.btn_top_settings).setOnClickListener(openSettings);
        miniRadar.setOnClickListener(openRadar);
        findViewById(R.id.btn_codec_inspector).setOnClickListener(openRadar);
        findViewById(R.id.btn_scan_devices).setOnClickListener(v -> showDevicePicker());
        findViewById(R.id.btn_manual_entry).setOnClickListener(v -> showManualEntry());
        findViewById(R.id.btn_remember_connected).setOnClickListener(v -> showConnectedDevices());
        findViewById(R.id.btn_tools).setOnClickListener(openSettings);

        loadConfigIntoUi();
        refreshFixStatus();
        miniRadar.setScanningState(CodecRadarView.STATE_SCANNING);
        ExpressiveUi.animateEntrance(findViewById(R.id.main_content_root), appliedExpressive);
    }

    private void applyExpressiveStyling() {
        boolean exp = appliedExpressive;

        MaterialCardView heroCard = findViewById(R.id.card_live_hero);
        MaterialCardView autoCard = findViewById(R.id.card_auto_switch);
        MaterialCardView profileCard = findViewById(R.id.card_codec_profile);
        MaterialCardView rememberedCard = findViewById(R.id.card_remembered_devices);
        MaterialCardView actionsCard = findViewById(R.id.card_device_actions);

        ExpressiveUi.applyCardShape(heroCard, 30f, 16f, exp);
        ExpressiveUi.applySegmentedShape(autoCard, 0, 2, exp);
        ExpressiveUi.applySegmentedShape(profileCard, 1, 2, exp);
        ExpressiveUi.applySegmentedShape(rememberedCard, 0, 2, exp);
        ExpressiveUi.applySegmentedShape(actionsCard, 1, 2, exp);

        ExpressiveUi.styleIconBadge(findViewById(R.id.badge_app_emblem),
                com.google.android.material.R.attr.colorPrimaryContainer, exp);
        ExpressiveUi.styleIconBadge(findViewById(R.id.badge_auto_switch),
                com.google.android.material.R.attr.colorSecondaryContainer, exp);
        ExpressiveUi.styleIconBadge(findViewById(R.id.badge_profile_tune),
                com.google.android.material.R.attr.colorTertiaryContainer, exp);
        ExpressiveUi.styleIconBadge(findViewById(R.id.badge_my_earbuds),
                com.google.android.material.R.attr.colorPrimaryContainer, exp);

        ExpressiveUi.stylePill(heroStatusPill, androidx.appcompat.R.attr.colorPrimary);

        int surfaceGlass = ColorUtils.setAlphaComponent(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface, 0xFFFFFFFF),
                exp ? 128 : 96);
        styleHeroTile(findViewById(R.id.tile_stat_rate), surfaceGlass, exp ? 16f : 10f);
        styleHeroTile(findViewById(R.id.tile_stat_depth), surfaceGlass, exp ? 16f : 10f);
        styleHeroTile(findViewById(R.id.tile_stat_bitrate), surfaceGlass, exp ? 16f : 10f);
        styleHeroTile(liveBattery, surfaceGlass, 999f);

        heroBackdrop.setExpressiveMode(exp);
        miniRadar.setExpressiveMode(exp);

        ExpressiveUi.attachSpringPress(findViewById(R.id.btn_codec_inspector), exp);
        ExpressiveUi.attachSpringPress(findViewById(R.id.btn_remember_connected), exp);
        ExpressiveUi.attachSpringPress(findViewById(R.id.btn_tools), exp);
        ExpressiveUi.attachSpringPress(miniRadar, exp);
    }

    private void styleHeroTile(View v, int color, float radiusDp) {
        if (v == null) return;
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(color);
        gd.setCornerRadius(ExpressiveUi.dp(this, radiusDp));
        v.setBackground(gd);
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean curExpressive = Config.isExpressiveUi(this);
        if ((appliedLanguage != null && !appliedLanguage.equals(LocaleHelper.getLanguage(this)))
                || appliedExpressive != curExpressive) {
            recreate();
            return;
        }
        loadConfigIntoUi();
        renderRememberedDevices();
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
    }

    // ---------- Config UI ----------

    private void loadConfigIntoUi() {
        loadingUi = true;
        swAuto.setChecked(Config.isEnabled(this));
        int ci = indexOf(Config.CODECS, Config.getCodecLabel(this));
        if (ci < 0) ci = indexOf(Config.CODECS, Config.CODEC_CUSTOM);
        spCodec.setText(Config.codecDisplayLabel(this, Config.CODECS[ci]), false);
        updateQualitySpinner();
        loadingUi = false;
    }

    private void updateQualitySpinner() {
        String codec = Config.getCodecLabel(this);
        String[] opts = Config.qualityOptionsFor(codec);
        String[] displayOpts = Config.qualityDisplayLabelsFor(this, codec);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                this, R.layout.item_dropdown, android.R.id.text1, displayOpts);
        spQuality.setAdapter(adapter);
        if (opts.length == 0) {
            spQuality.setText(getString(R.string.quality_none_available), false);
            spQuality.setEnabled(false);
        } else {
            spQuality.setEnabled(true);
            String cur = Config.getQualityLabel(this);
            int qi = indexOf(opts, cur);
            spQuality.setText(displayOpts[qi < 0 ? 0 : qi], false);
        }
    }

    private void showCodecDropdown() {
        fitDropDownBelow(spCodec);
        spCodec.showDropDown();
        codecDropdownOpen = true;
    }

    private void dismissCodecDropdown() {
        spCodec.dismissDropDown();
        codecDropdownOpen = false;
    }

    private void showQualityDropdown() {
        fitDropDownBelow(spQuality);
        spQuality.showDropDown();
        qualityDropdownOpen = true;
    }

    private void dismissQualityDropdown() {
        spQuality.dismissDropDown();
        qualityDropdownOpen = false;
    }

    private void setupDropdownToggle(MaterialAutoCompleteTextView v,
                                     TextInputLayout til) {
        v.setThreshold(0);
        final boolean[] gestureStartedOpen = {false};
        Runnable closeIfOpen = () -> {
            if (v == spCodec) dismissCodecDropdown();
            else dismissQualityDropdown();
        };
        Runnable openIfClosed = () -> {
            if (v == spCodec) showCodecDropdown();
            else if (v.isEnabled()) showQualityDropdown();
        };
        v.setOnTouchListener((view, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                gestureStartedOpen[0] = v == spCodec ? codecDropdownOpen : qualityDropdownOpen;
            } else if (action == MotionEvent.ACTION_UP) {
                if (gestureStartedOpen[0]) closeIfOpen.run();
                else openIfClosed.run();
            }
            return true;
        });
        View endIcon = getEndIconView(til);
        if (endIcon != null) {
            endIcon.setOnTouchListener((view, event) -> {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    gestureStartedOpen[0] = v == spCodec ? codecDropdownOpen : qualityDropdownOpen;
                } else if (action == MotionEvent.ACTION_UP) {
                    if (gestureStartedOpen[0]) closeIfOpen.run();
                    else openIfClosed.run();
                }
                return true;
            });
        }
        v.setOnClickListener(ignored -> {
            if (v == spCodec) {
                if (codecDropdownOpen) dismissCodecDropdown();
                else showCodecDropdown();
            } else if (v.isEnabled()) {
                if (qualityDropdownOpen) dismissQualityDropdown();
                else showQualityDropdown();
            }
        });
        til.setEndIconOnClickListener(ignored -> {
            if (til == tilCodec) {
                if (codecDropdownOpen) dismissCodecDropdown();
                else showCodecDropdown();
            } else if (v.isEnabled()) {
                if (qualityDropdownOpen) dismissQualityDropdown();
                else showQualityDropdown();
            }
        });
        v.setOnDismissListener(() -> {
            if (v == spCodec) codecDropdownOpen = false;
            else qualityDropdownOpen = false;
        });
    }

    private View getEndIconView(TextInputLayout til) {
        try {
            java.lang.reflect.Method m = TextInputLayout.class
                    .getDeclaredMethod("getEndIconView");
            m.setAccessible(true);
            return (View) m.invoke(til);
        } catch (Throwable t) {
            return null;
        }
    }

    private void fitDropDownBelow(MaterialAutoCompleteTextView v) {
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        int fieldBottom = loc[1] + v.getHeight();
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int bottomInset = 0;
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(v);
        if (insets != null) {
            bottomInset = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom;
        }
        int below = screenH - bottomInset - fieldBottom;
        if (below > 0) {
            v.setDropDownHeight(Math.max(below - 8, 1));
            v.setDropDownVerticalOffset(0);
        }
    }

    private int indexOf(String[] arr, String v) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i].equals(v)) return i;
        }
        return -1;
    }

    // ---------- Saved Devices ----------

    private void renderRememberedDevices() {
        rememberedList.removeAllViews();
        List<JSONObject> list = Config.rememberedList(this);
        SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.US);
        String activeMac = Config.getActiveMac(this);

        int activeBg = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorSecondaryContainer, 0xFFE8DEF8);
        int idleBg = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFFECE6F0);
        int onSecondary = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorOnSecondaryContainer, 0xFF1D192B);
        int onSurfaceVar = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF49454F);

        for (int i = 0; i < list.size(); i++) {
            JSONObject o = list.get(i);
            String name = o.optString("name");
            String mac = o.optString("mac");
            long ts = o.optLong("ts");
            boolean active = mac.equalsIgnoreCase(activeMac);

            MaterialCardView rowCard = new MaterialCardView(this);
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cardLp.bottomMargin = ExpressiveUi.dpInt(this, i == list.size() - 1 ? 0 : 6);
            rowCard.setLayoutParams(cardLp);
            rowCard.setCardElevation(0);
            rowCard.setStrokeWidth(0);
            rowCard.setCardBackgroundColor(active ? activeBg : idleBg);
            ExpressiveUi.applySegmentedShape(rowCard, i, list.size(), appliedExpressive);
            rowCard.setClickable(true);
            rowCard.setFocusable(true);
            rowCard.setOnClickListener(v -> selectRememberedDevice(mac));
            ExpressiveUi.attachSpringPress(rowCard, appliedExpressive);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int padH = ExpressiveUi.dpInt(this, 14);
            int padV = ExpressiveUi.dpInt(this, 12);
            row.setPadding(padH, padV, ExpressiveUi.dpInt(this, 6), padV);

            ImageView icon = new ImageView(this);
            icon.setImageResource(R.drawable.ic_headphones);
            icon.setImageTintList(ColorStateList.valueOf(active ? onSecondary : onSurfaceVar));
            LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                    ExpressiveUi.dpInt(this, 20), ExpressiveUi.dpInt(this, 20));
            iconLp.rightMargin = ExpressiveUi.dpInt(this, 12);
            row.addView(icon, iconLp);

            LinearLayout textCol = new LinearLayout(this);
            textCol.setOrientation(LinearLayout.VERTICAL);

            TextView titleTv = new TextView(this);
            String displayName = name.isEmpty() ? getString(R.string.unnamed_device) : name;
            String activeSuffix = active ? getString(R.string.active_preset_suffix) : "";
            titleTv.setText(displayName + activeSuffix);
            titleTv.setTextSize(14);
            titleTv.setTypeface(null, android.graphics.Typeface.BOLD);
            textCol.addView(titleTv);

            TextView subTv = new TextView(this);
            String detectedCodecs = o.optString("detected_codecs", "");
            StringBuilder subText = new StringBuilder();
            subText.append(getString(R.string.remembered_at_format, mac, fmt.format(new Date(ts))));
            if (!detectedCodecs.isEmpty()) {
                subText.append("\n").append(getString(R.string.remembered_codecs_format, detectedCodecs));
            }
            subTv.setText(subText.toString());
            subTv.setTextSize(12);
            subTv.setTextColor(active ? onSecondary : onSurfaceVar);
            subTv.setPadding(0, ExpressiveUi.dpInt(this, 2), 0, 0);
            textCol.addView(subTv);

            row.addView(textCol, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            ImageButton del = new ImageButton(this);
            del.setImageResource(R.drawable.ic_close);
            del.setBackground(null);
            del.setImageTintList(ColorStateList.valueOf(onSurfaceVar));
            del.setContentDescription(getString(R.string.cd_remove_remembered));
            int btnSize = ExpressiveUi.dpInt(this, 48);
            del.setOnClickListener(v -> confirmRemove(mac));
            row.addView(del, new LinearLayout.LayoutParams(btnSize, btnSize));

            rowCard.addView(row);
            rememberedList.addView(rowCard);
        }
        if (list.isEmpty()) {
            TextView tv = new TextView(this);
            tv.setText(getString(R.string.empty_remembered_devices));
            tv.setTextSize(13);
            tv.setTextColor(onSurfaceVar);
            tv.setPadding(ExpressiveUi.dpInt(this, 4), ExpressiveUi.dpInt(this, 6),
                    ExpressiveUi.dpInt(this, 4), ExpressiveUi.dpInt(this, 6));
            rememberedList.addView(tv);
        }
    }

    private void selectRememberedDevice(String mac) {
        if (mac == null) return;
        String active = Config.getActiveMac(this);
        if (mac.equalsIgnoreCase(active)) {
            Config.setActiveMac(this, null);
            renderRememberedDevices();
            toast(getString(R.string.toast_switched_global_profile));
            return;
        }
        Config.setActiveMac(this, mac);
        String codec = Config.presetCodec(this, mac);
        String quality = Config.presetQuality(this, mac);
        if (codec == null && quality == null) {
            codec = Config.getCodecLabel(this);
            quality = Config.getQualityLabel(this);
            Config.setDevicePreset(this, mac, codec, quality);
        }
        loadingUi = true;
        if (codec != null) {
            Config.setCodecLabel(this, codec);
            spCodec.setText(Config.codecDisplayLabel(this, codec), false);
        }
        if (quality != null) {
            Config.setQualityLabel(this, quality);
        }
        updateQualitySpinner();
        loadingUi = false;
        renderRememberedDevices();
        toast(getString(R.string.toast_switched_device_preset));
    }

    private void confirmRemove(String mac) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_remove_title)
                .setMessage(getString(R.string.dialog_remove_message, mac))
                .setPositiveButton(R.string.btn_remove, (d, w) -> {
                    Config.removeRemembered(this, mac);
                    renderRememberedDevices();
                    toast(getString(R.string.toast_removed, mac));
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private void showConnectedDevices() {
        if (btAdapter == null) {
            toast(getString(R.string.toast_bt_unsupported));
            return;
        }
        if (!btAdapter.isEnabled()) {
            toast(getString(R.string.toast_bt_turn_on));
            return;
        }
        if (!hasBtPermissions()) {
            toast(getString(R.string.toast_bt_perm_required));
            requestBtPermissions();
            return;
        }
        final List<BluetoothDevice> found = new ArrayList<>();
        final Map<String, BluetoothDevice> seen = new LinkedHashMap<>();
        final boolean[] done = {false};
        final Runnable[] connectedTimeout = {null};
        try {
            BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
            if (bm != null) {
                addDevices(bm.getConnectedDevices(BluetoothProfile.A2DP), seen, found);
                addDevices(bm.getConnectedDevices(BluetoothProfile.HEADSET), seen, found);
            }
        } catch (Throwable ignored) {
        }
        if (!seen.isEmpty()) {
            showConnectedDialog(found, false);
            return;
        }
        final Runnable finish = () -> {
            if (done[0]) return;
            done[0] = true;
            if (connectedTimeout[0] != null) ui.removeCallbacks(connectedTimeout[0]);
            if (seen.isEmpty()) {
                try {
                    for (BluetoothDevice d : btAdapter.getBondedDevices()) {
                        if (d != null && d.getAddress() != null
                                && !seen.containsKey(d.getAddress())) {
                            seen.put(d.getAddress(), d);
                            found.add(d);
                        }
                    }
                } catch (SecurityException ignored) {
                }
                if (found.isEmpty()) {
                    toast(getString(R.string.toast_no_devices_to_remember));
                    return;
                }
                showConnectedDialog(found, true);
            } else {
                showConnectedDialog(found, false);
            }
        };
        final int[] pending = {2};
        BluetoothProfile.ServiceListener listener = new BluetoothProfile.ServiceListener() {
            @Override
            public void onServiceConnected(int profile, BluetoothProfile proxy) {
                if (proxy != null) {
                    try {
                        List<BluetoothDevice> list = null;
                        if (profile == BluetoothProfile.A2DP) {
                            list = ((BluetoothA2dp) proxy).getConnectedDevices();
                        } else if (profile == BluetoothProfile.HEADSET) {
                            list = ((BluetoothHeadset) proxy).getConnectedDevices();
                        }
                        if (list != null) {
                            for (BluetoothDevice d : list) {
                                if (d != null && d.getAddress() != null
                                        && !seen.containsKey(d.getAddress())) {
                                    seen.put(d.getAddress(), d);
                                    found.add(d);
                                }
                            }
                        }
                        if (list == null || list.isEmpty()) {
                            for (BluetoothDevice d : btAdapter.getBondedDevices()) {
                                if (d == null || d.getAddress() == null) continue;
                                boolean connected = false;
                                if (profile == BluetoothProfile.A2DP) {
                                    connected = ((BluetoothA2dp) proxy)
                                            .getConnectionState(d) == BluetoothProfile.STATE_CONNECTED;
                                } else if (profile == BluetoothProfile.HEADSET) {
                                    connected = ((BluetoothHeadset) proxy)
                                            .getConnectionState(d) == BluetoothProfile.STATE_CONNECTED;
                                }
                                if (connected && !seen.containsKey(d.getAddress())) {
                                    seen.put(d.getAddress(), d);
                                    found.add(d);
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        btAdapter.closeProfileProxy(profile, proxy);
                    } catch (Throwable ignored) {
                    }
                }
                if (--pending[0] <= 0) finish.run();
            }

            @Override
            public void onServiceDisconnected(int profile) {
                if (--pending[0] <= 0) finish.run();
            }
        };
        try {
            btAdapter.getProfileProxy(this, listener, BluetoothProfile.A2DP);
            btAdapter.getProfileProxy(this, listener, BluetoothProfile.HEADSET);
        } catch (Throwable t) {
            finish.run();
        }
        connectedTimeout[0] = finish;
        ui.postDelayed(connectedTimeout[0], 6000);
    }

    private void addDevices(List<BluetoothDevice> list,
                            Map<String, BluetoothDevice> seen,
                            List<BluetoothDevice> found) {
        if (list == null) return;
        for (BluetoothDevice d : list) {
            if (d != null && d.getAddress() != null && !seen.containsKey(d.getAddress())) {
                seen.put(d.getAddress(), d);
                found.add(d);
            }
        }
    }

    private void showConnectedDialog(List<BluetoothDevice> devices, boolean fallback) {
        String[] labels = new String[devices.size()];
        for (int i = 0; i < devices.size(); i++) labels[i] = deviceLabel(devices.get(i));
        new MaterialAlertDialogBuilder(this)
                .setTitle(fallback ? R.string.dialog_paired_devices_fallback
                        : R.string.dialog_connected_devices)
                .setItems(labels, (d, w) -> {
                    BluetoothDevice dev = devices.get(w);
                    Config.rememberDevice(this, dev);
                    renderRememberedDevices();
                    toast(getString(R.string.toast_remembered, deviceLabel(dev)));
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    // ---------- Scan / Manual Entry ----------

    private List<String> neededPermissions() {
        List<String> perms = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN);
            perms.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        perms.add(Manifest.permission.ACCESS_FINE_LOCATION);
        return perms;
    }

    private boolean hasBtPermissions() {
        for (String p : neededPermissions()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    private void requestBtPermissions() {
        requestPermissions(neededPermissions().toArray(new String[0]), REQ_BT_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BT_PERMS) {
            boolean ok = grantResults.length > 0;
            for (int r : grantResults) ok = ok && r == PackageManager.PERMISSION_GRANTED;
            toast(getString(ok ? R.string.toast_bt_perm_granted : R.string.toast_bt_perm_denied));
        }
    }

    private void showDevicePicker() {
        if (btAdapter == null) {
            toast(getString(R.string.toast_bt_unsupported));
            return;
        }
        if (!btAdapter.isEnabled()) {
            toast(getString(R.string.toast_bt_turn_on));
            return;
        }
        if (!hasBtPermissions()) {
            toast(getString(R.string.toast_bt_perm_required));
            requestBtPermissions();
            return;
        }
        pickerDevices.clear();
        pickerSeen.clear();
        pickerAdapter.clear();
        try {
            Set<BluetoothDevice> bonded = btAdapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    if (d != null && d.getAddress() != null && !pickerSeen.containsKey(d.getAddress())) {
                        pickerSeen.put(d.getAddress(), d);
                        pickerDevices.add(d);
                        pickerAdapter.add(deviceLabel(d));
                    }
                }
            }
        } catch (SecurityException e) {
            toast(getString(R.string.toast_no_bt_connect_perm));
            return;
        }

        androidx.appcompat.app.AlertDialog dlg = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_pick_earbuds_scanning)
                .setNegativeButton(R.string.btn_cancel, null)
                .setAdapter(pickerAdapter, (d, pos) -> {
                    if (pos >= 0 && pos < pickerDevices.size()) {
                        Config.rememberDevice(this, pickerDevices.get(pos));
                        renderRememberedDevices();
                        toast(getString(R.string.toast_remembered,
                                deviceLabel(pickerDevices.get(pos))));
                    }
                })
                .create();
        dlg.setOnDismissListener(d -> {
            try {
                btAdapter.cancelDiscovery();
            } catch (Throwable ignored) {
            }
            try {
                unregisterReceiver(discoveryReceiver);
            } catch (Throwable ignored) {
            }
        });
        dlg.show();
        try {
            ContextCompat.registerReceiver(this, discoveryReceiver,
                    new IntentFilter(BluetoothDevice.ACTION_FOUND),
                    ContextCompat.RECEIVER_NOT_EXPORTED);
        } catch (Throwable t) {
            Log.w(TAG, "Failed to register discovery receiver", t);
        }
        try {
            btAdapter.startDiscovery();
        } catch (SecurityException e) {
            toast(getString(R.string.toast_no_bt_scan_perm));
        } catch (Throwable t) {
            Log.w(TAG, "startDiscovery failed", t);
        }
    }

    private void showManualEntry() {
        View dialogView = getLayoutInflater().inflate(
                R.layout.dialog_manual_entry, null);
        EditText input = dialogView.findViewById(R.id.et_manual_mac);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_manual_entry_title)
                .setMessage(R.string.dialog_manual_entry_message)
                .setView(dialogView)
                .setPositiveButton(R.string.btn_ok, (d, w) -> {
                    String mac = Config.normalizeMac(input.getText().toString());
                    if (mac == null) {
                        toast(getString(R.string.toast_invalid_mac_example));
                        return;
                    }
                    BluetoothDevice dev = null;
                    try {
                        dev = btAdapter.getRemoteDevice(mac);
                    } catch (Throwable ignored) {
                    }
                    if (dev == null) {
                        toast(getString(R.string.toast_device_unrecognized));
                        return;
                    }
                    Config.rememberDevice(this, dev);
                    renderRememberedDevices();
                    toast(getString(R.string.toast_remembered, mac));
                })
                .setNegativeButton(R.string.btn_cancel, null)
                .show();
    }

    private String deviceLabel(BluetoothDevice d) {
        String name = null;
        try {
            name = d.getName();
        } catch (Throwable ignored) {
        }
        return (name == null || name.isEmpty() ? getString(R.string.unnamed_device) : name)
                + "\n" + d.getAddress();
    }

    // ---------- Permissions & Live Status ----------

    private void refreshLive() {
        DirectorCore.get(this).requestStatus(sn -> ui.post(() -> {
            if (isDestroyed() || isFinishing()) return;
            if (!sn.error.isEmpty()) {
                heroStatusPill.setText(R.string.hero_badge_standby);
                liveCodec.setText(R.string.hero_codec_idle);
                liveName.setText(sn.error);
                liveBattery.setVisibility(View.GONE);
                statRate.setText("—");
                statDepth.setText("—");
                liveBitrate.setText("—");
                liveAdaptive.setVisibility(View.GONE);
                liveSelectable.setText(getString(R.string.live_selectable_empty));
                liveSelectable.setVisibility(View.VISIBLE);
                liveCodecChips.setVisibility(View.GONE);
                lastCodecChipsKey = "";
                miniRadar.setScanningState(CodecRadarView.STATE_IDLE);
                heroBackdrop.setLiveActive(false);
                heroAudioWave.setActive(false);
                return;
            }

            heroStatusPill.setText(R.string.hero_badge_live);
            liveCodec.setText(sn.codec.isEmpty() ? "—" : sn.codec);
            liveName.setText(getString(R.string.live_earbuds_format, sn.name, sn.mac));
            if (sn.batteryLevel >= 0) {
                liveBattery.setText(getString(R.string.live_battery_format, sn.batteryLevel));
                liveBattery.setVisibility(View.VISIBLE);
            } else {
                liveBattery.setVisibility(View.GONE);
            }

            statRate.setText(sn.rate.isEmpty() ? "—" : sn.rate);
            statDepth.setText(sn.bits.isEmpty() ? "—" : sn.bits);
            liveBitrate.setText(sn.bitrate.isEmpty() ? "—" : sn.bitrate);

            if (!sn.adaptive.isEmpty()) {
                liveAdaptive.setText(sn.adaptive);
                liveAdaptive.setVisibility(View.VISIBLE);
            } else {
                liveAdaptive.setVisibility(View.GONE);
            }

            miniRadar.setScanningState(CodecRadarView.STATE_CONNECTED);
            heroBackdrop.setLiveActive(true);
            heroAudioWave.setActive(true);

            liveSelectable.setText(getString(R.string.live_selectable_format,
                    sn.selectable.isEmpty() ? "—" : sn.selectable));

            if (sn.supportedCodecs != null && !sn.supportedCodecs.isEmpty()) {
                liveSelectable.setVisibility(View.GONE);
                liveCodecChips.setVisibility(View.VISIBLE);
                String chipsKey = sn.codec + "|" + sn.supportedCodecs;
                if (!chipsKey.equals(lastCodecChipsKey)) {
                    lastCodecChipsKey = chipsKey;
                    renderLiveCodecChips(sn.supportedCodecs, sn.codec);
                }
            } else {
                liveSelectable.setVisibility(View.VISIBLE);
                liveCodecChips.setVisibility(View.GONE);
                lastCodecChipsKey = "";
            }
        }));
    }

    private void renderLiveCodecChips(List<String> codecs, String activeCodec) {
        liveCodecChips.removeAllViews();
        int primary = MaterialColors.getColor(
                this, androidx.appcompat.R.attr.colorPrimary, 0xFF6750A4);
        int onPrimary = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnPrimary, 0xFFFFFFFF);
        int surfaceGlass = ColorUtils.setAlphaComponent(
                MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface, 0xFFFFFFFF),
                175);
        int onSurface = MaterialColors.getColor(
                this, com.google.android.material.R.attr.colorOnSurface, 0xFF1D1B20);

        for (String name : codecs) {
            Chip chip = new Chip(this);
            boolean isActive = name.equalsIgnoreCase(activeCodec);
            chip.setText(isActive ? name + " ✓" : name);
            chip.setCheckable(false);
            chip.setClickable(true);
            chip.setEnsureMinTouchTargetSize(false);
            chip.setChipStrokeWidth(0f);
            chip.setChipBackgroundColor(ColorStateList.valueOf(isActive ? primary : surfaceGlass));
            chip.setTextColor(isActive ? onPrimary : onSurface);
            chip.setOnClickListener(v ->
                    startActivity(new Intent(this, CodecInspectorActivity.class)));
            liveCodecChips.addView(chip);
        }
    }

    private void refreshFixStatus() {
        String state = getString(Config.isEnabled(this) ? R.string.state_on : R.string.state_off);
        fixStatus.setText(getString(R.string.status_auto_fix_format,
                state, DirectorCore.lastLog(this)));
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
