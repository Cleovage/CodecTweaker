package com.lhdcprobe;

import android.Manifest;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothCodecConfig;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.lang.reflect.Field;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;

/**
 * Codec direction experiment activity: tests A2DP codec preferences, ACL/A2DP timelines,
 * and optional codec toggles.
 */
public class CodecDirectorActivity extends AppCompatActivity {

    private static final String TAG = "LHDCDirector";

    private static final String ACTION_CODEC_CONFIG_CHANGED =
            "android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED";
    private static final String EXTRA_CODEC_STATUS =
            "android.bluetooth.a2dp.extra.CODEC_STATUS";

    private static final int OPTIONAL_CODECS_PREF_DISABLED = 0;
    private static final int OPTIONAL_CODECS_PREF_ENABLED = 1;

    private static final long POLL_MS = 200;
    private static final long POLL_TOTAL_MS = 25000;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService apiExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService watchExecutor = Executors.newSingleThreadExecutor();
    private final List<String> logs = new ArrayList<>();

    private BluetoothAdapter adapter;
    private volatile BluetoothA2dp a2dp;
    private BluetoothDevice watchDevice;

    private Object shizukuService;
    private Field mServiceField;

    private EditText addrEdit;
    private EditText codecTypeEdit;
    private EditText specific1Edit;
    private TextView logView;
    private ScrollView logScroll;
    private TextView watchStatus;

    private static final int MODE_IDLE = 0;
    private static final int MODE_OBSERVE = 1;
    private static final int MODE_WRITE_AT_ACL = 2;
    private volatile int watchMode = MODE_IDLE;
    private volatile long watchGen;
    private volatile long watchStart;
    private volatile long tAcl;
    private volatile long tA2dp;
    private int lastReportedCodec = Integer.MIN_VALUE;
    private final List<String> timeline = new ArrayList<>();

    private BroadcastReceiver btReceiver;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        androidx.activity.EdgeToEdge.enable(this);
        buildUi();

        BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
        fillConnectedDevice();
        registerBtReceiver();
    }

    @Override
    protected void onDestroy() {
        watchMode = MODE_IDLE;
        watchGen++;
        if (btReceiver != null) {
            try {
                unregisterReceiver(btReceiver);
            } catch (Exception ignored) {
            }
        }
        super.onDestroy();
    }

    // ---------- UI ----------

    private Button addButton(LinearLayout root, int textRes, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(textRes);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        root.addView(b);
        return b;
    }

    private EditText addEdit(LinearLayout root, int hintRes, String value) {
        EditText e = new EditText(this);
        e.setHint(hintRes);
        e.setText(value);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        e.setSingleLine();
        root.addView(e);
        return e;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(14);
        root.setPadding(p, p, p, p);
        scroll.addView(root);
        setContentView(scroll);

        TextView title = new TextView(this);
        title.setText(R.string.director_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        root.addView(title);

        addrEdit = addEdit(root, R.string.director_hint_mac, "");
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        codecTypeEdit = addEdit(row, R.string.director_hint_codec_type, "13");
        codecTypeEdit.setLayoutParams(lp);
        specific1Edit = addEdit(row, R.string.director_hint_s1, "7");
        specific1Edit.setLayoutParams(lp);
        root.addView(row);

        addButton(root, R.string.director_btn_1, v -> fillConnectedDevice());
        addButton(root, R.string.director_btn_1b, v -> cdmAssociate());
        addButton(root, R.string.director_btn_2, v -> api(this::readStatus));
        addButton(root, R.string.director_btn_3, v -> api(() ->
                writePreference(buildConfig(false))));
        addButton(root, R.string.director_btn_3b, v -> api(() ->
                writePreference(buildHyperOsConfig())));
        addButton(root, R.string.director_btn_4, v -> api(() ->
                writePreference(buildConfig(true))));
        addButton(root, R.string.director_btn_5, v -> startWatch(MODE_OBSERVE));
        addButton(root, R.string.director_btn_6, v -> startWatch(MODE_WRITE_AT_ACL));
        addButton(root, R.string.director_btn_7, v -> api(this::readOptionalCodecs));
        addButton(root, R.string.director_btn_8, v ->
                api(() -> setOptionalCodecs(OPTIONAL_CODECS_PREF_DISABLED)));
        addButton(root, R.string.director_btn_9, v ->
                api(() -> setOptionalCodecs(OPTIONAL_CODECS_PREF_ENABLED)));
        addButton(root, R.string.btn_copy_log, v -> copyLog());

        watchStatus = new TextView(this);
        watchStatus.setText(R.string.director_watch_idle);
        watchStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        root.addView(watchStatus);

        logView = new TextView(this);
        logView.setBackgroundResource(R.drawable.bg_log);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        logView.setTextIsSelectable(true);
        logScroll = new ScrollView(this);
        logScroll.addView(logView);
        LinearLayout.LayoutParams lpp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(320));
        lpp.topMargin = dp(8);
        logScroll.setLayoutParams(lpp);
        root.addView(logScroll);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    // ---------- Bluetooth Basics ----------

    private boolean btReady() {
        if (adapter == null || !adapter.isEnabled()) {
            toast(getString(R.string.toast_bt_turn_on));
            return false;
        }
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 1);
            toast(getString(R.string.toast_bt_perm_required));
            return false;
        }
        return true;
    }

    private BluetoothDevice device() {
        String addr = normalize(addrEdit.getText().toString());
        if (addr == null) {
            toast(getString(R.string.director_toast_invalid_mac));
            return null;
        }
        return adapter.getRemoteDevice(addr);
    }

    private void fillConnectedDevice() {
        if (!btReady()) return;
        if (a2dp != null) {
            List<BluetoothDevice> list = a2dp.getConnectedDevices();
            if (!list.isEmpty()) {
                addrEdit.setText(list.get(0).getAddress());
                log(getString(R.string.director_log_filled_dev, list.get(0).getAddress()));
            } else {
                log(getString(R.string.director_log_no_connected_a2dp));
            }
            return;
        }
        adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
            @Override
            public void onServiceConnected(int profile, BluetoothProfile proxy) {
                if (profile != BluetoothProfile.A2DP) return;
                a2dp = (BluetoothA2dp) proxy;
                ui.post(() -> fillConnectedDevice());
            }

            @Override
            public void onServiceDisconnected(int profile) {
                a2dp = null;
            }
        }, BluetoothProfile.A2DP);
    }

    private void cdmAssociate() {
        if (!btReady()) return;
        BluetoothDevice device = device();
        if (device == null) return;
        android.companion.CompanionDeviceManager cdm =
                (android.companion.CompanionDeviceManager)
                        getSystemService(Context.COMPANION_DEVICE_SERVICE);
        if (cdm == null) {
            log(getString(R.string.diag_log_cdm_unsupported));
            return;
        }
        log(getString(R.string.director_log_cdm_count, cdm.getAssociations().size()));
        android.companion.AssociationRequest request =
                new android.companion.AssociationRequest.Builder()
                        .addDeviceFilter(new android.companion.BluetoothDeviceFilter.Builder()
                                .setAddress(device.getAddress())
                                .build())
                        .build();
        log(getString(R.string.director_log_cdm_start, device.getAddress()));
        try {
            cdm.associate(request, new android.companion.CompanionDeviceManager.Callback() {
                @Override
                public void onAssociationCreated(android.companion.AssociationInfo info) {
                    log(getString(R.string.director_log_cdm_ok, info.getId()));
                }

                @Override
                public void onFailure(CharSequence error) {
                    log(getString(R.string.diag_log_cdm_fail, String.valueOf(error)));
                }
            }, new Handler(Looper.getMainLooper()));
        } catch (Throwable t) {
            log(getString(R.string.diag_log_cdm_err, chain(t)));
        }
    }

    private static String normalize(String raw) {
        if (raw == null) return null;
        String s = raw.trim().replace(":", "").replace("-", "").replace(" ", "")
                .toUpperCase(Locale.US);
        if (s.length() != 12) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            if (i > 0) sb.append(':');
            sb.append(s, i * 2, i * 2 + 2);
        }
        return sb.toString();
    }

    // ---------- Hidden API Calls ----------

    private Field findServiceField() throws Exception {
        if (mServiceField != null) return mServiceField;
        for (Field f : HiddenApiBypass.getInstanceFields(BluetoothA2dp.class)) {
            if ("mService".equals(f.getName())) {
                f.setAccessible(true);
                mServiceField = f;
                break;
            }
        }
        if (mServiceField == null) {
            throw new IllegalStateException(getString(R.string.diag_err_no_mservice));
        }
        return mServiceField;
    }

    private Object wrapShizukuService() throws Exception {
        if (shizukuService != null) return shizukuService;
        Object raw = findServiceField().get(a2dp);
        Class<?> iface = raw.getClass().getInterfaces()[0];
        IBinder binder = new ShizukuBinderWrapper(((IInterface) raw).asBinder());
        Class<?> stub = Class.forName(iface.getName() + "$Stub");
        shizukuService = HiddenApiBypass.invoke(stub, null, "asInterface", binder);
        return shizukuService;
    }

    private boolean invokeA2dp(String resultMarker, Invokable call) throws Exception {
        Field f = findServiceField();
        try {
            call.run(a2dp);
            log(getString(R.string.director_log_direct_ok, resultMarker));
            return true;
        } catch (Throwable directErr) {
            if (!Shizuku.pingBinder()) {
                log(getString(R.string.director_log_direct_fail_no_shizuku,
                        resultMarker, chain(directErr)));
                return false;
            }
            Object orig = f.get(a2dp);
            try {
                f.set(a2dp, wrapShizukuService());
                call.run(a2dp);
                log(getString(R.string.director_log_shizuku_ok, resultMarker));
                return true;
            } catch (Throwable shizukuErr) {
                log(getString(R.string.director_log_both_fail,
                        resultMarker, chain(directErr), chain(shizukuErr)));
                return false;
            } finally {
                f.set(a2dp, orig);
            }
        }
    }

    private static String chain(Throwable t) {
        StringBuilder sb = new StringBuilder();
        Throwable x = t;
        int depth = 0;
        while (x != null && depth < 4) {
            if (depth > 0) sb.append(" ← ");
            String cls = x.getClass().getSimpleName();
            sb.append(cls).append(": ").append(x.getMessage());
            if (x.getCause() == x) break;
            x = x.getCause();
            depth++;
        }
        return sb.toString();
    }

    private interface Invokable {
        void run(BluetoothA2dp proxy) throws Exception;
    }

    // ---------- Experiment Actions ----------

    private BluetoothCodecConfig buildConfig(boolean wideMask) {
        int codecType = parse(codecTypeEdit, 13);
        long specific1 = parse(specific1Edit, 7);
        int sampleRate = wideMask
                ? BluetoothCodecConfig.SAMPLE_RATE_44100
                | BluetoothCodecConfig.SAMPLE_RATE_48000
                | BluetoothCodecConfig.SAMPLE_RATE_88200
                | BluetoothCodecConfig.SAMPLE_RATE_96000
                : BluetoothCodecConfig.SAMPLE_RATE_96000;
        int bits = wideMask
                ? BluetoothCodecConfig.BITS_PER_SAMPLE_16
                | BluetoothCodecConfig.BITS_PER_SAMPLE_24
                | BluetoothCodecConfig.BITS_PER_SAMPLE_32
                : BluetoothCodecConfig.BITS_PER_SAMPLE_24;
        return new BluetoothCodecConfig.Builder()
                .setCodecType(codecType)
                .setCodecPriority(BluetoothCodecConfig.CODEC_PRIORITY_HIGHEST)
                .setSampleRate(sampleRate)
                .setBitsPerSample(bits)
                .setChannelMode(BluetoothCodecConfig.CHANNEL_MODE_STEREO)
                .setCodecSpecific1(specific1)
                .build();
    }

    private BluetoothCodecConfig buildHyperOsConfig() {
        return new BluetoothCodecConfig.Builder()
                .setCodecType(parse(codecTypeEdit, 13))
                .setCodecPriority(1000000)
                .setSampleRate(BluetoothCodecConfig.SAMPLE_RATE_48000)
                .setBitsPerSample(BluetoothCodecConfig.BITS_PER_SAMPLE_24)
                .setChannelMode(BluetoothCodecConfig.CHANNEL_MODE_STEREO)
                .setCodecSpecific1(0x8003L)
                .build();
    }

    private static int parse(EditText e, int fallback) {
        try {
            return Integer.parseInt(e.getText().toString().trim());
        } catch (Exception ex) {
            return fallback;
        }
    }

    private boolean ensureProxy() {
        if (a2dp == null) {
            fillConnectedDevice();
            log(getString(R.string.director_log_proxy_not_ready));
            return false;
        }
        return true;
    }

    private void readStatus() throws Exception {
        BluetoothDevice d = device();
        if (d == null || !ensureProxy()) return;
        invokeA2dp(getString(R.string.director_op_read_status), proxy ->
                dumpStatusFull(HiddenApiBypass.invoke(BluetoothA2dp.class, proxy,
                        "getCodecStatus", d), getString(R.string.director_tag_status)));
    }

    private void writePreference(BluetoothCodecConfig cfg) throws Exception {
        BluetoothDevice d = device();
        if (d == null || !ensureProxy()) return;
        String details = "codecType=" + cfg.getCodecType()
                + " rate=0x" + Long.toHexString(cfg.getSampleRate())
                + " bits=0x" + Long.toHexString(cfg.getBitsPerSample())
                + " s1=0x" + Long.toHexString(cfg.getCodecSpecific1())
                + " prio=HIGHEST";
        log(getString(R.string.director_log_writing_pref, details));
        invokeA2dp(getString(R.string.director_op_write_pref), proxy ->
                HiddenApiBypass.invoke(BluetoothA2dp.class, proxy,
                        "setCodecConfigPreference", d, cfg));
    }

    private void readOptionalCodecs() throws Exception {
        BluetoothDevice d = device();
        if (d == null || !ensureProxy()) return;
        invokeA2dp(getString(R.string.director_op_read_optional), proxy -> {
            Object v = HiddenApiBypass.invoke(BluetoothA2dp.class, proxy,
                    "isOptionalCodecsEnabled", d);
            log(getString(R.string.director_log_optional_val, String.valueOf(v)));
        });
    }

    private void setOptionalCodecs(int pref) throws Exception {
        BluetoothDevice d = device();
        if (d == null || !ensureProxy()) return;
        boolean disable = pref == OPTIONAL_CODECS_PREF_DISABLED;
        log(getString(disable
                ? R.string.director_log_disabling_optional
                : R.string.director_log_enabling_optional));
        boolean ok = invokeA2dp(getString(R.string.director_op_write_switch), proxy ->
                HiddenApiBypass.invoke(BluetoothA2dp.class, proxy,
                        "setOptionalCodecsEnabled", d, pref));
        if (!ok) {
            invokeA2dp(getString(R.string.director_op_write_switch_legacy), proxy ->
                    HiddenApiBypass.invoke(BluetoothA2dp.class, proxy,
                            disable ? "disableOptionalCodecs" : "enableOptionalCodecs", d));
        }
    }

    private void dumpStatusFull(Object status, String tag) throws Exception {
        if (status == null) {
            log(getString(R.string.director_log_status_null, tag));
            return;
        }
        Object cfg = HiddenApiBypass.getDeclaredMethod(status.getClass(), "getCodecConfig")
                .invoke(status);
        if (cfg instanceof BluetoothCodecConfig) {
            BluetoothCodecConfig c = (BluetoothCodecConfig) cfg;
            long t = watchMode == MODE_IDLE ? -1
                    : SystemClock.elapsedRealtime() - watchStart;
            log(tag + (t >= 0 ? " [+" + t + "ms]" : "")
                    + getString(R.string.director_log_current_codec)
                    + c.getCodecType() + " (" + codecName(c.getCodecType()) + ")"
                    + " rate=0x" + Long.toHexString(c.getSampleRate())
                    + " bits=0x" + Long.toHexString(c.getBitsPerSample())
                    + " s1=0x" + Long.toHexString(c.getCodecSpecific1()));
        }
        Object list = HiddenApiBypass.getDeclaredMethod(status.getClass(),
                "getCodecsSelectableCapabilities").invoke(status);
        if (list instanceof List) {
            StringBuilder sb = new StringBuilder(getString(R.string.diag_log_selectable_prefix));
            for (Object o : (List<?>) list) {
                if (o instanceof BluetoothCodecConfig) {
                    sb.append(codecName(((BluetoothCodecConfig) o).getCodecType()))
                            .append(" ");
                }
            }
            log(sb.toString());
        }
    }

    // ---------- Connection Watch ----------

    private void registerBtReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        filter.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction(ACTION_CODEC_CONFIG_CHANGED);
        btReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (watchMode == MODE_IDLE) return;
                String action = intent.getAction();
                BluetoothDevice d = Build.VERSION.SDK_INT >= 33
                        ? intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE,
                                BluetoothDevice.class)
                        : intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d == null || watchDevice == null
                        || !watchDevice.getAddress().equals(d.getAddress())) return;
                long t = SystemClock.elapsedRealtime() - watchStart;
                if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                    tAcl = t;
                    log(getString(R.string.director_log_acl_connected, t));
                    if (watchMode == MODE_WRITE_AT_ACL) {
                        api(() -> writePreference(buildConfig(true)));
                    }
                } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
                    log(getString(R.string.director_log_acl_disconnected, t));
                } else if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                    int state = intent.getIntExtra(
                            "android.bluetooth.profile.extra.STATE", -1);
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        tA2dp = t;
                        log(getString(R.string.director_log_a2dp_connected, t));
                    } else {
                        log("[+" + t + "ms] A2DP state=" + state);
                    }
                } else if (ACTION_CODEC_CONFIG_CHANGED.equals(action)) {
                    log(getString(R.string.director_log_codec_broadcast, t));
                    Object status = Build.VERSION.SDK_INT >= 33
                            ? intent.getParcelableExtra(EXTRA_CODEC_STATUS,
                                    android.os.Parcelable.class)
                            : intent.getParcelableExtra(EXTRA_CODEC_STATUS);
                    if (status != null) {
                        api(() -> {
                            try {
                                dumpStatusFull(status, getString(R.string.director_tag_broadcast));
                            } catch (Throwable e) {
                                log(getString(R.string.director_log_parse_broadcast_err,
                                        String.valueOf(e)));
                            }
                        });
                    }
                }
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(btReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(btReceiver, filter);
            }
        } catch (Throwable t) {
            log(getString(R.string.director_log_reg_receiver_err, String.valueOf(t)));
        }
    }

    private void startWatch(int mode) {
        if (!btReady()) return;
        BluetoothDevice d = device();
        if (d == null) return;
        if (!ensureProxy()) return;
        synchronized (timeline) {
            timeline.clear();
        }
        watchDevice = d;
        watchGen++;
        final long gen = watchGen;
        watchMode = mode;
        watchStart = SystemClock.elapsedRealtime();
        tAcl = -1;
        tA2dp = -1;
        lastReportedCodec = Integer.MIN_VALUE;
        watchStatus.setText(mode == MODE_WRITE_AT_ACL
                ? R.string.director_watch_acl
                : R.string.director_watch_observe);
        log(getString(R.string.director_log_watch_start, d.getAddress(),
                getString(mode == MODE_WRITE_AT_ACL
                        ? R.string.director_mode_acl : R.string.director_mode_observe)));
        if (mode == MODE_OBSERVE) {
            log(getString(R.string.director_log_watch_tip));
        }
        watchExecutor.execute(() -> pollLoop(gen));
        ui.postDelayed(() -> {
            if (gen == watchGen && watchMode != MODE_IDLE) {
                watchMode = MODE_IDLE;
                watchStatus.setText(R.string.director_watch_done);
                log(getString(R.string.director_log_watch_done, POLL_TOTAL_MS / 1000));
                if (tAcl >= 0 && tA2dp >= 0) {
                    log(getString(R.string.director_log_summary_acl_a2dp, (tA2dp - tAcl)));
                }
                synchronized (timeline) {
                    if (!timeline.isEmpty()) {
                        log(getString(R.string.director_log_summary_changes,
                                timeline.size(), timeline.get(0)));
                    } else {
                        log(getString(R.string.director_log_summary_no_change));
                    }
                }
            }
        }, POLL_TOTAL_MS);
    }

    private void pollLoop(long gen) {
        long deadline = SystemClock.elapsedRealtime() + POLL_TOTAL_MS;
        while (gen == watchGen && watchMode != MODE_IDLE
                && SystemClock.elapsedRealtime() < deadline) {
            BluetoothA2dp proxy = a2dp;
            BluetoothDevice d = watchDevice;
            if (proxy != null && d != null) {
                try {
                    Object status = HiddenApiBypass.invoke(BluetoothA2dp.class, proxy,
                            "getCodecStatus", d);
                    if (status != null) {
                        Object cfg = HiddenApiBypass.getDeclaredMethod(
                                status.getClass(), "getCodecConfig").invoke(status);
                        if (cfg instanceof BluetoothCodecConfig) {
                            BluetoothCodecConfig c = (BluetoothCodecConfig) cfg;
                            synchronized (this) {
                                if (c.getCodecType() != lastReportedCodec) {
                                    lastReportedCodec = c.getCodecType();
                                    long t = SystemClock.elapsedRealtime() - watchStart;
                                    String line = getString(R.string.director_log_codec_arrow,
                                            t, codecName(c.getCodecType()),
                                            Long.toHexString(c.getSampleRate()),
                                            Long.toHexString(c.getCodecSpecific1()));
                                    log(line);
                                    synchronized (timeline) {
                                        timeline.add(line);
                                    }
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            try {
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private static String codecName(int type) {
        switch (type) {
            case 0: return "SBC";
            case 1: return "AAC";
            case 2: return "aptX";
            case 3: return "aptX-HD";
            case 4: return "LDAC";
            case 7: return "aptX-Adaptive";
            case 12: return "LHDC_V2";
            case 13: return "LHDC_V3";
            case 19: return "LHDCv5";
            case 20: return "MIHC";
            default: return "vendor(" + type + ")";
        }
    }

    // ---------- Background Execution & Logs ----------

    private void api(ThrowingAction action) {
        apiExecutor.execute(() -> {
            try {
                action.run();
            } catch (Throwable t) {
                log(getString(R.string.diag_log_exception, String.valueOf(t)));
            }
        });
    }

    private interface ThrowingAction {
        void run() throws Exception;
    }

    private void log(String s) {
        android.util.Log.i(TAG, s);
        ui.post(() -> {
            String time = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
                    .format(new Date());
            logs.add(time + " " + s);
            while (logs.size() > 500) logs.remove(0);
            logView.setText(TextUtils.join("\n", logs));
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void copyLog() {
        Object systemService = getSystemService(CLIPBOARD_SERVICE);
        if (systemService instanceof android.content.ClipboardManager) {
            ((android.content.ClipboardManager) systemService).setPrimaryClip(
                    android.content.ClipData.newPlainText(
                            getString(R.string.clip_label_director_log),
                            TextUtils.join("\n", logs)));
            toast(getString(R.string.toast_log_copied));
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
