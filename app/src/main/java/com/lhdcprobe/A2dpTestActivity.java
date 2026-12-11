package com.lhdcprobe;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothCodecConfig;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.companion.AssociationRequest;
import android.companion.BluetoothDeviceFilter;
import android.companion.CompanionDeviceManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;

/**
 * A2DP hidden API channel diagnostics:
 * 1. Direct calls (tests whether CDM association bypasses privileged permission)
 * 2. Shizuku calls (ADB shell identity holding BLUETOOTH_PRIVILEGED)
 */
public class A2dpTestActivity extends AppCompatActivity {

    private static final int SHIZUKU_REQUEST_CODE = 2333;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<String> logs = new ArrayList<>();

    private TextView statusView;
    private TextView logView;
    private ScrollView logScroll;
    private EditText addressEdit;
    private EditText codecTypeEdit;
    private EditText specific1Edit;

    private BluetoothAdapter adapter;
    private BluetoothA2dp a2dp;
    private Object rawService;
    private Object shizukuService;
    private Field mServiceField;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ExpressiveUi.applyTheme(this);
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_a2dp_test);

        View backBtn = findViewById(R.id.btn_back);
        if (backBtn != null) backBtn.setOnClickListener(v -> finish());
        statusView = findViewById(R.id.status);
        logView = findViewById(R.id.log);
        logScroll = findViewById(R.id.log_scroll);
        addressEdit = findViewById(R.id.addr);
        codecTypeEdit = findViewById(R.id.codec_type);
        specific1Edit = findViewById(R.id.specific1);
        addressEdit.setText("AA:BB:CC:DD:EE:FF");

        BluetoothManager bm = (BluetoothManager) getSystemService(BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;

        findViewById(R.id.btn_cdm).setOnClickListener(v -> cdmAssociate());
        findViewById(R.id.btn_cdm_list).setOnClickListener(v -> cdmList());
        findViewById(R.id.btn_direct_read).setOnClickListener(v ->
                withProxy(() -> quiet(this::directRead)));
        findViewById(R.id.btn_direct_write).setOnClickListener(v ->
                withProxy(() -> quiet(this::directWrite)));
        findViewById(R.id.btn_shizuku).setOnClickListener(v -> shizukuSetup());
        findViewById(R.id.btn_shizuku_read).setOnClickListener(v ->
                withProxy(() -> quiet(this::shizukuRead)));
        findViewById(R.id.btn_shizuku_write).setOnClickListener(v ->
                withProxy(() -> quiet(this::shizukuWrite)));
        findViewById(R.id.btn_shizuku_one).setOnClickListener(v ->
                withProxy(() -> quiet(this::shizukuOneShot)));
        findViewById(R.id.btn_copy_log).setOnClickListener(v -> copyLog());

        try {
            Shizuku.addRequestPermissionResultListener(this::onShizukuPermissionResult);
            Shizuku.addBinderReceivedListenerSticky(() ->
                    log(getString(R.string.diag_log_shizuku_connected, Shizuku.getUid())));
        } catch (Throwable t) {
            log(getString(R.string.diag_log_shizuku_init_err, String.valueOf(t)));
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        Shizuku.removeRequestPermissionResultListener(this::onShizukuPermissionResult);
    }

    // ---------- Helpers ----------

    private BluetoothDevice device() {
        String addr = normalize(addressEdit.getText().toString());
        return addr == null ? null : adapter.getRemoteDevice(addr);
    }

    private boolean btReady() {
        if (adapter == null || !adapter.isEnabled()) {
            toast(getString(R.string.toast_bt_turn_on));
            return false;
        }
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 1);
            toast(getString(R.string.toast_bt_perm_required));
            return false;
        }
        return true;
    }

    private void withProxy(Runnable action) {
        if (!btReady()) return;
        if (device() == null) {
            toast(getString(R.string.diag_toast_invalid_addr));
            return;
        }
        if (a2dp == null) {
            setStatus(getString(R.string.diag_status_getting_proxy));
            adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile == BluetoothProfile.A2DP) {
                        a2dp = (BluetoothA2dp) proxy;
                        setStatus(getString(R.string.diag_status_proxy_ready));
                        runBg(action);
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {
                    a2dp = null;
                    setStatus(getString(R.string.diag_status_proxy_disconnected));
                }
            }, BluetoothProfile.A2DP);
        } else {
            runBg(action);
        }
    }

    private void runBg(Runnable action) {
        new Thread(() -> {
            try {
                action.run();
            } catch (Throwable t) {
                log(getString(R.string.diag_log_exception, String.valueOf(t)));
            }
        }).start();
    }

    private void quiet(ThrowingAction action) {
        try {
            action.run();
        } catch (Throwable t) {
            logChain(getString(R.string.diag_log_exception_tag), t);
        }
    }

    private void logChain(String tag, Throwable t) {
        Throwable x = t;
        while (x != null) {
            log(tag + ": " + x);
            if (x.getCause() == null || x.getCause() == x) break;
            x = x.getCause();
        }
    }

    private interface ThrowingAction {
        void run() throws Exception;
    }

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

    private Object wrapService() throws Exception {
        if (shizukuService != null) return shizukuService;
        rawService = findServiceField().get(a2dp);
        Class<?> iface = rawService.getClass().getInterfaces()[0];
        log(getString(R.string.diag_log_mservice_iface, iface.getName()));
        IBinder raw = ((IInterface) rawService).asBinder();
        IBinder wrapped = new ShizukuBinderWrapper(raw);
        Class<?> stub = Class.forName(iface.getName() + "$Stub");
        shizukuService = HiddenApiBypass.invoke(stub, null, "asInterface", wrapped);
        log(getString(R.string.diag_log_shizuku_wrapped, Shizuku.getUid()));
        return shizukuService;
    }

    private interface ThrowingCallable {
        Object call() throws Exception;
    }

    private void withShizuku(ThrowingCallable action) throws Exception {
        Field f = findServiceField();
        Object orig = f.get(a2dp);
        f.set(a2dp, wrapService());
        try {
            action.call();
        } finally {
            f.set(a2dp, orig);
        }
    }

    private boolean ensureShizuku() {
        if (!Shizuku.pingBinder()) {
            log(getString(R.string.diag_log_shizuku_not_running));
            return false;
        }
        if (Shizuku.isPreV11()) {
            log(getString(R.string.diag_log_shizuku_old));
            return false;
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            log(getString(R.string.diag_log_shizuku_requesting));
            Shizuku.requestPermission(SHIZUKU_REQUEST_CODE);
            return false;
        }
        return true;
    }

    private void onShizukuPermissionResult(int requestCode, int grantResult) {
        if (requestCode == SHIZUKU_REQUEST_CODE) {
            String res = getString(grantResult == PackageManager.PERMISSION_GRANTED
                    ? R.string.state_granted : R.string.state_not_granted);
            log(getString(R.string.diag_log_shizuku_perm_result, res));
        }
    }

    private void shizukuSetup() {
        ensureShizuku();
    }

    // ---------- Direct calls ----------

    private void directRead() throws Exception {
        Object status = HiddenApiBypass.invoke(BluetoothA2dp.class, a2dp, "getCodecStatus", device());
        log(getString(R.string.diag_log_direct_read_ok));
        dumpStatus(status, getString(R.string.diag_tag_direct_read));
    }

    private void directWrite() throws Exception {
        BluetoothCodecConfig config = buildConfig();
        Object ok = HiddenApiBypass.invoke(BluetoothA2dp.class, a2dp,
                "setCodecConfigPreference", device(), config);
        log(getString(R.string.diag_log_direct_write_ret, String.valueOf(ok)));
    }

    // ---------- Shizuku calls ----------

    private void shizukuRead() throws Exception {
        if (!ensureShizuku()) return;
        withShizuku(() -> {
            Object status = HiddenApiBypass.invoke(BluetoothA2dp.class, a2dp, "getCodecStatus", device());
            log(getString(R.string.diag_log_shizuku_read_ok));
            dumpStatus(status, getString(R.string.diag_tag_shizuku_read));
            return null;
        });
    }

    private void shizukuWrite() throws Exception {
        if (!ensureShizuku()) return;
        BluetoothCodecConfig config = buildConfig();
        withShizuku(() -> {
            Object ok = HiddenApiBypass.invoke(BluetoothA2dp.class, a2dp,
                    "setCodecConfigPreference", device(), config);
            log(getString(R.string.diag_log_shizuku_write_ret, String.valueOf(ok)));
            return null;
        });
    }

    private void shizukuOneShot() throws Exception {
        if (!ensureShizuku()) return;
        dumpCodecMethods();
        BluetoothCodecConfig config = buildConfig();
        withShizuku(() -> {
            try {
                log(getString(R.string.diag_log_oneshot_before));
                dumpStatus(HiddenApiBypass.invoke(BluetoothA2dp.class, a2dp, "getCodecStatus", device()),
                        getString(R.string.diag_tag_before_write));
            } catch (Throwable t) {
                logChain(getString(R.string.diag_tag_oneshot_before_err), t);
            }
            try {
                Object ok = HiddenApiBypass.invoke(BluetoothA2dp.class, a2dp,
                        "setCodecConfigPreference", device(), config);
                log(getString(R.string.diag_log_oneshot_ret, String.valueOf(ok)));
            } catch (Throwable t) {
                logChain(getString(R.string.diag_tag_oneshot_write_err), t);
            }
            Thread.sleep(3000);
            try {
                log(getString(R.string.diag_log_oneshot_after));
                dumpStatus(HiddenApiBypass.invoke(BluetoothA2dp.class, a2dp, "getCodecStatus", device()),
                        getString(R.string.diag_tag_after_write));
            } catch (Throwable t) {
                logChain(getString(R.string.diag_tag_oneshot_after_err), t);
            }
            return null;
        });
    }

    private void dumpCodecMethods() throws Exception {
        StringBuilder sb = new StringBuilder(getString(R.string.diag_log_a2dp_methods));
        for (java.lang.reflect.Executable e : HiddenApiBypass.getDeclaredMethods(BluetoothA2dp.class)) {
            String n = e.getName().toLowerCase(Locale.US);
            if (n.contains("codec") || n.contains("optional")) {
                sb.append(e.getName()).append(" ");
            }
        }
        log(sb.toString());
        Object raw = findServiceField().get(a2dp);
        Class<?> iface = raw.getClass().getInterfaces()[0];
        StringBuilder sb2 = new StringBuilder(
                getString(R.string.diag_log_iface_methods, iface.getName()));
        for (java.lang.reflect.Executable e : HiddenApiBypass.getDeclaredMethods(iface)) {
            sb2.append(e.getName()).append(" ");
        }
        log(sb2.toString());
    }

    private BluetoothCodecConfig buildConfig() {
        int codecType = parseInt(codecTypeEdit, 13);
        long specific1 = parseInt(specific1Edit, 7);
        return new BluetoothCodecConfig.Builder()
                .setCodecType(codecType)
                .setCodecPriority(BluetoothCodecConfig.CODEC_PRIORITY_HIGHEST)
                .setSampleRate(BluetoothCodecConfig.SAMPLE_RATE_96000)
                .setBitsPerSample(BluetoothCodecConfig.BITS_PER_SAMPLE_24)
                .setChannelMode(BluetoothCodecConfig.CHANNEL_MODE_STEREO)
                .setCodecSpecific1(specific1)
                .build();
    }

    private static int parseInt(EditText edit, int fallback) {
        try {
            return Integer.parseInt(edit.getText().toString().trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    @SuppressWarnings("unchecked")
    private void dumpStatus(Object status, String tag) throws Exception {
        if (status == null) {
            log(getString(R.string.diag_log_no_codec_status, tag));
            return;
        }
        Method getCfg = HiddenApiBypass.getDeclaredMethod(status.getClass(), "getCodecConfig");
        Object cfg = getCfg.invoke(status);
        if (cfg instanceof BluetoothCodecConfig) {
            BluetoothCodecConfig c = (BluetoothCodecConfig) cfg;
            log(tag + ": codecType=" + c.getCodecType()
                    + " rate=" + c.getSampleRate()
                    + " bits=" + c.getBitsPerSample()
                    + " ch=" + c.getChannelMode()
                    + " specific1=" + Long.toHexString(c.getCodecSpecific1()) + "h");
        }
        Method sel = HiddenApiBypass.getDeclaredMethod(status.getClass(), "getCodecsSelectableCapabilities");
        Object list = sel.invoke(status);
        if (list instanceof List) {
            String prefix = getString(R.string.diag_log_selectable_prefix);
            for (Object o : (List<?>) list) {
                if (o instanceof BluetoothCodecConfig) {
                    BluetoothCodecConfig c = (BluetoothCodecConfig) o;
                    log(prefix + "type=" + c.getCodecType()
                            + " rate=" + c.getSampleRate()
                            + " bits=" + c.getBitsPerSample()
                            + " ch=" + c.getChannelMode()
                            + " s1=" + Long.toHexString(c.getCodecSpecific1()) + "h");
                }
            }
        }
    }

    // ---------- CDM ----------

    private void cdmAssociate() {
        if (!btReady()) return;
        BluetoothDevice device = device();
        if (device == null) return;
        CompanionDeviceManager cdm = (CompanionDeviceManager) getSystemService(Context.COMPANION_DEVICE_SERVICE);
        if (cdm == null) {
            log(getString(R.string.diag_log_cdm_unsupported));
            return;
        }
        AssociationRequest request = new AssociationRequest.Builder()
                .addDeviceFilter(new BluetoothDeviceFilter.Builder()
                        .setAddress(device.getAddress())
                        .build())
                .build();
        log(getString(R.string.diag_log_cdm_starting, device.getAddress()));
        try {
            cdm.associate(request, new CompanionDeviceManager.Callback() {
                @Override
                public void onAssociationCreated(android.companion.AssociationInfo info) {
                    log(getString(R.string.diag_log_cdm_ok, info.getId()));
                    setStatus(getString(R.string.diag_status_cdm_ok));
                }

                @Override
                public void onFailure(CharSequence error) {
                    log(getString(R.string.diag_log_cdm_fail, String.valueOf(error)));
                }
            }, new Handler(Looper.getMainLooper()));
        } catch (Throwable t) {
            log(getString(R.string.diag_log_cdm_err, String.valueOf(t)));
        }
    }

    private void cdmList() {
        CompanionDeviceManager cdm = (CompanionDeviceManager) getSystemService(Context.COMPANION_DEVICE_SERVICE);
        if (cdm == null) {
            log(getString(R.string.diag_log_cdm_unsupported));
            return;
        }
        List<String> list = cdm.getAssociations();
        log(getString(R.string.diag_log_cdm_count, list.size(), String.valueOf(list)));
    }

    // ---------- UI ----------

    private static String normalize(String raw) {
        if (raw == null) return null;
        String s = raw.trim().replace(":", "").replace("-", "").replace(" ", "").toUpperCase(Locale.US);
        if (s.length() != 12) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            if (i > 0) sb.append(':');
            sb.append(s, i * 2, i * 2 + 2);
        }
        return sb.toString();
    }

    private void setStatus(final String s) {
        ui.post(() -> statusView.setText(s));
    }

    private void log(final String s) {
        android.util.Log.i("LHDCProbe", s);
        ui.post(() -> {
            String time = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
            logs.add(time + " " + s);
            while (logs.size() > 500) logs.remove(0);
            logView.setText(TextUtils.join("\n", logs));
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private void copyLog() {
        String content = TextUtils.join("\n", logs);
        if (content.isEmpty()) {
            toast(getString(R.string.toast_log_empty));
            return;
        }
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText(getString(R.string.clip_label_a2dp_log), content));
        toast(getString(R.string.toast_log_copied));
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
