package com.lhdcprobe;

import android.Manifest;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothCodecConfig;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.os.Build;
import android.os.IBinder;
import android.os.IInterface;
import android.os.ParcelUuid;
import android.text.TextUtils;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;

/**
 * Inspects real connected headphone Bluetooth audio capabilities:
 * - Supported codecs (intersection of headphone & phone via getCodecsSelectableCapabilities)
 * - Phone-only codecs (from getCodecsLocalCapabilities minus selectable)
 * - Active codec, sample rates, bit depths, channel modes, bitrate mode
 * - Optional/HD codec support & toggle state, battery level, Bluetooth transport & profiles
 * - AudioManager Bluetooth output device capabilities (available even without hidden A2DP access)
 * Transparently falls back to Shizuku Binder wrapping when direct hidden API calls are restricted.
 */
public final class HeadphoneCapabilityDetector {

    private static final Object SHIZUKU_LOCK = new Object();
    private static Field sServiceField;

    private HeadphoneCapabilityDetector() {
    }

    /** Calls a hidden method on BluetoothA2dp directly, falling back to Shizuku if permitted. */
    public static Object invokeA2dpWithFallback(BluetoothA2dp proxy,
                                                int[] sourceOut,
                                                String method,
                                                Object... args) throws Exception {
        try {
            Object res = HiddenApiBypass.invoke(BluetoothA2dp.class, proxy, method, args);
            if (sourceOut != null && sourceOut.length > 0) {
                sourceOut[0] = CodecCapabilityReport.SOURCE_DIRECT;
            }
            return res;
        } catch (Throwable directErr) {
            if (!canUseShizuku()) {
                if (directErr instanceof Exception) throw (Exception) directErr;
                throw new RuntimeException(directErr);
            }
            synchronized (SHIZUKU_LOCK) {
                Field f = findServiceField();
                Object orig = f.get(proxy);
                Object wrapped = wrapShizuku(orig);
                f.set(proxy, wrapped);
                try {
                    Object res = HiddenApiBypass.invoke(BluetoothA2dp.class, proxy, method, args);
                    if (sourceOut != null && sourceOut.length > 0) {
                        sourceOut[0] = CodecCapabilityReport.SOURCE_SHIZUKU;
                    }
                    return res;
                } finally {
                    f.set(proxy, orig);
                }
            }
        }
    }

