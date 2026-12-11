package com.lhdcprobe;

import android.accessibilityservice.AccessibilityService;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.TextUtils;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Accessibility auto-fix service:
 * Monitors target earbuds A2DP reconnection, runs direct API fix first,
 * and falls back to UI automation if enabled and needed.
 */
public class LhdcAutoService extends AccessibilityService {

    private static final String TAG = "LHDCAuto";
    public static final String ACTION_TRIGGER = "com.lhdcprobe.TRIGGER_AUTO";
    public static volatile LhdcAutoService instance;
    public static volatile String lastLog = "";

    private static final long STEP_DELAY = 1400;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile boolean running = false;
    private volatile boolean lastConnected = false;
    private volatile String flowMac;
    private BluetoothAdapter adapter;

    private String str(int resId) {
        return LocaleHelper.getString(this, resId);
    }

    private String str(int resId, Object... args) {
        return LocaleHelper.getString(this, resId, args);
    }

    private final BroadcastReceiver a2dpReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            if (ACTION_TRIGGER.equals(action)) {
                handler.postDelayed(() -> startFlow("manual_trigger"), 500);
                return;
            }
            log("onReceive: " + action);
            BluetoothDevice device = Build.VERSION.SDK_INT >= 33
                    ? intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class)
                    : intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (device == null) return;
            if ("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED".equals(action)) {
                int state = intent.getIntExtra("android.bluetooth.profile.extra.STATE", -1);
                if (state == BluetoothProfile.STATE_CONNECTED && Config.isTarget(context, device)) {
                    Config.rememberDevice(context, device);
                    log(str(R.string.a11y_log_target_a2dp));
                    handler.post(() -> DirectorCore.get(LhdcAutoService.this)
                            .scheduleAutoFix(device.getAddress(),
                                    () -> startFlow("api_fix_fallback",
                                            device.getAddress())));
                }
            } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)
                    && Config.isTarget(context, device)) {
                log(str(R.string.a11y_log_target_acl));
            }
        }
    };

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        lastLog = str(R.string.service_connected);
        log(str(R.string.a11y_log_connected));
        try {
            DirectorCore.get(this);
            log(str(R.string.a11y_log_api_armed, String.valueOf(Config.isEnabled(this))));
        } catch (Throwable t) {
            log(str(R.string.a11y_log_core_init_fail, String.valueOf(t)));
        }
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
        ShellExec.bind(this);
        handler.postDelayed(pollRunnable, 3000);
        try {
            unregisterReceiver(a2dpReceiver);
        } catch (Exception ignored) {
        }
        IntentFilter filter = new IntentFilter();
        filter.addAction("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED");
        filter.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        filter.addAction(ACTION_TRIGGER);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(a2dpReceiver, filter, Context.RECEIVER_EXPORTED);
                log(str(R.string.a11y_log_receiver_exported));
            } else {
                registerReceiver(a2dpReceiver, filter);
                log(str(R.string.a11y_log_receiver_default));
            }
        } catch (Throwable t2) {
            log(str(R.string.a11y_log_receiver_fail, String.valueOf(t2)));
        }
    }

    @Override
    public void onDestroy() {
        instance = null;
        try {
            unregisterReceiver(a2dpReceiver);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    public static void trigger(Context context) {
        LhdcAutoService svc = instance;
        if (svc == null) {
            Log.i(TAG, "Manual trigger failed: service instance is null");
            return;
        }
        svc.handler.post(() -> svc.startFlow("manual_trigger"));
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    private boolean isScreenOn() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm != null && pm.isInteractive();
    }

    public void startFlow(String reason) {
        startFlow(reason, null);
    }

    public void startFlow(String reason, String mac) {
        if (running) {
            log(str(R.string.a11y_log_flow_running, reason));
            return;
        }
        if (!Config.isEnabled(this)) {
            log(str(R.string.a11y_log_auto_disabled, reason));
            return;
        }
        if (!"manual_trigger".equals(reason) && !Config.isUiFlowEnabled(this)) {
            log(str(R.string.a11y_log_ui_fallback_disabled, reason));
            return;
        }
        if (!ShellExec.available()) {
            ShellExec.bind(this);
            log(str(R.string.a11y_log_shizuku_binding, reason));
        }
        if (Config.isScreenOnRequired(this) && !isScreenOn()) {
            log(str(R.string.a11y_log_screen_off, reason));
            return;
        }
        log(str(R.string.a11y_log_flow_start, reason));
        flowMac = mac;
        running = true;
        executor.execute(this::runFlow);
    }

    private void runFlow() {
        boolean ok = true;
        try {
            ok &= runStep(str(R.string.a11y_step_open_search), this::openDevOptions);
            String codecOption = Config.resolveCodecOption(this, flowMac);
            if (!TextUtils.isEmpty(codecOption)) {
                ok &= runStep(str(R.string.a11y_step_select_codec, codecOption), this::selectCodec);
            }
            String qualityOption = Config.resolveQualityOption(this, flowMac);
            if (!TextUtils.isEmpty(qualityOption)) {
                ok &= runStep(str(R.string.a11y_step_select_quality, qualityOption), this::selectQuality);
            }
            if (!ok) {
                log(str(R.string.a11y_log_flow_partial));
            } else {
                log(str(R.string.a11y_log_flow_done));
                afterFlowDone();
            }
        } catch (Throwable t) {
            log(str(R.string.a11y_log_flow_err, String.valueOf(t)));
        } finally {
            running = false;
        }
    }

    private void afterFlowDone() {
        try {
            if (Config.isExitSettingsAfterDone(this)) {
                log(str(R.string.a11y_log_exit_settings));
                for (int i = 0; i < 4; i++) {
                    if (!isSettingsForeground()) break;
                    ShellExec.exec("input keyevent 4", 3000);
                    sleep(700);
                }
            }
            if (Config.isResumeMusicAfterDone(this)) {
                log(str(R.string.a11y_log_resume_music));
                ShellExec.exec("input keyevent 126", 3000);
            }
        } catch (Throwable t) {
            log(str(R.string.a11y_log_post_err, String.valueOf(t)));
        }
    }

    private boolean isSettingsForeground() {
        try {
            String out = ShellExec.exec(
                    "dumpsys window | grep -m1 mCurrentFocus", 5000);
            return out != null && out.contains("com.android.settings");
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean runStep(String name, Step action) {
        log(str(R.string.a11y_log_step, name));
        boolean ok = false;
        try {
            ok = action.run();
        } catch (Throwable t) {
            log(str(R.string.a11y_log_step_fail, name, String.valueOf(t)));
        }
        sleep(STEP_DELAY);
        return ok;
    }

    private interface Step {
        boolean run();
    }

    // ---------- Step Implementations ----------

    private boolean openDevOptions() {
        if (!ShellExec.available()) {
            log(str(R.string.a11y_log_no_shell));
            return false;
        }
        String keyword = Config.resolveKeyword(this);
        String resultText = Config.resolveResultText(this);
        String searchBoxText = LocaleHelper.systemLocalizedContext(this)
                .getString(R.string.sys_search_settings);
        ShellExec.exec("am start -f 0x10008000 -a android.settings.SETTINGS", 8000);
        sleep(1500);
        int[] box = treeFind(searchBoxText, 8);
        if (box == null) box = ShellExec.waitVisible(searchBoxText, 6);
        if (box == null) {
            log(str(R.string.a11y_log_no_search_box));
            openDevOptionsFallback();
            return true;
        }
        ShellExec.exec("input tap " + box[0] + " " + box[1], 3000);
        sleep(500);
        ShellExec.exec("input text " + escapeInputText(keyword), 3000);
        sleep(900);
        int[] result = treeFind(resultText, 10);
        if (result == null) result = ShellExec.waitVisible(resultText, 10);
        if (result == null) {
            log(str(R.string.a11y_log_no_search_result));
            openDevOptionsFallback();
            return true;
        }
        ShellExec.exec("input tap " + result[0] + " " + result[1], 3000);
        sleep(1200);
        log(str(R.string.a11y_log_entered_via_search));
        return true;
    }

    private void openDevOptionsFallback() {
        ShellExec.exec("am force-stop com.android.settings; sleep 1; "
                + "am start -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS", 8000);
        sleep(6000);
        log(str(R.string.a11y_log_opened_dev_fallback));
    }

    private boolean selectCodec() {
        if (!ShellExec.available()) return false;
        String row = Config.resolveCodecRow(this, flowMac);
        String option = Config.resolveCodecOption(this, flowMac);
        int[] r = treeFind(row, 8);
        if (r == null) r = ShellExec.waitVisible(row, 6);
        if (r == null) r = ShellExec.scrollUntilVisible(row);
        if (r == null) {
            log(str(R.string.a11y_log_codec_row_missing, row));
            return false;
        }
        ShellExec.exec("input tap " + Math.min(r[0] + 550, 1100) + " " + r[1], 3000);
        sleep(1000);
        int[] item = treeFind(option, 10);
        if (item == null) item = ShellExec.waitVisible(option, 6);
        if (item == null) item = ShellExec.scrollUntilVisible(option);
        if (item == null) {
            log(str(R.string.a11y_log_codec_opt_missing, option));
            return false;
        }
        ShellExec.exec("input tap " + item[0] + " " + item[1], 3000);
        sleep(1000);
        if (!treeGone(option, 8)) ShellExec.waitGone(option, 8);
        log(str(R.string.a11y_log_selected, option));
        return true;
    }

    private boolean selectQuality() {
        if (!ShellExec.available()) return false;
        String row = Config.resolveQualityRow(this, flowMac);
        String option = Config.resolveQualityOption(this, flowMac);
        int[] r = treeFind(row, 8);
        if (r == null) r = ShellExec.waitVisible(row, 6);
        if (r == null) r = ShellExec.scrollUntilVisible(row);
        if (r == null) {
            log(str(R.string.a11y_log_quality_row_missing, row));
            return false;
        }
        ShellExec.exec("input tap " + Math.min(r[0] + 550, 1100) + " " + r[1], 3000);
        sleep(1000);
        int[] item = treeFind(option, 10);
        if (item == null) item = ShellExec.waitVisible(option, 6);
        if (item == null) item = ShellExec.scrollUntilVisible(option);
        if (item == null) {
            log(str(R.string.a11y_log_quality_opt_missing, option));
            return false;
        }
        ShellExec.exec("input tap " + item[0] + " " + item[1], 3000);
        sleep(1000);
        if (!treeGone(option, 8)) ShellExec.waitGone(option, 8);
        log(str(R.string.a11y_log_selected, option));
        return true;
    }

    // ---------- Accessibility Tree Lookup ----------

    private int[] treeFind(String text, int tries) {
        for (int i = 0; i < tries; i++) {
            int[] c = treeFindOnce(text);
            if (c != null) return c;
            sleep(300);
        }
        return null;
    }

    private int[] treeFindOnce(String text) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root != null) {
            int[] c = nodeCenter(findByText(root, text));
            if (c != null) return c;
        }
        try {
            for (AccessibilityWindowInfo w : getWindows()) {
                if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r != null) {
                        int[] c = nodeCenter(findByText(r, text));
                        if (c != null) return c;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private boolean treeGone(String text, int tries) {
        for (int i = 0; i < tries; i++) {
            if (treeFindOnce(text) == null) return true;
            sleep(300);
        }
        return false;
    }

    private static int[] nodeCenter(AccessibilityNodeInfo node) {
        if (node == null) return null;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (r.isEmpty()) return null;
        return new int[]{(r.left + r.right) / 2, (r.top + r.bottom) / 2};
    }

    private AccessibilityNodeInfo findByText(AccessibilityNodeInfo root, String text) {
        if (root == null) return null;
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(text);
        if (nodes != null && !nodes.isEmpty()) return nodes.get(0);
        CharSequence t = root.getText();
        if (t != null && t.toString().toLowerCase(Locale.US)
                .contains(text.toLowerCase(Locale.US))) {
            return root;
        }
        for (int i = 0; i < root.getChildCount(); i++) {
            AccessibilityNodeInfo child = root.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo found = findByText(child, text);
            if (found != null) return found;
        }
        return null;
    }

    // ---------- Polling Trigger ----------

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            try {
                if (!ShellExec.available()) {
                    ShellExec.bind(LhdcAutoService.this);
                }
                if (adapter != null && adapter.isEnabled()) {
                    BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
                    if (bm != null) {
                        List<BluetoothDevice> list = bm.getConnectedDevices(BluetoothProfile.A2DP);
                        boolean connected = false;
                        if (list != null) {
                            for (BluetoothDevice d : list) {
                                if (Config.isTarget(LhdcAutoService.this, d)) {
                                    connected = true;
                                    Config.rememberDevice(LhdcAutoService.this, d);
                                    log(str(R.string.a11y_log_remembered_dev, d.getAddress()));
                                }
                            }
                        }
                        if (connected && !lastConnected && Config.isEnabled(LhdcAutoService.this)
                                && (!Config.isScreenOnRequired(LhdcAutoService.this) || isScreenOn())) {
                            handler.post(() -> DirectorCore.get(LhdcAutoService.this)
                                    .scheduleAutoFix(null,
                                            () -> startFlow("poll_fallback")));
                        }
                        lastConnected = connected;
                    }
                }
            } catch (Throwable ignored) {
            }
            handler.postDelayed(pollRunnable, 5000);
        }
    };

    // ---------- Utilities ----------

    private static String escapeInputText(String s) {
        return s.replace(" ", "%s");
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private void log(String s) {
        lastLog = s;
        Log.i(TAG, s);
        try {
            SharedPreferences sp = getSharedPreferences(Config.PREFS, MODE_PRIVATE);
            String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
            String h = sp.getString(Config.KEY_LOG_HISTORY, "") + time + " " + s + "\n";
            String[] lines = h.split("\n");
            if (lines.length > 200) {
                StringBuilder sb = new StringBuilder();
                for (int i = lines.length - 200; i < lines.length; i++) {
                    sb.append(lines[i]).append("\n");
                }
                h = sb.toString();
            }
            sp.edit().putString(Config.KEY_LOG_HISTORY, h)
                    .putString(Config.KEY_LAST_LOG, s).apply();
        } catch (Throwable ignored) {
        }
    }
}
