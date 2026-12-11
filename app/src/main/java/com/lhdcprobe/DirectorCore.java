package com.lhdcprobe;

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
import android.os.Build;
import android.os.SystemClock;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Core backend: A2DP proxy management, hidden API calls, connection watch timeline,
 * auto-fix retry loop, and ring-buffer log.
 */
public final class DirectorCore {

    private static volatile DirectorCore sInstance;

    public static DirectorCore get(Context c) {
        if (sInstance == null) {
            synchronized (DirectorCore.class) {
                if (sInstance == null) sInstance = new DirectorCore(c.getApplicationContext());
            }
        }
        return sInstance;
    }

    public static final int HYPEROS_PRIO_HIGHEST = 1000000;

    private final Context app;
    private BluetoothAdapter adapter;
    private volatile BluetoothA2dp a2dp;
    private final CountDownLatch proxyLatch = new CountDownLatch(1);
    private final ExecutorService api = Executors.newSingleThreadExecutor();
    private final ExecutorService statusExecutor = Executors.newSingleThreadExecutor();
    private int liveProbeCounter;
    private static final int LIVE_PROBE_EVERY = 3;

    private final ArrayDeque<String> logs = new ArrayDeque<>();
    private static final int LOG_MAX = 300;

    private static final int MODE_IDLE = 0;
    private static final int MODE_OBSERVE = 1;
    private static final int MODE_ACL_WRITE = 2;
    private volatile int watchMode = MODE_IDLE;
    private volatile long watchStart, tAcl, tA2dp, watchGen;
    private volatile String watchMac;
    private final ArrayDeque<String> timeline = new ArrayDeque<>();

