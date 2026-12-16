/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.kernel;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.text.TextUtils;
import android.util.Log;

import androidx.preference.PreferenceManager;

import org.lineageos.device.settings.utils.FileUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Kernel manager backend: reads and writes the cpufreq, hotplug, kgsl and zram
 * nodes, and keeps the user's choices for the boot restore.
 *
 * Frequency limits do not go to scaling_min/max_freq or the kgsl devfreq
 * min/max_freq: the power HAL owns those (powerhint.json caps them on screen
 * off and raises the floors on every touch), so anything written there is
 * overwritten within seconds. Instead:
 *  - CPU limits go through msm_performance cpu_min/max_freq, which hold their
 *    own freq QoS requests on each policy; the kernel combines them with the
 *    power HAL's (max of the floors, min of the caps).
 *  - GPU limits go through kgsl min/max_pwrlevel, which kgsl applies on top of
 *    the devfreq range the power HAL writes.
 *
 * ZRAM cannot be resized from the app: swapoff/swapon need CAP_SYS_ADMIN. The
 * app stores the size/algorithm in persist props and pokes a trigger prop;
 * init then runs /vendor/bin/init.kernel_manager.zram.sh (see
 * init.kernel_manager.rc).
 */
public final class KernelController {
    private static final String TAG = "KernelController";

    // ===== Nodes =====
    private static final String CPU_DIR = "/sys/devices/system/cpu";
    private static final String CPUFREQ_DIR = CPU_DIR + "/cpufreq";
    private static final String MSM_PERF_DIR = "/sys/kernel/msm_performance/parameters";
    static final String MSM_PERF_MIN = MSM_PERF_DIR + "/cpu_min_freq";
    static final String MSM_PERF_MAX = MSM_PERF_DIR + "/cpu_max_freq";
    /** Freq QoS ceiling; msm_performance clamps larger values to this. */
    private static final long FREQ_QOS_MAX = Integer.MAX_VALUE;

    private static final String KGSL_DIR = "/sys/class/kgsl/kgsl-3d0";
    private static final String GPU_FREQS = KGSL_DIR + "/gpu_available_frequencies";
    private static final String GPU_MAX_LEVEL = KGSL_DIR + "/max_pwrlevel";
    private static final String GPU_MIN_LEVEL = KGSL_DIR + "/min_pwrlevel";
    private static final String GPU_NUM_LEVELS = KGSL_DIR + "/num_pwrlevels";
    private static final String GPU_GOVERNOR = KGSL_DIR + "/devfreq/governor";
    private static final String GPU_GOVERNORS = KGSL_DIR + "/devfreq/available_governors";
    private static final String GPU_MODEL = KGSL_DIR + "/gpu_model";
    private static final String GPU_BUSY = KGSL_DIR + "/gpu_busy_percentage";
    private static final String GPU_CLK = KGSL_DIR + "/gpuclk";
    private static final String GPU_DEVFREQ_CUR = KGSL_DIR + "/devfreq/cur_freq";
    private static final String GPU_TEMP = KGSL_DIR + "/temp";
    private static final String GPU_THERMAL_LEVEL = KGSL_DIR + "/thermal_pwrlevel";
    private static final String GPU_BUS_SPLIT = KGSL_DIR + "/bus_split";
    private static final String PROC_STAT = "/proc/stat";
    private static final String THERMAL_DIR = "/sys/class/thermal";
    private static final String THERMAL_ZONE_FALLBACK = THERMAL_DIR + "/thermal_zone0/temp";
    private static volatile List<ThermalZone> sCpuThermalZones;

    private static final String ZRAM_DIR = "/sys/block/zram0";
    private static final String ZRAM_DISKSIZE = ZRAM_DIR + "/disksize";
    private static final String ZRAM_ALGO = ZRAM_DIR + "/comp_algorithm";
    private static final String MEMINFO = "/proc/meminfo";

    // ===== Props (labelled exported_system_prop in system_ext property_contexts) =====
    public static final String PROP_ZRAM_SIZE = "persist.sys.device_settings.zram_size";
    public static final String PROP_ZRAM_ALGO = "persist.sys.device_settings.zram_algo";
    public static final String PROP_ZRAM_APPLY = "sys.device_settings.zram_apply";
    /** Set by init.device.settings.rc once the QTI post-boot script is done. */
    private static final String PROP_POST_BOOT_DONE = "sys.device_settings.post_boot_done";

