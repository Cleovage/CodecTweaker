package com.lhdcprobe;

import java.util.ArrayList;
import java.util.List;

/**
 * Detailed snapshot of a connected headphone's audio codec & Bluetooth capabilities.
 */
public final class CodecCapabilityReport {

    public static final int SOURCE_NONE = 0;
    public static final int SOURCE_DIRECT = 1;
    public static final int SOURCE_SHIZUKU = 2;
    public static final int SOURCE_AUDIOMANAGER = 3;

    public static final int TIER_STANDARD = 0;
    public static final int TIER_LOW_LATENCY = 1;
    public static final int TIER_HIRES = 2;

    public static final class CodecEntry {
        public int codecType = -1;
        public String name = "";
        public String configKey = null;
        public String sampleRates = "";
        public String bitsPerSample = "";
        public String channelModes = "";
        public String bitrate = "";
        public String adaptive = "";
        public boolean isActive = false;
        public int tier = TIER_STANDARD;
    }

    public String error = "";
    public boolean missingPermission = false;
    public String name = "";
    public String mac = "";
    public int batteryLevel = -1;
    public int transportType = 0;
    public final List<String> profiles = new ArrayList<>();
    public int optionalCodecsSupported = -1;
    public int optionalCodecsEnabled = -1;
    public int detectionSource = SOURCE_NONE;
    public String audioOutputSummary = "";
    public CodecEntry activeCodec = null;
    public final List<CodecEntry> supportedCodecs = new ArrayList<>();
    public final List<CodecEntry> phoneOnlyCodecs = new ArrayList<>();
}