    private final java.util.concurrent.atomic.AtomicBoolean fixing =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private DirectorCore(Context app) {
        this.app = app;
        BluetoothManager bm = (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : null;
        bindProxy();
        registerBtReceiver();
        observeCompanionPresence();
        log(str(R.string.core_log_init, String.valueOf(isAutoFixEnabled())));
    }

    private String str(int resId) {
        return LocaleHelper.getString(app, resId);
    }

    private String str(int resId, Object... args) {
        return LocaleHelper.getString(app, resId, args);
    }

    private void bindProxy() {
        if (adapter == null || !adapter.isEnabled()) return;
        adapter.getProfileProxy(app, new BluetoothProfile.ServiceListener() {
            @Override
            public void onServiceConnected(int profile, BluetoothProfile proxy) {
                if (profile == BluetoothProfile.A2DP) {
                    a2dp = (BluetoothA2dp) proxy;
                    proxyLatch.countDown();
                    log(str(R.string.core_log_proxy_ready));
                }
            }

            @Override
            public void onServiceDisconnected(int profile) {
                a2dp = null;
                log(str(R.string.core_log_proxy_disconnected));
                bindProxy();
            }
        }, BluetoothProfile.A2DP);
    }

    private void registerBtReceiver() {
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        f.addAction("android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED");
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                String action = intent.getAction();
                if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
                    int st = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                    if (st == BluetoothAdapter.STATE_ON) {
                        log(str(R.string.core_log_bt_on_rebind));
                        api.execute(DirectorCore.this::bindProxy);
                    }
                    return;
                }
                if (watchMode == MODE_IDLE) return;
                BluetoothDevice d = Build.VERSION.SDK_INT >= 33
                        ? intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE,
                                BluetoothDevice.class)
                        : intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d == null || watchMac == null
                        || !watchMac.equalsIgnoreCase(d.getAddress())) return;
                long t = SystemClock.elapsedRealtime() - watchStart;
                if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
                    tAcl = t;
                    tl("ACL_CONNECTED");
                    if (watchMode == MODE_ACL_WRITE) {
                        api.execute(() -> {
                            try {
                                BluetoothCodecConfig cfg = buildTargetFromConfig(
                                        d.getAddress());
                                if (cfg != null) writeTarget(d.getAddress(), cfg);
                            } catch (Throwable e) {
                                log("ACL write ERR: " + e);
                            }
                        });
                    }
                } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
                    tl("ACL_DISCONNECTED");
                } else if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                    int state = intent.getIntExtra(
                            "android.bluetooth.profile.extra.STATE", -1);
                    if (state == BluetoothProfile.STATE_CONNECTED) {
                        tA2dp = t;
                        tl("A2DP_CONNECTED");
                        api.execute(() -> ensureAssociation(d.getAddress()));
                        guardUntil = SystemClock.elapsedRealtime() + 15000;
                        if (isAutoFixEnabled()) {
                            api.execute(() -> {
                                try {
                                    Thread.sleep(250);
                                } catch (InterruptedException ignored) {
                                    return;
                                }
                                scheduleAutoFix(d.getAddress(), null);
                            });
                        }
                    } else {
                        tl("A2DP_STATE_" + state);
                    }
                } else if ("android.bluetooth.a2dp.profile.action.CODEC_CONFIG_CHANGED"
                        .equals(action)) {
                    Object status = Build.VERSION.SDK_INT >= 33
                            ? intent.getParcelableExtra(
                                    "android.bluetooth.a2dp.extra.CODEC_STATUS",
                                    android.os.Parcelable.class)
                            : intent.getParcelableExtra(
                                    "android.bluetooth.a2dp.extra.CODEC_STATUS");
                    tl("CODEC_CHANGED " + (status == null ? "null"
                            : describeStatus(status)));
                    if (isAutoFixEnabled() && !fixing.get()
                            && SystemClock.elapsedRealtime() < guardUntil
                            && !isAtTarget(d.getAddress())) {
                        log(str(R.string.core_log_guard_correct));
                        scheduleAutoFix(d.getAddress(), null);
                    }
                }
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
            } else {
                app.registerReceiver(r, f);
            }
        } catch (Throwable t) {
            log(str(R.string.core_log_reg_receiver_fail, String.valueOf(t)));
        }
    }

    // ---------- Live Status Snapshot ----------

    public static class Snapshot {
        public String error = "";
        public String name = "";
        public String mac = "";
        public int batteryLevel = -1;
        public String codec = "";
        public String rate = "";
        public String bits = "";
        public String bitrate = "";
        public String adaptive = "";
        public String selectable = "";
        public final java.util.List<String> supportedCodecs = new java.util.ArrayList<>();
        public long ts;
    }

    public void requestStatus(java.util.function.Consumer<Snapshot> cb) {
        statusExecutor.execute(() -> {
            Snapshot s;
            try {
                s = snapshot();
            } catch (Throwable t) {
                s = new Snapshot();
                s.error = str(R.string.core_err_query, String.valueOf(t));
            }
            cb.accept(s);
        });
    }

    public void requestCapabilityReport(java.util.function.Consumer<CodecCapabilityReport> cb) {
        statusExecutor.execute(() -> {
            CodecCapabilityReport report;
            try {
                BluetoothA2dp p = awaitProxy();
                if (p == null) {
                    bindProxy();
                    p = awaitProxy();
                }
                report = HeadphoneCapabilityDetector.inspect(
                        app, adapter, p, this::probeAdaptiveBitrate);
            } catch (Throwable t) {
                report = new CodecCapabilityReport();
                report.error = str(R.string.core_err_query, String.valueOf(t));
            }
            cb.accept(report);
        });
    }

    /** Applies a specific Config codec key immediately to the connected headphone (with Shizuku fallback). */
    public void applyCodecNow(String mac, String configCodecKey,
                              java.util.function.Consumer<String> onResult) {
        api.execute(() -> {
            try {
                Integer type = codecTypeFor(configCodecKey);
                if (type == null) {
                    onResult.accept("No API mapping");
                    return;
                }
                BluetoothA2dp p = awaitProxy();
                BluetoothDevice d = target(mac);
                if (p == null || d == null) {
                    onResult.accept(str(R.string.core_err_not_connected));
                    return;
                }
                String quality = Config.isQualityValidFor(app, configCodecKey,
                        Config.getQualityLabel(app))
                        ? Config.getQualityLabel(app)
                        : Config.defaultQualityFor(configCodecKey);
                long s1 = s1For(configCodecKey, quality);
                boolean ldac = type == 4;
                int rate = ldac
                        ? BluetoothCodecConfig.SAMPLE_RATE_44100
                        | BluetoothCodecConfig.SAMPLE_RATE_48000
                        | BluetoothCodecConfig.SAMPLE_RATE_88200
                        | BluetoothCodecConfig.SAMPLE_RATE_96000
                        : BluetoothCodecConfig.SAMPLE_RATE_48000;
                int bits = ldac
                        ? BluetoothCodecConfig.BITS_PER_SAMPLE_16
                        | BluetoothCodecConfig.BITS_PER_SAMPLE_24
                        | BluetoothCodecConfig.BITS_PER_SAMPLE_32
                        : BluetoothCodecConfig.BITS_PER_SAMPLE_24;
                BluetoothCodecConfig cfg = new BluetoothCodecConfig.Builder()
                        .setCodecType(type)
                        .setCodecPriority(HYPEROS_PRIO_HIGHEST)
                        .setSampleRate(rate)
                        .setBitsPerSample(bits)
                        .setChannelMode(BluetoothCodecConfig.CHANNEL_MODE_STEREO)
                        .setCodecSpecific1(s1)
                        .build();
                HeadphoneCapabilityDetector.invokeA2dpWithFallback(
                        p, null, "setCodecConfigPreference", d, cfg);
                Config.setCodecLabel(app, configCodecKey);
                if (!quality.isEmpty()) Config.setQualityLabel(app, quality);
                String activeMac = Config.getActiveMac(app);
                if (activeMac != null && activeMac.equalsIgnoreCase(d.getAddress())) {
                    Config.setDevicePreset(app, activeMac, configCodecKey,
                            quality.isEmpty() ? null : quality);
                }
                log("Inspector apply codec=" + configCodecKey + " s1=0x" + Long.toHexString(s1));
                onResult.accept(null);
            } catch (Throwable t) {
                onResult.accept(chain(t));
            }
        });
    }

    public Snapshot snapshot() {
        Snapshot s = new Snapshot();
        s.ts = System.currentTimeMillis();
        if (adapter == null) {
            s.error = str(R.string.core_err_bt_unavailable);
            return s;
        }
        if (!adapter.isEnabled()) {
            s.error = str(R.string.core_err_bt_off);
            return s;
        }
        BluetoothA2dp p;
        try {
            p = awaitProxy();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            s.error = str(R.string.core_err_interrupted);
            return s;
        }
        if (p == null) {
            bindProxy();
            try {
                p = awaitProxy();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (p == null) {
            s.error = str(R.string.core_err_a2dp_not_ready);
            return s;
        }
        List<BluetoothDevice> l;
        try {
            l = p.getConnectedDevices();
        } catch (SecurityException se) {
            s.error = str(R.string.toast_bt_perm_required);
            return s;
        }
        if (l == null || l.isEmpty()) {
            s.error = str(R.string.core_err_not_connected);
            return s;
        }
        BluetoothDevice d = l.get(0);
        s.mac = d.getAddress();
        s.name = safeName(d);
        s.batteryLevel = HeadphoneCapabilityDetector.readBatteryLevel(d);
        try {
            Object status = HeadphoneCapabilityDetector.invokeA2dpWithFallback(
                    p, null, "getCodecStatus", d);
            if (status == null) {
                s.codec = str(R.string.core_codec_not_negotiated);
                return s;
            }
            Object cfg = HiddenApiBypass.getDeclaredMethod(status.getClass(),
                    "getCodecConfig").invoke(status);
            if (cfg instanceof BluetoothCodecConfig) {
                BluetoothCodecConfig c = (BluetoothCodecConfig) cfg;
                s.codec = HeadphoneCapabilityDetector.resolveCodecName(c);
                s.rate = HeadphoneCapabilityDetector.formatSampleRates(c.getSampleRate());
                s.bits = HeadphoneCapabilityDetector.formatBits(c.getBitsPerSample());
                s.bitrate = bitrateLabel(app, c.getCodecType(), c.getCodecSpecific1());
                if (c.getCodecSpecific1() == 0x8004L
                        && s.codec.toUpperCase(Locale.US).startsWith("LHDC")) {
                    s.adaptive = probeAdaptiveBitrate();
                }
            }
            Object sel = HiddenApiBypass.getDeclaredMethod(status.getClass(),
                    "getCodecsSelectableCapabilities").invoke(status);
            if (sel instanceof List) {
                StringBuilder sb = new StringBuilder();
                java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
                for (Object o : (List<?>) sel) {
                    if (o instanceof BluetoothCodecConfig) {
                        String n = HeadphoneCapabilityDetector.resolveCodecName(
                                (BluetoothCodecConfig) o);
                        if (seen.add(n)) {
                            s.supportedCodecs.add(n);
                            if (sb.length() > 0) sb.append(" / ");
                            sb.append(n);
                        }
                    }
                }
                s.selectable = sb.toString();
                if (!s.supportedCodecs.isEmpty()) {
                    Config.setDetectedCodecs(app, s.mac, s.supportedCodecs);
                }
            }
        } catch (Throwable t) {
            s.codec = str(R.string.core_codec_restricted);
            if (chain(t).contains("CDM association")) {
                api.execute(() -> ensureAssociation(s.mac));
            }
            String ce = chain(t);
            if (!ce.equals(lastCodecErr)) {
                lastCodecErr = ce;
                log(str(R.string.core_log_snapshot_fail, ce));
            }
        }
        return s;
    }

    private static boolean selectableContains(Object status, int codecType) {
        try {
            Object list = HiddenApiBypass.getDeclaredMethod(status.getClass(),
                    "getCodecsSelectableCapabilities").invoke(status);
            if (!(list instanceof List)) return false;
            for (Object o : (List<?>) list) {
                if (o instanceof BluetoothCodecConfig
                        && ((BluetoothCodecConfig) o).getCodecType() == codecType) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int selectableCount(Object status) {
        try {
            Object list = HiddenApiBypass.getDeclaredMethod(status.getClass(),
                    "getCodecsSelectableCapabilities").invoke(status);
            return list instanceof List ? ((List<?>) list).size() : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String rateLabel(int mask) {
        StringBuilder sb = new StringBuilder();
        int[][] tab = {{0x1, 44100}, {0x2, 48000}, {0x4, 88200},
                {0x8, 96000}, {0x10, 176400}, {0x20, 192000}};
        for (int[] e : tab) {
            if ((mask & e[0]) != 0) {
                if (sb.length() > 0) sb.append(" / ");
                sb.append(e[1] / 1000).append("kHz");
            }
        }
        return sb.length() > 0 ? sb.toString() : "0x" + Integer.toHexString(mask);
    }

    private static String bitsLabel(int mask) {
        StringBuilder sb = new StringBuilder();
        int[][] tab = {{0x1, 16}, {0x2, 24}, {0x4, 32}};
        for (int[] e : tab) {
            if ((mask & e[0]) != 0) {
                if (sb.length() > 0) sb.append(" / ");
                sb.append(e[1]).append("bit");
            }
        }
        return sb.length() > 0 ? sb.toString() : "0x" + Integer.toHexString(mask);
    }

    static String bitrateLabel(Context c, int codecType, long s1) {
        if (codecType == 4) {
            if (s1 == 1000L) return "990 kbps";
            if (s1 == 1001L) return "660 kbps";
            if (s1 == 1002L) return "330 kbps";
            if (s1 == 1003L) return LocaleHelper.getString(c, R.string.core_bitrate_adaptive);
            if (s1 == 0L) return LocaleHelper.getString(c, R.string.core_bitrate_adaptive_default);
            return "0x" + Long.toHexString(s1);
        }
        boolean lhdcFamily = codecType == 12 || codecType == 13 || codecType == 19;
        if (!lhdcFamily) return "—";
        if (s1 == 0x8004L) return LocaleHelper.getString(c, R.string.core_bitrate_adaptive);
        if (s1 == 0x8003L) return "900 kbps";
        if (s1 == 0x8002L) return "500/560 kbps";
        if (s1 == 0x8001L) return "400 kbps";
        if (s1 == 0x8000L) return "256 kbps";
        return "0x" + Long.toHexString(s1);
    }

    private String probeAdaptiveBitrate() {
        if (++liveProbeCounter % LIVE_PROBE_EVERY != 1) return "";
        if (!ShellExec.available()) return str(R.string.core_probe_need_shizuku);
        try {
            String out = ShellExec.exec("logcat -d -t 3000", 6000);
            if (out == null || out.isEmpty() || out.startsWith("ERR")) {
                return str(R.string.core_probe_log_unreadable);
            }
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(?i)lhdc[^\\n]{0,80}?(\\d{3,4})\\s*kbps"
                            + "|(?i)(\\d{3,4})\\s*kbps[^\\n]{0,40}lhdc")
                    .matcher(out);
            String last = null;
            while (m.find()) {
                last = m.group(1) != null ? m.group(1) : m.group(2);
            }
            return last == null ? str(R.string.core_probe_no_data)
                    : str(R.string.core_probe_approx, last);
        } catch (Throwable t) {
            return str(R.string.core_probe_failed);
        }
    }

    public static String lastLog(Context c) {
        DirectorCore d = get(c);
        synchronized (d.logs) {
            return d.logs.isEmpty()
                    ? LocaleHelper.getString(c, R.string.core_no_records)
                    : d.logs.peekLast();
        }
    }

    // ---------- CLI Command Dispatch ----------

    public String exec(String method, String arg) {
        try {
            return dispatch(method == null ? "help" : method, arg == null ? "" : arg);
        } catch (Throwable t) {
            String msg = "ERR " + t.getClass().getSimpleName() + ": " + t.getMessage();
            log(msg);
            return msg;
        }
    }

    private synchronized String dispatch(String cmd, String arg) throws Exception {
        switch (cmd) {
            case "help":
                return "commands:\n"
                        + " devices                        Connected A2DP devices\n"
                        + " status [mac]                   Current codec + selectable list\n"
                        + " live                           Live status snapshot (incl. adaptive probe)\n"
                        + " write k=v;...                  Write pref (codec,prio,rate,bits,ch,s1,mac)\n"
                        + " fix [mac]                      Fix according to Config target (verify-retry)\n"
                        + " target                         Resolved target from current config (type+s1)\n"
                        + " auto on|off                    Toggle auto-fix switch\n"
                        + " optional status|enable|disable Optional codecs switch\n"
                        + " watch arm observe|acl [mac]    Arm watcher (acl=write target on ACL)\n"
                        + " watch stop | watch status      Stop or view timeline\n"
                        + " log [n]                        Recent logs\n"
                        + " cdm                            CDM association status";

            case "devices": {
                BluetoothA2dp p = awaitProxy();
                if (p == null) return "ERR a2dp_proxy_unavailable (Bluetooth off?)";
                List<BluetoothDevice> l = p.getConnectedDevices();
                StringBuilder sb = new StringBuilder("OK connected=" + l.size());
                for (BluetoothDevice d : l) {
                    sb.append("\n").append(d.getAddress()).append(" ")
                            .append(safeName(d));
                }
                return sb.toString();
            }

            case "status":
            case "read": {
                BluetoothDevice d = target(arg);
                if (d == null) return "ERR no_connected_device";
                Object status = HiddenApiBypass.invoke(BluetoothA2dp.class,
                        awaitProxy(), "getCodecStatus", d);
                if (status == null) return "OK disconnected (no codec status)";
                return "OK mac=" + d.getAddress() + " " + describeStatus(status);
            }

            case "write": {
                java.util.HashMap<String, String> kv = parseKv(arg);
                int codec = Integer.parseInt(kv.getOrDefault("codec", "13"));
                int prio = Integer.parseInt(kv.getOrDefault("prio",
                        String.valueOf(HYPEROS_PRIO_HIGHEST)));
                long rate = parseNum(kv.getOrDefault("rate", "0x2"));
                long bits = parseNum(kv.getOrDefault("bits", "0x2"));
                long ch = parseNum(kv.getOrDefault("ch", "0x2"));
                long s1 = parseNum(kv.getOrDefault("s1", "0x8003"));
                BluetoothDevice d = target(kv.get("mac"));
                if (d == null) return "ERR no_connected_device";
                BluetoothCodecConfig cfg = new BluetoothCodecConfig.Builder()
                        .setCodecType(codec).setCodecPriority(prio)
                        .setSampleRate((int) rate).setBitsPerSample((int) bits)
                        .setChannelMode((int) ch).setCodecSpecific1(s1).build();
                Object ok = HiddenApiBypass.invoke(BluetoothA2dp.class, awaitProxy(),
                        "setCodecConfigPreference", d, cfg);
                log("CLI write codec=" + codec + " s1=0x" + Long.toHexString(s1)
                        + " -> " + ok);
                return "OK write codec=" + codec + " prio=" + prio
                        + " rate=0x" + Long.toHexString(rate)
                        + " bits=0x" + Long.toHexString(bits)
                        + " s1=0x" + Long.toHexString(s1) + " -> " + ok;
            }

            case "fix900":
            case "fix": {
                java.util.HashMap<String, String> kv = parseKv(arg);
                BluetoothDevice d = target(kv.get("mac"));
                if (d == null) return "ERR no_connected_device";
                String before = describeOf(d);
                String[] err = new String[1];
                int r = applyWithRetry(d.getAddress(), err);
                String after = describeOf(d);
                log("CLI fix: " + before + " => " + after);
                return (r == 0 ? "OK " : (r == 2 ? "SKIP " : "ERR " + err[0] + " "))
                        + before + "\n  => " + after;
            }

            case "optional": {
                BluetoothDevice d = target("");
                if (d == null) return "ERR no_connected_device";
                String sub = arg.trim();
                if (sub.isEmpty() || "status".equals(sub)) {
                    Object v = HiddenApiBypass.invoke(BluetoothA2dp.class,
                            awaitProxy(), "isOptionalCodecsEnabled", d);
                    return "OK optional_codecs=" + v + " (0=off 1=on 2=unknown)";
                }
                int pref = "disable".equals(sub) ? 0 : 1;
                HiddenApiBypass.invoke(BluetoothA2dp.class, awaitProxy(),
                        "setOptionalCodecsEnabled", d, pref);
                return "OK optional_codecs -> " + sub;
            }

            case "watch": {
                String sub = arg.trim().replace(' ', '_');
                if (sub.startsWith("arm")) {
                    String[] parts = sub.split("_");
                    String mode = parts.length > 1 ? parts[1] : "observe";
                    watchMac = parts.length > 2 ? normalize(parts[2]) : firstConnectedMac();
                    if (watchMac == null) return "ERR no_connected_device_for_default_mac";
                    synchronized (timeline) {
                        timeline.clear();
                    }
                    watchMode = "acl".equals(mode) ? MODE_ACL_WRITE : MODE_OBSERVE;
                    watchStart = SystemClock.elapsedRealtime();
                    tAcl = tA2dp = -1;
                    watchGen++;
                    final long gen = watchGen;
                    new Thread(() -> {
                        try {
                            Thread.sleep(60000);
                        } catch (InterruptedException ignored) {
                            return;
                        }
                        if (gen == watchGen && watchMode != MODE_IDLE) {
                            watchMode = MODE_IDLE;
                            log(str(R.string.core_log_watch_auto_stop));
                        }
                    }).start();
                    return "OK watch " + mode + " mac=" + watchMac + " (60s)";
                }
                if ("stop".equals(sub)) {
                    watchMode = MODE_IDLE;
                    return "OK watch stopped";
                }
                StringBuilder sb = new StringBuilder("OK mode="
                        + (watchMode == MODE_IDLE ? "idle" : "armed") + " timeline:");
                synchronized (timeline) {
                    for (String s : timeline) sb.append("\n").append(s);
                }
                return sb.toString();
            }

            case "log": {
                int n;
                try {
                    n = Integer.parseInt(arg.trim());
                } catch (Exception e) {
                    n = 20;
                }
                StringBuilder sb = new StringBuilder("OK log:");
                synchronized (logs) {
                    for (String s : logs) {
                        sb.append("\n").append(s);
                        if (--n <= 0) break;
                    }
                }
                return sb.toString();
            }

            case "disc":
            case "conn": {
                java.util.HashMap<String, String> kv = parseKv(arg);
                BluetoothDevice d = target(kv.get("mac"));
                if (d == null) return "ERR no_connected_device";
                int policy = "disc".equals(cmd) ? 0 : 100;
                try {
                    Object ok = HiddenApiBypass.invoke(BluetoothA2dp.class, awaitProxy(),
                            "setConnectionPolicy", d, policy);
                    log("CLI " + cmd + " -> " + ok);
                    return "OK " + cmd + " " + d.getAddress() + " -> " + ok;
                } catch (Throwable t) {
                    return "ERR " + cmd + " " + chain(t);
                }
            }

            case "auto": {
                String sub = arg.trim();
                if ("on".equals(sub) || "off".equals(sub)) {
                    Config.setEnabled(app, "on".equals(sub));
                    log("autoFix -> " + ("on".equals(sub)));
                    return "OK auto_fix=" + ("on".equals(sub));
                }
                return "OK auto_fix=" + isAutoFixEnabled();
            }

            case "live": {
                Snapshot sn = snapshot();
                StringBuilder sb = new StringBuilder("OK ");
                if (!sn.error.isEmpty()) sb.append(sn.error);
                else sb.append(sn.name).append(" (").append(sn.mac).append(")")
                        .append("\n  codec=").append(sn.codec)
                        .append(" rate=").append(sn.rate)
                        .append(" bits=").append(sn.bits)
                        .append("\n  bitrate=").append(sn.bitrate)
                        .append(sn.adaptive.isEmpty() ? "" : " | " + sn.adaptive)
                        .append("\n  selectable=").append(sn.selectable);
                return sb.toString();
            }

            case "target": {
                BluetoothDevice d0 = target("");
                String mac = d0 == null ? null : d0.getAddress();
                BluetoothCodecConfig cfg0 = buildTargetFromConfig(mac);
                if (cfg0 == null) {
                    return "ERR no API mapping for target codec (will use UI fallback): "
                            + Config.codecDisplayLabel(app, Config.effectiveCodecLabel(app, mac));
                }
                return "OK codec=" + codecName(cfg0.getCodecType())
                        + " s1=0x" + Long.toHexString(cfg0.getCodecSpecific1())
                        + " label=" + Config.codecDisplayLabel(app, Config.effectiveCodecLabel(app, mac))
                        + " / " + Config.qualityDisplayLabel(app, Config.effectiveQualityLabel(app, mac));
            }

            case "cdm": {
                android.companion.CompanionDeviceManager cdm =
                        (android.companion.CompanionDeviceManager)
                                app.getSystemService(Context.COMPANION_DEVICE_SERVICE);
                if (cdm == null) return "ERR no_cdm";
                List<?> assocs = cdm.getAssociations();
                return "OK cdm_associations=" + assocs.size();
            }

            default:
                return "ERR unknown_cmd " + cmd + " (run help for commands)";
        }
    }

    // ---------- Target Mapping ----------

    static Integer codecTypeFor(String label) {
        if (label == null) return null;
        if (label.startsWith("LHDC V5")) return 19;
        if (label.startsWith("LHDC V3")) return 13;
        if (label.startsWith("LHDC V2")) return 12;
        if (label.startsWith("LHDC V1")) return null;
        if (label.startsWith("LDAC")) return 4;
        if (label.contains("aptX") && label.contains("Adaptive")) return 7;
        if (label.contains("aptX") && label.contains("HD")) return 3;
        if (label.contains("TWS")) return null;
        if (label.contains("aptX")) return 2;
        if ("AAC".equals(label)) return 1;
        if ("SBC".equals(label)) return 0;
        if ("MIHC".equals(label)) return 20;
        return null;
    }

    static Long s1For(String label, String quality) {
        if (label == null) return 0L;
        if (label.startsWith("LDAC")) {
            if (quality == null) return 1000L;
            if (quality.contains("自适应") || quality.toLowerCase(Locale.US).contains("adaptive")) {
                return 1003L;
            }
            if (quality.contains("660")) return 1001L;
            if (quality.contains("330")) return 1002L;
            return 1000L;
        }
        if (!label.startsWith("LHDC")) return 0L;
        if (quality == null) return 0x8003L;
        if (quality.contains("900")) return 0x8003L;
        if (quality.contains("自适应") || quality.toLowerCase(Locale.US).contains("adaptive")) {
            return 0x8004L;
        }
        if (quality.contains("400")) return 0x8001L;
        if (quality.contains("500")) return 0x8002L;
        if (quality.contains("256")) return 0x8000L;
        return 0x8003L;
    }

    private BluetoothCodecConfig buildTargetFromConfig(String mac) {
        String codecLabel = Config.effectiveCodecLabel(app, mac);
        Integer type = codecTypeFor(codecLabel);
        if (type == null) return null;
        long s1 = s1For(codecLabel, Config.effectiveQualityLabel(app, mac));
        boolean ldac = type == 4;
        int rate = ldac
                ? BluetoothCodecConfig.SAMPLE_RATE_44100
                | BluetoothCodecConfig.SAMPLE_RATE_48000
                | BluetoothCodecConfig.SAMPLE_RATE_88200
                | BluetoothCodecConfig.SAMPLE_RATE_96000
                : BluetoothCodecConfig.SAMPLE_RATE_48000;
        int bits = ldac
                ? BluetoothCodecConfig.BITS_PER_SAMPLE_16
                | BluetoothCodecConfig.BITS_PER_SAMPLE_24
                | BluetoothCodecConfig.BITS_PER_SAMPLE_32
                : BluetoothCodecConfig.BITS_PER_SAMPLE_24;
        return new BluetoothCodecConfig.Builder()
                .setCodecType(type)
                .setCodecPriority(HYPEROS_PRIO_HIGHEST)
                .setSampleRate(rate)
                .setBitsPerSample(bits)
                .setChannelMode(BluetoothCodecConfig.CHANNEL_MODE_STEREO)
                .setCodecSpecific1(s1)
                .build();
    }

    boolean isAutoFixEnabled() {
        return Config.isEnabled(app);
    }

    // ---------- Write & Retry ----------

    private void writeTarget(String mac, BluetoothCodecConfig cfg) throws Exception {
        BluetoothDevice d = target(mac);
        if (d == null) return;
        HiddenApiBypass.invoke(BluetoothA2dp.class, awaitProxy(),
                "setCodecConfigPreference", d, cfg);
    }

    private int applyWithRetry(String mac, String[] errOut) {
        try {
            BluetoothCodecConfig cfg = buildTargetFromConfig(mac);
            if (cfg == null) {
                if (errOut != null) errOut[0] = "no_api_mapping";
                return 1;
            }
            boolean supported = false;
            for (int probe = 0; probe < 4 && !supported; probe++) {
                try {
                    BluetoothDevice pre = target(mac);
                    if (pre == null) break;
                    Object st = HiddenApiBypass.invoke(BluetoothA2dp.class,
                            awaitProxy(), "getCodecStatus", pre);
                    supported = st != null && selectableContains(st, cfg.getCodecType());
                    if (!supported && probe < 3) {
                        Thread.sleep(800);
                    }
                } catch (Throwable preErr) {
                    log(str(R.string.core_log_precheck_fail, chain(preErr)));
                    supported = true;
                    break;
                }
            }
            if (!supported) {
                if (errOut != null) errOut[0] = "target_not_supported";
                log(str(R.string.core_log_not_supported, codecName(cfg.getCodecType())));
                return 2;
            }
            for (int attempt = 1; attempt <= 3; attempt++) {
                writeTarget(mac, cfg);
                Thread.sleep(1000);
                BluetoothDevice d = target(mac);
                if (d == null) {
                    if (errOut != null) errOut[0] = "device_gone";
                    return 1;
                }
                String st;
                try {
                    st = describeOf(d);
                } catch (Throwable readErr) {
                    log(str(R.string.core_log_readback_skip, chain(readErr)));
                    return 0;
                }
                String wantCodec = codecName(cfg.getCodecType());
                boolean codecOk = st.contains("codec=" + wantCodec + " ");
                boolean s1Ok = st.contains("s1=0x"
                        + Long.toHexString(cfg.getCodecSpecific1()));
                if (codecOk && s1Ok) {
                    log(str(R.string.core_log_apply_ok, attempt, st));
                    return 0;
                }
                log(str(R.string.core_log_apply_retry, attempt,
                        str(codecOk ? R.string.core_mismatch_bitrate : R.string.core_mismatch_codec),
                        st));
            }
            if (errOut != null) errOut[0] = "verify_failed_after_3";
            return 1;
        } catch (Throwable t) {
            if (errOut != null) errOut[0] = chain(t);
            return 1;
        }
    }

    private final java.util.Set<String> assocFailed = new java.util.HashSet<>();
    private final java.util.Map<String, Long> assocRetryAt = new java.util.HashMap<>();
    private String lastCodecErr = "";

    private void ensureAssociation(String mac) {
        if (mac == null || Build.VERSION.SDK_INT < 33) return;
        String m = normalize(mac);
        if (m == null) return;
        synchronized (assocFailed) {
            if (assocFailed.contains(m)) return;
        }
        try {
            android.companion.CompanionDeviceManager cdm =
                    (android.companion.CompanionDeviceManager) app.getSystemService(
                            Context.COMPANION_DEVICE_SERVICE);
            if (cdm == null) return;
            for (android.companion.AssociationInfo a : cdm.getMyAssociations()) {
                String am = String.valueOf(a.getDeviceMacAddress());
                if (m.equalsIgnoreCase(am)) {
                    return;
                }
            }
            if (!ShellExec.available()) {
                long now = SystemClock.elapsedRealtime();
                Long at = assocRetryAt.get(m);
                if (at == null || now - at > 30000) {
                    assocRetryAt.put(m, now);
                    log(str(R.string.core_log_assoc_no_shizuku, m));
                }
                return;
            }
            String out = ShellExec.exec(
                    "cmd companiondevice associate 0 " + app.getPackageName() + " " + m, 8000);
            boolean ok = false;
            for (android.companion.AssociationInfo a : cdm.getMyAssociations()) {
                if (m.equalsIgnoreCase(String.valueOf(a.getDeviceMacAddress()))) {
                    ok = true;
                    break;
                }
            }
            if (ok) {
                cdm.startObservingDevicePresence(m);
                log(str(R.string.core_log_assoc_ok, m));
            } else {
                log(str(R.string.core_log_assoc_fail, m, String.valueOf(out)));
                synchronized (assocFailed) {
                    assocFailed.add(m);
                }
            }
        } catch (Throwable t) {
            log(str(R.string.core_log_assoc_err, chain(t)));
            synchronized (assocFailed) {
                assocFailed.add(m);
            }
        }
    }

    private void observeCompanionPresence() {
        if (Build.VERSION.SDK_INT < 33) return;
        try {
            android.companion.CompanionDeviceManager cdm =
                    (android.companion.CompanionDeviceManager) app.getSystemService(
                            Context.COMPANION_DEVICE_SERVICE);
            if (cdm == null) return;
            for (android.companion.AssociationInfo a : cdm.getMyAssociations()) {
                String mac = null;
                try {
                    mac = String.valueOf(a.getDeviceMacAddress());
                } catch (Throwable ignored) {
                }
                if (mac == null) continue;
                try {
                    cdm.startObservingDevicePresence(mac);
                    log(str(R.string.core_log_cdm_presence_ok, mac));
                } catch (Throwable t) {
                    log(str(R.string.core_log_cdm_presence_fail, mac, String.valueOf(t)));
                }
            }
        } catch (Throwable t) {
            log(str(R.string.core_log_cdm_init_fail, String.valueOf(t)));
        }
    }

    // ---------- Auto-Fix ----------

    public void scheduleAutoFix(String mac, Runnable fallback) {
        if (!fixing.compareAndSet(false, true)) {
            log(str(R.string.core_log_autofix_dup));
            return;
        }
        api.execute(() -> {
            try {
                boolean a2dpReady = false;
                for (int i = 0; i < 30; i++) {
                    try {
                        BluetoothDevice d = target(mac);
                        if (d != null) {
                            Object st = HiddenApiBypass.invoke(BluetoothA2dp.class,
                                    awaitProxy(), "getCodecStatus", d);
                            if (st != null) {
                                if (selectableCount(st) >= 2 || i >= 12) {
                                    a2dpReady = true;
                                    break;
                                }
                            }
                        }
                    } catch (Throwable readErr) {
                    }
                    Thread.sleep(500);
                }
                if (!a2dpReady) {
                    tl("AUTOFIX_SKIP a2dp_not_ready");
                    return;
                }
                String[] err = new String[1];
                int r = applyWithRetry(mac, err);
                String st;
                try {
                    BluetoothDevice d = target(mac);
                    st = d == null ? "device_gone" : describeOf(d);
                } catch (Throwable e) {
                    st = "unreadable";
                }
                if (r == 2) {
                    tl("AUTOFIX_SKIP " + err[0] + " " + st);
                } else {
                    tl("AUTOFIX_" + (r == 0 ? "OK " : "FAIL:" + err[0] + " ") + st);
                    if (r != 0 && fallback != null) {
                        log(str(R.string.core_log_fallback_ui));
                        fallback.run();
                    }
                }
            } catch (Throwable t) {
                log("autoFix ERR: " + t);
            } finally {
                fixing.set(false);
            }
        });
    }

    private volatile long guardUntil;

    private boolean isAtTarget(String mac) {
        try {
            BluetoothCodecConfig cfg = buildTargetFromConfig(mac);
            if (cfg == null) return true;
            BluetoothDevice d = target(mac);
            if (d == null) return true;
            String st = describeOf(d);
            return st.contains("codec=" + codecName(cfg.getCodecType()) + " ")
                    && (cfg.getCodecType() == 4
                        || st.contains("s1=0x" + Long.toHexString(cfg.getCodecSpecific1())));
        } catch (Throwable t) {
            return true;
        }
    }

    // ---------- Utilities ----------

    private BluetoothA2dp awaitProxy() throws InterruptedException {
        if (a2dp == null && proxyLatch.getCount() > 0) {
            proxyLatch.await(3, TimeUnit.SECONDS);
        }
        return a2dp;
    }

    private BluetoothDevice target(String mac) throws Exception {
        BluetoothA2dp p = awaitProxy();
        if (p == null) return null;
        if (mac != null && !mac.isEmpty()) {
            String m = normalize(mac);
            return m == null ? null : adapter.getRemoteDevice(m);
        }
        List<BluetoothDevice> l = p.getConnectedDevices();
        return l.isEmpty() ? null : l.get(0);
    }

    private String firstConnectedMac() throws Exception {
        BluetoothA2dp p = awaitProxy();
        if (p == null) return null;
        List<BluetoothDevice> l = p.getConnectedDevices();
        return l.isEmpty() ? null : l.get(0).getAddress();
    }

    private String describeOf(BluetoothDevice d) throws Exception {
        Object status = HiddenApiBypass.invoke(BluetoothA2dp.class, awaitProxy(),
                "getCodecStatus", d);
        return status == null ? "disconnected" : describeStatus(status);
    }

    private String describeStatus(Object status) {
        try {
            Object cfg = HiddenApiBypass.getDeclaredMethod(status.getClass(),
                    "getCodecConfig").invoke(status);
            StringBuilder sb = new StringBuilder();
            if (cfg instanceof BluetoothCodecConfig) {
                BluetoothCodecConfig c = (BluetoothCodecConfig) cfg;
                sb.append("codec=").append(codecName(c.getCodecType()))
                        .append(" rate=0x").append(Long.toHexString(c.getSampleRate()))
                        .append(" bits=0x").append(Long.toHexString(c.getBitsPerSample()))
                        .append(" s1=0x").append(Long.toHexString(c.getCodecSpecific1()));
            }
            Object list = HiddenApiBypass.getDeclaredMethod(status.getClass(),
                    "getCodecsSelectableCapabilities").invoke(status);
            if (list instanceof List) {
                sb.append(" selectable=[");
                for (Object o : (List<?>) list) {
                    if (o instanceof BluetoothCodecConfig) {
                        sb.append(codecName(((BluetoothCodecConfig) o).getCodecType()))
                                .append(" ");
                    }
                }
                sb.append("]");
            }
            return sb.toString();
        } catch (Throwable t) {
            return "describe_err " + t;
        }
    }

    private static String chain(Throwable t) {
        StringBuilder sb = new StringBuilder();
        Throwable x = t;
        int depth = 0;
        while (x != null && depth < 4) {
            if (depth > 0) sb.append(" <- ");
            sb.append(x.getClass().getSimpleName()).append(": ").append(x.getMessage());
            if (x.getCause() == x) break;
            x = x.getCause();
            depth++;
        }
        return sb.toString();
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

    private static java.util.HashMap<String, String> parseKv(String s) {
        java.util.HashMap<String, String> m = new java.util.HashMap<>();
        if (s == null || s.isEmpty()) return m;
        for (String pair : s.split(";")) {
            int i = pair.indexOf('=');
            if (i > 0) m.put(pair.substring(0, i).trim(), pair.substring(i + 1).trim());
        }
        return m;
    }

    private static long parseNum(String s) {
        s = s.trim();
        return s.toLowerCase(Locale.US).startsWith("0x")
                ? Long.parseLong(s.substring(2), 16) : Long.parseLong(s);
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

    private static String safeName(BluetoothDevice d) {
        try {
            return d.getName() == null ? "?" : d.getName();
        } catch (Throwable t) {
            return "?";
        }
    }

    private void tl(String event) {
        long t = SystemClock.elapsedRealtime() - watchStart;
        String line = "[+" + t + "ms] " + event;
        synchronized (timeline) {
            timeline.addLast(line);
            while (timeline.size() > 60) timeline.removeFirst();
        }
        log(event);
    }

    public void log(String s) {
        android.util.Log.i("LHDCDirector", s);
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (logs) {
            logs.addLast(time + " " + s);
            while (logs.size() > LOG_MAX) logs.removeFirst();
        }
    }
}