    // ===== Prefs =====
    public static final String KEY_APPLY_ON_BOOT = "km_apply_on_boot";
    private static final String KEY_CPU_MIN = "km_cpu_min_";      // + policy
    private static final String KEY_CPU_MAX = "km_cpu_max_";      // + policy
    private static final String KEY_CPU_GOVERNOR = "km_cpu_governor_"; // + policy
    private static final String KEY_CORE_ONLINE = "km_core_online_"; // + cpu
    private static final String KEY_GPU_MIN = "km_gpu_min";
    private static final String KEY_GPU_MAX = "km_gpu_max";
    private static final String KEY_GPU_GOVERNOR = "km_gpu_governor";
    private static final String KEY_GPU_BUS_SPLIT = "km_gpu_bus_split";

    public static final String DEFAULT_CPU_GOVERNOR = "walt";
    public static final String DEFAULT_GPU_GOVERNOR = "msm-adreno-tz";
    /** ZRAM slider steps; 0 disables swap. */
    public static final int[] ZRAM_STEPS = {0, 25, 50, 75, 100};

    private static final long POST_BOOT_TIMEOUT_MS = 120_000;

    private KernelController() {}

    // ======================================================================
    // CPU
    // ======================================================================

    /** One cpufreq policy. */
    public static final class Cluster {
        public final int policy;
        public final int[] cpus;
        /** Little / Big / Prime. */
        public final String kind;
        /** "CPU0–5". */
        public final String range;
        /** "Little · CPU0–5". */
        public final String label;

        Cluster(int policy, int[] cpus, String kind, String range) {
            this.policy = policy;
            this.cpus = cpus;
            this.kind = kind;
            this.range = range;
            this.label = kind + " · " + range;
        }

        public int firstCpu() {
            return cpus.length > 0 ? cpus[0] : policy;
        }
    }