    private static boolean canUseShizuku() {
        try {
            return Shizuku.pingBinder()
                    && !Shizuku.isPreV11()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Field findServiceField() throws Exception {
        if (sServiceField != null) return sServiceField;
        for (Field f : HiddenApiBypass.getInstanceFields(BluetoothA2dp.class)) {
            if ("mService".equals(f.getName())) {
                f.setAccessible(true);
                sServiceField = f;
                break;
            }
        }
        if (sServiceField == null) throw new IllegalStateException("BluetoothA2dp.mService not found");
        return sServiceField;
    }

    private static Object wrapShizuku(Object rawService) throws Exception {
        Class<?> iface = rawService.getClass().getInterfaces()[0];
        IBinder binder = new ShizukuBinderWrapper(((IInterface) rawService).asBinder());
        Class<?> stub = Class.forName(iface.getName() + "$Stub");
        return HiddenApiBypass.invoke(stub, null, "asInterface", binder);
    }

    /** Full inspection of the currently connected headphone's capabilities. */
    public static CodecCapabilityReport inspect(Context app,
                                                BluetoothAdapter adapter,
                                                BluetoothA2dp proxy,
                                                java.util.function.Supplier<String> adaptiveProbe) {
        CodecCapabilityReport report = new CodecCapabilityReport();
        if (adapter == null) {
            report.error = LocaleHelper.getString(app, R.string.core_err_bt_unavailable);
            return report;
        }
        if (!adapter.isEnabled()) {
            report.error = LocaleHelper.getString(app, R.string.core_err_bt_off);
            return report;
        }
        if (Build.VERSION.SDK_INT >= 31
                && app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            report.missingPermission = true;
            report.error = LocaleHelper.getString(app, R.string.toast_bt_perm_required);
            return report;
        }
        if (proxy == null) {
            report.error = LocaleHelper.getString(app, R.string.core_err_a2dp_not_ready);
            return report;
        }

        List<BluetoothDevice> connected;
        try {
            connected = proxy.getConnectedDevices();
        } catch (SecurityException se) {
            report.missingPermission = true;
            report.error = LocaleHelper.getString(app, R.string.toast_bt_perm_required);
            return report;
        }
        if (connected == null || connected.isEmpty()) {
            report.audioOutputSummary = inspectAudioManagerOutput(app);
            report.error = LocaleHelper.getString(app, R.string.core_err_not_connected);
            return report;
        }

        BluetoothDevice dev = connected.get(0);
        report.mac = dev.getAddress();
        report.name = safeName(dev);
        report.batteryLevel = readBatteryLevel(dev);
        report.transportType = safeDeviceType(dev);
        report.profiles.addAll(detectProfiles(app, dev));
        report.audioOutputSummary = inspectAudioManagerOutput(app);

        int[] sourceOut = new int[]{CodecCapabilityReport.SOURCE_NONE};
        try {
            Object status = invokeA2dpWithFallback(proxy, sourceOut, "getCodecStatus", dev);
            report.detectionSource = sourceOut[0];
            if (status != null) {
                populateFromCodecStatus(app, status, report, adaptiveProbe);
            }
            readOptionalCodecFlags(proxy, dev, report);
        } catch (Throwable t) {
            if (!report.audioOutputSummary.isEmpty()) {
                report.detectionSource = CodecCapabilityReport.SOURCE_AUDIOMANAGER;
            }
        }

        if (!report.supportedCodecs.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (CodecCapabilityReport.CodecEntry e : report.supportedCodecs) {
                names.add(e.name);
            }
            Config.setDetectedCodecs(app, report.mac, names);
        }
        return report;
    }

    private static void populateFromCodecStatus(Context app,
                                                Object status,
                                                CodecCapabilityReport report,
                                                java.util.function.Supplier<String> adaptiveProbe)
            throws Exception {
        int activeType = -1;
        Object cfgObj = HiddenApiBypass.getDeclaredMethod(status.getClass(), "getCodecConfig")
                .invoke(status);
        if (cfgObj instanceof BluetoothCodecConfig) {
            BluetoothCodecConfig activeCfg = (BluetoothCodecConfig) cfgObj;
            activeType = activeCfg.getCodecType();
            CodecCapabilityReport.CodecEntry activeEntry = toEntry(app, activeCfg, true);
            if (activeCfg.getCodecSpecific1() == 0x8004L
                    && activeEntry.name.toUpperCase(Locale.US).startsWith("LHDC")
                    && adaptiveProbe != null) {
                activeEntry.adaptive = adaptiveProbe.get();
            }
            report.activeCodec = activeEntry;
        }

        // Selectable capabilities = codecs supported by BOTH the headphones and this phone
        Map<Integer, CodecCapabilityReport.CodecEntry> selectableMap = new LinkedHashMap<>();
        Object selObj = HiddenApiBypass.getDeclaredMethod(status.getClass(),
                "getCodecsSelectableCapabilities").invoke(status);
        if (selObj instanceof List) {
            for (Object o : (List<?>) selObj) {
                if (o instanceof BluetoothCodecConfig) {
                    BluetoothCodecConfig c = (BluetoothCodecConfig) o;
                    int type = c.getCodecType();
                    if (!selectableMap.containsKey(type)) {
                        selectableMap.put(type, toEntry(app, c, type == activeType));
                    }
                }
            }
        }
        List<CodecCapabilityReport.CodecEntry> sorted = new ArrayList<>(selectableMap.values());
        Collections.sort(sorted, (a, b) -> {
            if (a.isActive != b.isActive) return a.isActive ? -1 : 1;
            if (a.tier != b.tier) return Integer.compare(b.tier, a.tier);
            return a.name.compareToIgnoreCase(b.name);
        });
        report.supportedCodecs.addAll(sorted);

        // Local capabilities = all codecs the phone supports; subtract headphone-supported ones
        try {
            Object localObj = HiddenApiBypass.getDeclaredMethod(status.getClass(),
                    "getCodecsLocalCapabilities").invoke(status);
            if (localObj instanceof List) {
                Map<Integer, CodecCapabilityReport.CodecEntry> localOnly = new LinkedHashMap<>();
                for (Object o : (List<?>) localObj) {
                    if (o instanceof BluetoothCodecConfig) {
                        BluetoothCodecConfig c = (BluetoothCodecConfig) o;
                        int type = c.getCodecType();
                        if (!selectableMap.containsKey(type) && !localOnly.containsKey(type)) {
                            localOnly.put(type, toEntry(app, c, false));
                        }
                    }
                }
                List<CodecCapabilityReport.CodecEntry> phoneOnly = new ArrayList<>(localOnly.values());
                Collections.sort(phoneOnly, (a, b) -> {
                    if (a.tier != b.tier) return Integer.compare(b.tier, a.tier);
                    return a.name.compareToIgnoreCase(b.name);
                });
                report.phoneOnlyCodecs.addAll(phoneOnly);
            }
        } catch (Throwable ignored) {
        }
    }

    private static CodecCapabilityReport.CodecEntry toEntry(Context app,
                                                            BluetoothCodecConfig c,
                                                            boolean active) {
        CodecCapabilityReport.CodecEntry e = new CodecCapabilityReport.CodecEntry();
        e.codecType = c.getCodecType();
        e.name = resolveCodecName(c);
        e.configKey = Config.configKeyForCodecType(e.codecType);
        e.sampleRates = formatSampleRates(c.getSampleRate());
        e.bitsPerSample = formatBits(c.getBitsPerSample());
        e.channelModes = formatChannels(app, c.getChannelMode());
        e.bitrate = DirectorCore.bitrateLabel(app, e.codecType, c.getCodecSpecific1());
        e.isActive = active;
        e.tier = classifyTier(e.codecType, e.name);
        return e;
    }

    private static void readOptionalCodecFlags(BluetoothA2dp proxy,
                                               BluetoothDevice dev,
                                               CodecCapabilityReport report) {
        try {
            Object sup = invokeA2dpWithFallback(proxy, null, "isOptionalCodecsSupported", dev);
            if (sup instanceof Integer) {
                report.optionalCodecsSupported = (Integer) sup;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object en = invokeA2dpWithFallback(proxy, null, "isOptionalCodecsEnabled", dev);
            if (en instanceof Integer) {
                report.optionalCodecsEnabled = (Integer) en;
            }
        } catch (Throwable ignored) {
        }
    }

    public static int readBatteryLevel(BluetoothDevice dev) {
        try {
            Object val = HiddenApiBypass.invoke(BluetoothDevice.class, dev, "getBatteryLevel");
            if (val instanceof Integer) {
                int pct = (Integer) val;
                if (pct >= 0 && pct <= 100) return pct;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static int safeDeviceType(BluetoothDevice dev) {
        try {
            return dev.getType();
        } catch (Throwable ignored) {
            return BluetoothDevice.DEVICE_TYPE_UNKNOWN;
        }
    }

    private static List<String> detectProfiles(Context app, BluetoothDevice dev) {
        Set<String> profiles = new LinkedHashSet<>();
        profiles.add("A2DP");
        try {
            BluetoothManager bm = (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
            if (bm != null) {
                if (containsDevice(bm.getConnectedDevices(BluetoothProfile.HEADSET), dev)) {
                    profiles.add("HFP");
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    try {
                        if (containsDevice(bm.getConnectedDevices(BluetoothProfile.LE_AUDIO), dev)) {
                            profiles.add("LE Audio");
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            ParcelUuid[] uuids = dev.getUuids();
            if (uuids != null) {
                for (ParcelUuid pu : uuids) {
                    if (pu == null || pu.getUuid() == null) continue;
                    String u = pu.getUuid().toString().toLowerCase(Locale.US);
                    if (u.startsWith("0000110b")) profiles.add("A2DP");
                    else if (u.startsWith("0000111e")) profiles.add("HFP");
                    else if (u.startsWith("00001108")) profiles.add("HSP");
                    else if (u.startsWith("0000110e") || u.startsWith("0000110c")) profiles.add("AVRCP");
                    else if (u.startsWith("0000184e") || u.startsWith("0000184f")
                            || u.startsWith("00001850") || u.startsWith("00001853")) {
                        profiles.add("LE Audio");
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return new ArrayList<>(profiles);
    }

    private static boolean containsDevice(List<BluetoothDevice> list, BluetoothDevice target) {
        if (list == null || target == null || target.getAddress() == null) return false;
        for (BluetoothDevice d : list) {
            if (d != null && target.getAddress().equalsIgnoreCase(d.getAddress())) return true;
        }
        return false;
    }

    private static String inspectAudioManagerOutput(Context app) {
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return "";
            AudioDeviceInfo[] outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
            for (AudioDeviceInfo info : outputs) {
                int t = info.getType();
                boolean isBt = t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                        || (Build.VERSION.SDK_INT >= 31 && (t == AudioDeviceInfo.TYPE_BLE_HEADSET
                        || t == AudioDeviceInfo.TYPE_BLE_SPEAKER));
                if (!isBt) continue;
                StringBuilder sb = new StringBuilder();
                CharSequence prod = info.getProductName();
                if (prod != null && prod.length() > 0) sb.append(prod);
                int[] rates = info.getSampleRates();
                if (rates != null && rates.length > 0) {
                    if (sb.length() > 0) sb.append(" · ");
                    for (int i = 0; i < rates.length; i++) {
                        if (i > 0) sb.append("/");
                        sb.append(formatHz(rates[i]));
                    }
                }
                int[] encs = info.getEncodings();
                if (encs != null && encs.length > 0) {
                    Set<String> encNames = new LinkedHashSet<>();
                    for (int enc : encs) {
                        String n = encodingName(enc);
                        if (n != null) encNames.add(n);
                    }
                    if (!encNames.isEmpty()) {
                        if (sb.length() > 0) sb.append(" · ");
                        sb.append(TextUtils.join("/", encNames));
                    }
                }
                return sb.toString();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String formatHz(int hz) {
        if (hz % 1000 == 0) return (hz / 1000) + "kHz";
        return String.format(Locale.US, "%.1fkHz", hz / 1000.0);
    }

    private static String encodingName(int enc) {
        switch (enc) {
            case AudioFormat.ENCODING_PCM_16BIT: return "PCM16";
            case AudioFormat.ENCODING_PCM_24BIT_PACKED: return "PCM24";
            case AudioFormat.ENCODING_PCM_32BIT: return "PCM32";
            case AudioFormat.ENCODING_PCM_FLOAT: return "Float";
            case AudioFormat.ENCODING_OPUS: return "Opus";
            default: return null;
        }
    }

    /** Resolves codec name using known mappings + Android ROM's own getCodecName() fallback. */
    public static String resolveCodecName(BluetoothCodecConfig cfg) {
        if (cfg == null) return "Unknown";
        int type = cfg.getCodecType();
        String known = knownCodecName(type);
        if (known != null) return known;
        try {
            Object raw = HiddenApiBypass.invoke(BluetoothCodecConfig.class, cfg, "getCodecName");
            if (raw instanceof String) {
                String s = ((String) raw).trim();
                if (!s.isEmpty()
                        && !s.toUpperCase(Locale.US).contains("INVALID")
                        && !s.toUpperCase(Locale.US).contains("UNKNOWN")) {
                    return s;
                }
            }
        } catch (Throwable ignored) {
        }
        return "vendor(" + type + ")";
    }

    public static String knownCodecName(int type) {
        switch (type) {
            case 0: return "SBC";
            case 1: return "AAC";
            case 2: return "aptX";
            case 3: return "aptX HD";
            case 4: return "LDAC";
            case 5: return "LC3";
            case 6: return "Opus";
            case 7: return "aptX Adaptive";
            case 12: return "LHDC V2";
            case 13: return "LHDC V3/V4";
            case 19: return "LHDC V5";
            case 20: return "MIHC";
            default: return null;
        }
    }

    private static int classifyTier(int type, String name) {
        String upper = name == null ? "" : name.toUpperCase(Locale.US);
        if (type == 4 || type == 3 || type == 12 || type == 13 || type == 19 || type == 20
                || upper.contains("LDAC") || upper.contains("LHDC")
                || upper.contains("APTX HD") || upper.contains("LOSSLESS")
                || upper.contains("MIHC") || upper.contains("L2HC") || upper.contains("SSC")) {
            return CodecCapabilityReport.TIER_HIRES;
        }
        if (type == 7 || type == 5 || upper.contains("ADAPTIVE")
                || upper.contains("LC3") || upper.contains("LL") || upper.contains("TWS")) {
            return CodecCapabilityReport.TIER_LOW_LATENCY;
        }
        return CodecCapabilityReport.TIER_STANDARD;
    }

    public static String formatSampleRates(int mask) {
        StringBuilder sb = new StringBuilder();
        int[][] tab = {
                {0x1, 44100}, {0x2, 48000}, {0x4, 88200},
                {0x8, 96000}, {0x10, 176400}, {0x20, 192000}
        };
        for (int[] e : tab) {
            if ((mask & e[0]) != 0) {
                if (sb.length() > 0) sb.append(" / ");
                sb.append(formatHz(e[1]));
            }
        }
        return sb.length() > 0 ? sb.toString() : "—";
    }

    public static String formatBits(int mask) {
        StringBuilder sb = new StringBuilder();
        int[][] tab = {{0x1, 16}, {0x2, 24}, {0x4, 32}};
        for (int[] e : tab) {
            if ((mask & e[0]) != 0) {
                if (sb.length() > 0) sb.append(" / ");
                sb.append(e[1]).append("-bit");
            }
        }
        return sb.length() > 0 ? sb.toString() : "—";
    }

    public static String formatChannels(Context app, int mask) {
        StringBuilder sb = new StringBuilder();
        if ((mask & BluetoothCodecConfig.CHANNEL_MODE_MONO) != 0) {
            sb.append(LocaleHelper.getString(app, R.string.inspector_channel_mono));
        }
        if ((mask & BluetoothCodecConfig.CHANNEL_MODE_STEREO) != 0) {
            if (sb.length() > 0) sb.append(" / ");
            sb.append(LocaleHelper.getString(app, R.string.inspector_channel_stereo));
        }
        return sb.length() > 0 ? sb.toString() : "—";
    }

    private static String safeName(BluetoothDevice d) {
        try {
            return d.getName() == null ? "?" : d.getName();
        } catch (Throwable t) {
            return "?";
        }
    }
}