    /**
     * Discovers the cpufreq policies, ordered by policy number. related_cpus
     * lists every core of the policy, online or not, so the topology does not
     * change when cores are hotplugged.
     */
    public static List<Cluster> getClusters() {
        List<Integer> policies = new ArrayList<>();
        File[] dirs = new File(CPUFREQ_DIR).listFiles();
        if (dirs != null) {
            for (File f : dirs) {
                String name = f.getName();
                if (!name.startsWith("policy")) continue;
                try {
                    policies.add(Integer.parseInt(name.substring(6)));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        Collections.sort(policies);

        List<Cluster> clusters = new ArrayList<>();
        for (int i = 0; i < policies.size(); i++) {
            int policy = policies.get(i);
            int[] cpus = parseCpuList(read(policyNode(policy, "related_cpus")));
            if (cpus.length == 0) {
                // Every attribute of a policy whose cores are all offline reads
                // EBUSY. Policies are named after their first cpu and clusters
                // are contiguous, so the policy spans up to the next one.
                int next = i + 1 < policies.size() ? policies.get(i + 1)
                        : lastPossibleCpu() + 1;
                cpus = cpuSpan(policy, next);
            }
            clusters.add(new Cluster(policy, cpus,
                    clusterKind(i, policies.size()), cpuRange(cpus)));
        }
        return clusters;
    }

    /** cpus [first, end), or just {first} when end is not past it. */
    static int[] cpuSpan(int first, int end) {
        if (end <= first) return new int[] {first};
        int[] out = new int[end - first];
        for (int i = 0; i < out.length; i++) out[i] = first + i;
        return out;
    }

    private static int lastPossibleCpu() {
        int[] possible = parseCpuList(read(CPU_DIR + "/possible"));
        int max = -1;
        for (int c : possible) max = Math.max(max, c);
        return max;
    }

    /** Little / Big / Prime by position: lowest policy is little, highest prime. */
    static String clusterKind(int index, int count) {
        if (count <= 1) return "CPU";
        if (index == 0) return "Little";
        if (index == count - 1) return count == 2 ? "Big" : "Prime";
        return "Big";
    }

    static String cpuRange(int[] cpus) {
        if (cpus.length == 1) return "CPU" + cpus[0];
        return "CPU" + cpus[0] + "–" + cpus[cpus.length - 1];
    }

    /** Parses "0 1 2 3" or "0-3,6" style cpu lists. */
    static int[] parseCpuList(String raw) {
        if (TextUtils.isEmpty(raw)) return new int[0];
        List<Integer> out = new ArrayList<>();
        for (String part : raw.trim().split("[\\s,]+")) {
            if (part.isEmpty()) continue;
            try {
                int dash = part.indexOf('-');
                if (dash > 0) {
                    int a = Integer.parseInt(part.substring(0, dash));
                    int b = Integer.parseInt(part.substring(dash + 1));
                    for (int c = a; c <= b; c++) out.add(c);
                } else {
                    out.add(Integer.parseInt(part));
                }
            } catch (NumberFormatException ignored) {
            }
        }
        int[] arr = new int[out.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = out.get(i);
        return arr;
    }

    /**
     * Available frequencies (kHz), ascending, de-duplicated. Since 6.12 the
     * SCMI cpufreq driver marks every OPP above the sustained frequency as a
     * boost OPP and lists it in scaling_boost_frequencies instead (4.32 GHz on
     * the prime cluster). Boost is on, so the policy still reaches them.
     */
    public static List<Long> getCpuFrequencies(int policy) {
        return parseFreqs(read(policyNode(policy, "scaling_available_frequencies"))
                + " " + read(policyNode(policy, "scaling_boost_frequencies")));
    }

    public static List<String> getCpuGovernors(int policy) {
        return splitWords(read(policyNode(policy, "scaling_available_governors")));
    }

    public static String getCpuGovernor(int policy) {
        return read(policyNode(policy, "scaling_governor"));
    }

    /** Sets the governor of one policy only. */
    public static boolean setCpuGovernor(int policy, String governor) {
        if (TextUtils.isEmpty(governor)) return false;
        return write(policyNode(policy, "scaling_governor"), governor);
    }

    /**
     * User floor for the policy (kHz). Falls back to scaling_min_freq when
     * msm_performance is missing. 0 means "no floor".
     */
    public static long getCpuMinLimit(Cluster c) {
        if (hasMsmPerf()) {
            Long v = parseCpuMap(read(MSM_PERF_MIN), c.firstCpu());
            if (v != null) return v;
        }
        return parseLong(read(policyNode(c.policy, "scaling_min_freq")), 0);
    }

    /**
     * User cap for the policy (kHz). FREQ_QOS_MAX or above means "no cap".
     *
     * msm_performance only sets up its QoS requests on the first write to
     * cpu_min/max_freq; until then cpu_max_freq reads "0" for every cpu.
     * A 0 cap is never valid, so it means no cap rather than the lowest step.
     */
    public static long getCpuMaxLimit(Cluster c) {
        if (hasMsmPerf()) {
            Long v = parseCpuMap(read(MSM_PERF_MAX), c.firstCpu());
            return (v == null || v <= 0) ? FREQ_QOS_MAX : v;
        }
        return parseLong(read(policyNode(c.policy, "scaling_max_freq")), FREQ_QOS_MAX);
    }

    /**
     * What the policy is actually allowed to reach right now (kHz): the lowest
     * of every max request, i.e. this app's cap, thermal-engine's cooling
     * device and the power HAL's screen-off/low-power caps.
     */
    public static long getCpuEffectiveMax(Cluster c) {
        return parseLong(read(policyNode(c.policy, "scaling_max_freq")), 0);
    }

    public static boolean setCpuMinLimit(Cluster c, long khz) {
        if (hasMsmPerf()) return write(MSM_PERF_MIN, cpuMap(c, khz));
        return write(policyNode(c.policy, "scaling_min_freq"), Long.toString(khz));
    }

    public static boolean setCpuMaxLimit(Cluster c, long khz) {
        if (hasMsmPerf()) return write(MSM_PERF_MAX, cpuMap(c, khz));
        return write(policyNode(c.policy, "scaling_max_freq"), Long.toString(khz));
    }

    /** "cpu:freq" for every cpu of the cluster, the format msm_performance expects. */
    static String cpuMap(Cluster c, long khz) {
        StringBuilder sb = new StringBuilder();
        for (int cpu : c.cpus) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(cpu).append(':').append(khz);
        }
        return sb.toString();
    }

    /** Parses msm_performance "0:300000 1:300000 ..." and returns the value for cpu. */
    static Long parseCpuMap(String raw, int cpu) {
        if (TextUtils.isEmpty(raw)) return null;
        for (String tok : raw.trim().split("\\s+")) {
            int colon = tok.indexOf(':');
            if (colon <= 0) continue;
            try {
                if (Integer.parseInt(tok.substring(0, colon)) == cpu) {
                    return Long.parseLong(tok.substring(colon + 1));
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }

    private static boolean hasMsmPerf() {
        return new File(MSM_PERF_MAX).exists() && new File(MSM_PERF_MIN).exists();
    }

    // ----- Cores -----

    public static int getCpuCount() {
        int max = -1;
        for (Cluster c : getClusters()) {
            for (int cpu : c.cpus) max = Math.max(max, cpu);
        }
        return max + 1;
    }

    /** cpu0 has no online node on arm64 (it cannot be unplugged). */
    public static boolean isCoreToggleable(int cpu) {
        return cpu != 0 && new File(coreNode(cpu)).exists();
    }

    public static boolean isCoreOnline(int cpu) {
        if (!new File(coreNode(cpu)).exists()) return true;
        return "1".equals(read(coreNode(cpu)));
    }

    public static boolean setCoreOnline(int cpu, boolean online) {
        if (!isCoreToggleable(cpu)) return false;
        return write(coreNode(cpu), online ? "1" : "0");
    }

    /** Current frequency of a single core in kHz, or -1 if offline/unavailable. */
    public static long getCoreCurrentFreqKhz(int cpu) {
        if (!isCoreOnline(cpu)) return -1;
        long cur = parseLong(read(CPU_DIR + "/cpu" + cpu + "/cpufreq/scaling_cur_freq"), -1);
        if (cur > 0) return cur;
        return parseLong(read(CPU_DIR + "/cpu" + cpu + "/cpufreq/cpuinfo_cur_freq"), -1);
    }

    /** Current frequency of the cluster's first online core in kHz, or -1 if all offline. */
    public static long getClusterCurrentFreqKhz(Cluster c) {
        for (int cpu : c.cpus) {
            long khz = getCoreCurrentFreqKhz(cpu);
            if (khz > 0) return khz;
        }
        return parseLong(read(policyNode(c.policy, "scaling_cur_freq")), -1);
    }

    /** Raw /proc/stat CPU time sample for delta usage calculations. */
    public static final class CpuStatSample {
        public final long totalTime;
        public final long idleTime;
        public final long[] coreTotal;
        public final long[] coreIdle;

        CpuStatSample(long totalTime, long idleTime, long[] coreTotal, long[] coreIdle) {
            this.totalTime = totalTime;
            this.idleTime = idleTime;
            this.coreTotal = coreTotal;
            this.coreIdle = coreIdle;
        }

        /** Overall CPU usage percentage [0..100], or -1 if insufficient delta. */
        public int overallUsageSince(CpuStatSample prev) {
            if (prev == null) return -1;
            long dTotal = totalTime - prev.totalTime;
            long dIdle = idleTime - prev.idleTime;
            if (dTotal <= 0) return -1;
            return (int) Math.max(0, Math.min(100, Math.round(100.0 * (dTotal - dIdle) / dTotal)));
        }

        /** Per-core CPU usage percentage [0..100], or -1 if offline/unavailable. */
        public int coreUsageSince(CpuStatSample prev, int cpu) {
            if (prev == null || cpu < 0 || cpu >= coreTotal.length || cpu >= prev.coreTotal.length) {
                return -1;
            }
            if (coreTotal[cpu] <= 0 || prev.coreTotal[cpu] <= 0) return -1;
            long dTotal = coreTotal[cpu] - prev.coreTotal[cpu];
            long dIdle = coreIdle[cpu] - prev.coreIdle[cpu];
            if (dTotal <= 0) return -1;
            return (int) Math.max(0, Math.min(100, Math.round(100.0 * (dTotal - dIdle) / dTotal)));
        }
    }

    public static CpuStatSample sampleCpuStats(int cpuCount) {
        String raw = readAll(PROC_STAT);
        if (raw == null) return null;
        long total = 0;
        long idle = 0;
        long[] coreTotal = new long[Math.max(cpuCount, 0)];
        long[] coreIdle = new long[Math.max(cpuCount, 0)];
        for (String line : raw.split("\n")) {
            if (line.startsWith("cpu ")) {
                long[] parsed = parseProcStatTimes(line);
                if (parsed != null) {
                    total = parsed[0];
                    idle = parsed[1];
                }
            } else if (line.startsWith("cpu") && line.length() > 3 && Character.isDigit(line.charAt(3))) {
                int sp = line.indexOf(' ');
                if (sp > 3) {
                    int cpu = (int) parseLong(line.substring(3, sp), -1);
                    if (cpu >= 0 && cpu < coreTotal.length) {
                        long[] parsed = parseProcStatTimes(line);
                        if (parsed != null) {
                            coreTotal[cpu] = parsed[0];
                            coreIdle[cpu] = parsed[1];
                        }
                    }
                }
            }
        }
        return total > 0 ? new CpuStatSample(total, idle, coreTotal, coreIdle) : null;
    }

    private static long[] parseProcStatTimes(String line) {
        String[] parts = line.trim().split("\\s+");
        if (parts.length < 5) return null;
        long user = parseLong(parts[1], 0);
        long nice = parseLong(parts[2], 0);
        long system = parseLong(parts[3], 0);
        long idle = parseLong(parts[4], 0);
        long iowait = parts.length > 5 ? parseLong(parts[5], 0) : 0;
        long irq = parts.length > 6 ? parseLong(parts[6], 0) : 0;
        long softirq = parts.length > 7 ? parseLong(parts[7], 0) : 0;
        long steal = parts.length > 8 ? parseLong(parts[8], 0) : 0;
        long total = user + nice + system + idle + iowait + irq + softirq + steal;
        return new long[] {total, idle + iowait};
    }

    private static final class ThermalZone {
        final String type;
        final String tempPath;

        ThermalZone(String type, String tempPath) {
            this.type = type;
            this.tempPath = tempPath;
        }
    }

    private static List<ThermalZone> getCpuThermalZones() {
        List<ThermalZone> cached = sCpuThermalZones;
        if (cached != null) return cached;
        List<ThermalZone> zones = new ArrayList<>();
        File[] dirs = new File(THERMAL_DIR).listFiles();
        if (dirs != null) {
            for (File dir : dirs) {
                if (!dir.getName().startsWith("thermal_zone")) continue;
                String type = read(new File(dir, "type").getAbsolutePath());
                if (type != null && type.startsWith("cpu-")) {
                    File temp = new File(dir, "temp");
                    if (temp.exists()) {
                        zones.add(new ThermalZone(type, temp.getAbsolutePath()));
                    }
                }
            }
        }
        sCpuThermalZones = zones;
        return zones;
    }

    private static double parseThermalCelsius(String rawStr) {
        long raw = parseLong(rawStr, -1);
        if (raw <= 0) return Double.NaN;
        if (raw > 1000) return raw / 1000.0;
        if (raw > 150) return raw / 10.0;
        return raw;
    }

    /** Peak CPU temperature in °C across CPU thermal zones, or Double.NaN if unavailable. */
    public static double getCpuTempCelsius() {
        double max = Double.NaN;
        for (ThermalZone zone : getCpuThermalZones()) {
            double c = parseThermalCelsius(read(zone.tempPath));
            if (!Double.isNaN(c) && (Double.isNaN(max) || c > max)) {
                max = c;
            }
        }
        if (!Double.isNaN(max)) return max;
        return parseThermalCelsius(read(THERMAL_ZONE_FALLBACK));
    }

    /** Peak temperature in °C for a specific CPU cluster index (cpu-{clusterIndex}-*), or Double.NaN. */
    public static double getClusterTempCelsius(int clusterIndex) {
        String prefix = "cpu-" + clusterIndex + "-";
        double max = Double.NaN;
        for (ThermalZone zone : getCpuThermalZones()) {
            if (!zone.type.startsWith(prefix)) continue;
            double c = parseThermalCelsius(read(zone.tempPath));
            if (!Double.isNaN(c) && (Double.isNaN(max) || c > max)) {
                max = c;
            }
        }
        return max;
    }

    private static String coreNode(int cpu) {
        return CPU_DIR + "/cpu" + cpu + "/online";
    }

    private static String policyNode(int policy, String node) {
        return CPUFREQ_DIR + "/policy" + policy + "/" + node;
    }

    // ======================================================================
    // GPU
    // ======================================================================

    /**
     * GPU frequencies (Hz) in kgsl power level order: index 0 is the fastest
     * level, so the index is the value max/min_pwrlevel take.
     */
    public static List<Long> getGpuLevels() {
        List<Long> out = new ArrayList<>();
        for (String w : splitWords(read(GPU_FREQS))) {
            long v = parseLong(w, -1);
            if (v > 0) out.add(v);
        }
        int num = (int) parseLong(read(GPU_NUM_LEVELS), out.size());
        return out.size() > num ? out.subList(0, num) : out;
    }

    public static boolean isGpuSupported() {
        return !getGpuLevels().isEmpty() && new File(GPU_MAX_LEVEL).exists();
    }

    public static int getGpuMaxLevel() {
        return (int) parseLong(read(GPU_MAX_LEVEL), 0);
    }

    public static int getGpuMinLevel() {
        return (int) parseLong(read(GPU_MIN_LEVEL), Math.max(getGpuLevels().size() - 1, 0));
    }

    public static boolean setGpuMaxLevel(int level) {
        return write(GPU_MAX_LEVEL, Integer.toString(level));
    }

    public static boolean setGpuMinLevel(int level) {
        return write(GPU_MIN_LEVEL, Integer.toString(level));
    }

    public static List<String> getGpuGovernors() {
        return splitWords(read(GPU_GOVERNORS));
    }

    public static String getGpuGovernor() {
        return read(GPU_GOVERNOR);
    }

    public static boolean setGpuGovernor(String governor) {
        if (TextUtils.isEmpty(governor)) return false;
        return write(GPU_GOVERNOR, governor);
    }

    public static String getGpuModel() {
        return read(GPU_MODEL);
    }

    /** GPU utilization percentage [0..100], or -1 if unavailable. */
    public static int getGpuUsagePercent() {
        String raw = read(GPU_BUSY);
        if (TextUtils.isEmpty(raw)) return -1;
        int pct = (int) parseLong(raw.replace("%", "").trim(), -1);
        return (pct >= 0 && pct <= 100) ? pct : -1;
    }

    /** Current GPU frequency in Hz, or -1 if unavailable. */
    public static long getGpuCurrentFreqHz() {
        long hz = parseLong(read(GPU_CLK), -1);
        if (hz > 0) return hz;
        return parseLong(read(GPU_DEVFREQ_CUR), -1);
    }

    /** GPU temperature in °C, or Double.NaN if unavailable. */
    public static double getGpuTempCelsius() {
        long raw = parseLong(read(GPU_TEMP), -1);
        if (raw <= 0) return Double.NaN;
        if (raw > 1000) return raw / 1000.0;
        if (raw > 150) return raw / 10.0;
        return raw;
    }

    public static String getGpuThermalLevel() {
        return read(GPU_THERMAL_LEVEL);
    }

    public static boolean isGpuBusSplitSupported() {
        String val = read(GPU_BUS_SPLIT);
        return "0".equals(val) || "1".equals(val);
    }

    public static boolean isGpuBusSplitWritable() {
        return FileUtils.isFileWritable(GPU_BUS_SPLIT);
    }

    public static boolean isGpuBusSplitEnabled() {
        return "1".equals(read(GPU_BUS_SPLIT));
    }

    public static boolean setGpuBusSplit(boolean enabled) {
        return write(GPU_BUS_SPLIT, enabled ? "1" : "0");
    }

    // ======================================================================
    // ZRAM
    // ======================================================================

    public static boolean isZramSupported() {
        return new File(ZRAM_DISKSIZE).exists();
    }

    /** Current disksize in bytes, 0 when zram is reset/disabled. */
    public static long getZramDisksize() {
        return parseLong(read(ZRAM_DISKSIZE), 0);
    }

    /** Algorithms the kernel offers; comp_algorithm reads "lzo [lz4] zstd". */
    public static List<String> getZramAlgorithms() {
        List<String> out = new ArrayList<>();
        for (String w : splitWords(read(ZRAM_ALGO))) {
            out.add(w.replace("[", "").replace("]", ""));
        }
        return out;
    }

    public static String getZramAlgorithm() {
        return parseActiveAlgorithm(read(ZRAM_ALGO));
    }

    static String parseActiveAlgorithm(String raw) {
        if (raw == null) return "";
        int a = raw.indexOf('[');
        int b = raw.indexOf(']', a + 1);
        return (a >= 0 && b > a) ? raw.substring(a + 1, b) : "";
    }

    /** MemTotal in bytes. */
    public static long getTotalRam() {
        String meminfo = readAll(MEMINFO);
        if (meminfo == null) return 0;
        for (String line : meminfo.split("\n")) {
            if (line.startsWith("MemTotal:")) {
                String[] parts = line.trim().split("\\s+");
                if (parts.length >= 2) return parseLong(parts[1], 0) * 1024L;
            }
        }
        return 0;
    }

    /**
     * Bytes the script will write for a slider step. Mirrors
     * init.kernel_manager.zram.sh: percent of MemTotal, rounded down to MiB.
     */
    public static long zramBytesForPercent(long totalRam, int percent) {
        long mib = (totalRam / (1024L * 1024L)) * percent / 100;
        return mib * 1024L * 1024L;
    }

    /** Slider index nearest to the current disksize. */
    public static int zramStepForSize(long disksize, long totalRam) {
        if (disksize <= 0 || totalRam <= 0) return 0;
        int best = 0;
        long bestDiff = Long.MAX_VALUE;
        for (int i = 0; i < ZRAM_STEPS.length; i++) {
            long diff = Math.abs(zramBytesForPercent(totalRam, ZRAM_STEPS[i]) - disksize);
            if (diff < bestDiff) {
                bestDiff = diff;
                best = i;
            }
        }
        return best;
    }

    /** Percent the user chose, or -1 when it was never set (vendor default). */
    public static int getSavedZramPercent() {
        String v = SystemProperties.get(PROP_ZRAM_SIZE, "");
        for (int step : ZRAM_STEPS) {
            if (Integer.toString(step).equals(v)) return step;
        }
        return -1;
    }

    public static String getSavedZramAlgorithm() {
        return SystemProperties.get(PROP_ZRAM_ALGO, "");
    }

    /**
     * Stores the config and asks init to rebuild zram0. Runs asynchronously;
     * callers poll {@link #getZramDisksize()} / {@link #getZramAlgorithm()}.
     */
    public static void commitZram(int percent, String algorithm) {
        SystemProperties.set(PROP_ZRAM_SIZE, Integer.toString(percent));
        SystemProperties.set(PROP_ZRAM_ALGO, algorithm == null ? "" : algorithm);
        triggerZramApply();
    }

    /** Clears the user config and rebuilds zram0 with the vendor default (50%, lz4). */
    public static void resetZram() {
        SystemProperties.set(PROP_ZRAM_SIZE, "");
        SystemProperties.set(PROP_ZRAM_ALGO, "");
        triggerZramApply();
    }

    private static void triggerZramApply() {
        // Fresh value every time so the init property trigger always fires.
        SystemProperties.set(PROP_ZRAM_APPLY, Long.toString(SystemClock.elapsedRealtime()));
    }

    // ======================================================================
    // Persistence
    // ======================================================================

    public static SharedPreferences prefs(Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context);
    }

    public static void saveCpuMin(Context ctx, int policy, long khz) {
        prefs(ctx).edit().putLong(KEY_CPU_MIN + policy, khz).apply();
    }

    public static void saveCpuMax(Context ctx, int policy, long khz) {
        prefs(ctx).edit().putLong(KEY_CPU_MAX + policy, khz).apply();
    }

    public static void saveCpuGovernor(Context ctx, int policy, String gov) {
        prefs(ctx).edit().putString(KEY_CPU_GOVERNOR + policy, gov).apply();
    }

    public static void saveCoreOnline(Context ctx, int cpu, boolean online) {
        prefs(ctx).edit().putBoolean(KEY_CORE_ONLINE + cpu, online).apply();
    }

    public static void saveGpuMin(Context ctx, int level) {
        prefs(ctx).edit().putInt(KEY_GPU_MIN, level).apply();
    }

    public static void saveGpuMax(Context ctx, int level) {
        prefs(ctx).edit().putInt(KEY_GPU_MAX, level).apply();
    }

    public static void saveGpuGovernor(Context ctx, String gov) {
        prefs(ctx).edit().putString(KEY_GPU_GOVERNOR, gov).apply();
    }

    public static void saveGpuBusSplit(Context ctx, boolean enabled) {
        prefs(ctx).edit().putBoolean(KEY_GPU_BUS_SPLIT, enabled).apply();
    }

    public static boolean isApplyOnBoot(Context ctx) {
        return prefs(ctx).getBoolean(KEY_APPLY_ON_BOOT, false);
    }

    /**
     * Puts every node back to the kernel default and forgets the saved values.
     *
     * @return true if a zram rebuild was requested (it completes asynchronously)
     */
    public static boolean resetAll(Context ctx) {
        for (int cpu = 0; cpu < getCpuCount(); cpu++) {
            if (isCoreToggleable(cpu) && !isCoreOnline(cpu)) setCoreOnline(cpu, true);
        }
        for (Cluster c : getClusters()) {
            setCpuMinLimit(c, 0);
            setCpuMaxLimit(c, FREQ_QOS_MAX);
        }
        for (Cluster c : getClusters()) {
            if (getCpuGovernors(c.policy).contains(DEFAULT_CPU_GOVERNOR)) {
                setCpuGovernor(c.policy, DEFAULT_CPU_GOVERNOR);
            }
        }
        if (isGpuSupported()) {
            // Max first: kgsl refuses a min level above (slower than) the max.
            setGpuMaxLevel(0);
            setGpuMinLevel(getGpuLevels().size() - 1);
            if (getGpuGovernors().contains(DEFAULT_GPU_GOVERNOR)) {
                setGpuGovernor(DEFAULT_GPU_GOVERNOR);
            }
            if (isGpuBusSplitWritable()) {
                setGpuBusSplit(true);
            }
        }

        SharedPreferences.Editor ed = prefs(ctx).edit();
        for (String key : prefs(ctx).getAll().keySet()) {
            if (key.startsWith("km_") && !KEY_APPLY_ON_BOOT.equals(key)) ed.remove(key);
        }
        ed.apply();

        if (isZramSupported() && (getSavedZramPercent() >= 0
                || !TextUtils.isEmpty(getSavedZramAlgorithm()))) {
            resetZram();
            return true;
        }
        return false;
    }

    /**
     * Re-applies the saved values after boot. Waits for the QTI post-boot
     * script first: it rewrites the governors and builds zram0 itself, and
     * would otherwise race this.
     */
    public static void restoreOnBoot(Context context) {
        final Context ctx = context.getApplicationContext();
        if (!isApplyOnBoot(ctx)) return;
        new Thread(() -> {
            waitForPostBoot();
            restoreNow(ctx);
        }, "KernelManagerRestore").start();
    }

    private static void waitForPostBoot() {
        long deadline = SystemClock.elapsedRealtime() + POST_BOOT_TIMEOUT_MS;
        while (!"1".equals(SystemProperties.get(PROP_POST_BOOT_DONE))
                && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(500);
        }
    }

    static void restoreNow(Context ctx) {
        SharedPreferences p = prefs(ctx);

        // Frequencies before hotplug: msm_performance sets up its QoS requests
        // on first write and wants every policy reachable.
        for (Cluster c : getClusters()) {
            List<Long> freqs = getCpuFrequencies(c.policy);
            long min = p.getLong(KEY_CPU_MIN + c.policy, -1);
            long max = p.getLong(KEY_CPU_MAX + c.policy, -1);
            // Max first so a raised floor is never above the old cap.
            if (max > 0 && freqs.contains(max)) setCpuMaxLimit(c, max);
            if (min > 0 && freqs.contains(min)) setCpuMinLimit(c, min);
        }
        for (Cluster c : getClusters()) {
            String gov = p.getString(KEY_CPU_GOVERNOR + c.policy, null);
            if (gov != null && getCpuGovernors(c.policy).contains(gov)) {
                setCpuGovernor(c.policy, gov);
            }
        }

        if (isGpuSupported()) {
            int levels = getGpuLevels().size();
            int max = p.getInt(KEY_GPU_MAX, -1);
            int min = p.getInt(KEY_GPU_MIN, -1);
            if (max >= 0 && max < levels) setGpuMaxLevel(max);
            if (min >= 0 && min < levels) setGpuMinLevel(min);
            String gpuGov = p.getString(KEY_GPU_GOVERNOR, null);
            if (gpuGov != null && getGpuGovernors().contains(gpuGov)) setGpuGovernor(gpuGov);
            if (p.contains(KEY_GPU_BUS_SPLIT) && isGpuBusSplitWritable()) {
                setGpuBusSplit(p.getBoolean(KEY_GPU_BUS_SPLIT, true));
            }
        }

        for (int cpu = 0; cpu < getCpuCount(); cpu++) {
            String key = KEY_CORE_ONLINE + cpu;
            if (p.contains(key) && isCoreToggleable(cpu)) {
                setCoreOnline(cpu, p.getBoolean(key, true));
            }
        }

        if (isZramSupported() && getSavedZramPercent() >= 0) {
            triggerZramApply();
        }
        Log.i(TAG, "Restored kernel manager settings");
    }

    // ======================================================================
    // Formatting / parsing helpers
    // ======================================================================

    /** kHz -> "1.96 GHz" / "960 MHz". */
    public static String formatCpuFreq(long khz) {
        if (khz >= 1_000_000) return String.format(Locale.US, "%.2f GHz", khz / 1_000_000.0);
        return (khz / 1000) + " MHz";
    }

    /** Hz -> "1100 MHz". */
    public static String formatGpuFreq(long hz) {
        return (hz / 1_000_000) + " MHz";
    }

    public static String formatBytes(long bytes) {
        double gib = bytes / (1024.0 * 1024.0 * 1024.0);
        if (gib >= 1) return String.format(Locale.US, "%.1f GB", gib);
        return (bytes / (1024 * 1024)) + " MB";
    }

    static List<Long> parseFreqs(String raw) {
        List<Long> out = new ArrayList<>();
        for (String w : splitWords(raw)) {
            long v = parseLong(w, -1);
            if (v > 0 && !out.contains(v)) out.add(v);
        }
        Collections.sort(out);
        return out;
    }

    static List<String> splitWords(String raw) {
        if (TextUtils.isEmpty(raw) || raw.trim().isEmpty()) return new ArrayList<>();
        return new ArrayList<>(Arrays.asList(raw.trim().split("\\s+")));
    }

    static long parseLong(String s, long def) {
        if (s == null) return def;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static String read(String path) {
        return FileUtils.readLineTrimmed(path);
    }

    private static String readAll(String path) {
        try {
            return new String(java.nio.file.Files.readAllBytes(new File(path).toPath()));
        } catch (java.io.IOException | SecurityException e) {
            Log.w(TAG, "Could not read " + path, e);
            return null;
        }
    }

    private static boolean write(String path, String value) {
        boolean ok = FileUtils.writeLine(path, value);
        if (!ok) Log.w(TAG, "Write of '" + value + "' to " + path + " failed");
        return ok;
    }
}
