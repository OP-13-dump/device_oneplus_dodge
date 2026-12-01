/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.kernel;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;

import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;

import com.android.settingslib.widget.ButtonPreference;
import com.android.settingslib.widget.SegmentedButtonPreference;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;
import com.android.settingslib.widget.SliderPreference;

import org.lineageos.device.settings.R;
import org.lineageos.device.settings.kernel.KernelController.Cluster;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Kernel manager dashboard: CPU (per-cluster limits, governor, core control),
 * GPU (limits, governor) and ZRAM (size, algorithm).
 */
public class KernelManagerFragment extends SettingsBasePreferenceFragment
        implements Preference.OnPreferenceChangeListener {

    private static final String KEY_CPU_CATEGORY = "kernel_cpu_category";
    private static final String KEY_CPU_CLUSTER = "kernel_cpu_cluster";
    private static final String KEY_CPU_MIN = "kernel_cpu_min";
    private static final String KEY_CPU_MAX = "kernel_cpu_max";
    private static final String KEY_CPU_GOVERNOR = "kernel_cpu_governor";
    private static final String KEY_CORE_CONTROL = "kernel_core_control";
    private static final String KEY_GPU_CATEGORY = "kernel_gpu_category";
    private static final String KEY_GPU_MIN = "kernel_gpu_min";
    private static final String KEY_GPU_GOVERNOR = "kernel_gpu_governor";
    private static final String KEY_ZRAM_CATEGORY = "kernel_zram_category";
    private static final String KEY_ZRAM_STATUS = "kernel_zram_status";
    private static final String KEY_ZRAM_SIZE = "kernel_zram_size";
    private static final String KEY_ZRAM_ALGORITHM = "kernel_zram_algorithm";
    private static final String KEY_ZRAM_APPLY = "kernel_zram_apply";
    private static final String KEY_RESET = "kernel_reset";

    private static final int[] CLUSTER_ICONS = {
        R.drawable.ic_cpu_little,
        R.drawable.ic_cpu_big,
        R.drawable.ic_cpu_prime,
        R.drawable.ic_cpu_prime,
    };
    private static final int MAX_SEGMENTS = 4;

    private static final long ZRAM_POLL_MS = 500;
    /** swapoff of a full zram can take a while on a loaded device. */
    private static final long ZRAM_TIMEOUT_MS = 90_000;

    private final Handler mHandler = new Handler(Looper.getMainLooper());

    private List<Cluster> mClusters = new ArrayList<>();
    private int mClusterIndex;

    private SegmentedButtonPreference mClusterPref;
    private ListPreference mCpuMinPref;
    private ListPreference mCpuMaxPref;
    private ListPreference mCpuGovernorPref;
    private Preference mCoreControlPref;

    private ListPreference mGpuMinPref;
    private ListPreference mGpuGovernorPref;

    private Preference mZramStatusPref;
    private SliderPreference mZramSizePref;
    private ListPreference mZramAlgorithmPref;
    private ButtonPreference mZramApplyPref;
    private long mTotalRam;
    private int mPendingZramStep = -1;
    private String mPendingZramAlgorithm;
    private boolean mZramBusy;
    private Runnable mZramPoll;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.kernel_manager_settings, rootKey);

        mClusters = KernelController.getClusters();

        mClusterPref = findPreference(KEY_CPU_CLUSTER);
        mCpuMinPref = findPreference(KEY_CPU_MIN);
        mCpuMaxPref = findPreference(KEY_CPU_MAX);
        mCpuGovernorPref = findPreference(KEY_CPU_GOVERNOR);
        mCoreControlPref = findPreference(KEY_CORE_CONTROL);
        mGpuMinPref = findPreference(KEY_GPU_MIN);
        mGpuGovernorPref = findPreference(KEY_GPU_GOVERNOR);
        mZramStatusPref = findPreference(KEY_ZRAM_STATUS);
        mZramSizePref = findPreference(KEY_ZRAM_SIZE);
        mZramAlgorithmPref = findPreference(KEY_ZRAM_ALGORITHM);
        mZramApplyPref = findPreference(KEY_ZRAM_APPLY);

        setupCpu();
        setupGpu();
        setupZram();

        ButtonPreference reset = findPreference(KEY_RESET);
        if (reset != null) {
            reset.setOnClickListener(v -> {
                final long before = KernelController.getZramDisksize();
                final String beforeAlgo = KernelController.getZramAlgorithm();
                boolean zramReset = KernelController.resetAll(getContext());
                mPendingZramStep = -1;
                mPendingZramAlgorithm = null;
                refreshAll();
                if (zramReset) {
                    // Wait for the rebuild to the vendor default to land.
                    startZramPoll(() -> {
                        long size = KernelController.getZramDisksize();
                        return size > 0 && (size != before
                                || !beforeAlgo.equals(KernelController.getZramAlgorithm()));
                    });
                }
            });
        }

        for (Preference p : new Preference[] {mCpuMinPref, mCpuMaxPref, mCpuGovernorPref,
                mGpuMinPref, mGpuGovernorPref, mZramSizePref,
                mZramAlgorithmPref}) {
            if (p != null) p.setOnPreferenceChangeListener(this);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshAll();
    }

    @Override
    public void onDestroy() {
        mHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void refreshAll() {
        updateCpu();
        updateGpu();
        updateZram();
    }

    // ======================================================================
    // CPU
    // ======================================================================

    private void setupCpu() {
        if (mClusters.isEmpty()) {
            removeCategory(KEY_CPU_CATEGORY);
            return;
        }
        if (mClusterPref != null) {
            if (mClusters.size() < 2) {
                mClusterPref.setVisible(false);
            } else {
                int n = Math.min(mClusters.size(), MAX_SEGMENTS);
                for (int i = 0; i < MAX_SEGMENTS; i++) {
                    if (i < n) {
                        mClusterPref.setUpButton(i, mClusters.get(i).kind, CLUSTER_ICONS[i]);
                    }
                    mClusterPref.setButtonVisibility(i, i < n);
                }
                mClusterPref.setCheckedIndex(mClusterIndex);
                mClusterPref.setOnButtonClickListener((group, checkedId, isChecked) -> {
                    if (!isChecked) return;
                    int index = group.indexOfChild(group.findViewById(checkedId));
                    if (index >= 0 && index < mClusters.size() && index != mClusterIndex) {
                        mClusterIndex = index;
                        updateCpu();
                    }
                });
            }
        }
        if (mCoreControlPref != null) {
            mCoreControlPref.setVisible(KernelController.getCpuCount() > 1);
        }
    }

    private void updateCpu() {
        if (mClusters.isEmpty()) return;
        Cluster c = mClusters.get(mClusterIndex);
        List<Long> freqs = KernelController.getCpuFrequencies(c.policy);

        // A policy whose cores are all offline reads EBUSY on every node.
        boolean clusterOnline = false;
        for (int cpu : c.cpus) clusterOnline |= KernelController.isCoreOnline(cpu);
        int emptyText = clusterOnline ? R.string.kernel_unavailable
                : R.string.kernel_cluster_offline;

        if (freqs.isEmpty()) {
            mCpuMinPref.setEnabled(false);
            mCpuMaxPref.setEnabled(false);
            mCpuMinPref.setSummary(emptyText);
            mCpuMaxPref.setSummary(emptyText);
        } else {
            long lowest = freqs.get(0);
            long highest = freqs.get(freqs.size() - 1);
            long min = clamp(KernelController.getCpuMinLimit(c), lowest, highest);
            long max = clamp(KernelController.getCpuMaxLimit(c), lowest, highest);
            min = snapDown(freqs, min);
            max = snapDown(freqs, max);
            if (min > max) min = max;

            // Both lists offer every step; a choice that crosses the other
            // limit drags that limit along (see onPreferenceChange).
            fillCpuList(mCpuMinPref, freqs, min);
            fillCpuList(mCpuMaxPref, freqs, max);

            // Thermal-engine and the power HAL add their own max requests;
            // the kernel applies the lowest, so say when ours isn't it.
            long effective = KernelController.getCpuEffectiveMax(c);
            if (effective > 0 && effective < max) {
                mCpuMaxPref.setSummary(getString(R.string.kernel_cpu_max_limited,
                        KernelController.formatCpuFreq(max),
                        KernelController.formatCpuFreq(effective)));
            }
            mCpuMinPref.setDialogTitle(getString(R.string.kernel_cpu_min_title) + " · " + c.kind);
            mCpuMaxPref.setDialogTitle(getString(R.string.kernel_cpu_max_title) + " · " + c.kind);
        }

        if (mClusterPref != null && mClusterPref.isVisible()) {
            mClusterPref.setCheckedIndex(mClusterIndex);
        }

        List<String> govs = KernelController.getCpuGovernors(c.policy);
        String cur = KernelController.getCpuGovernor(c.policy);
        fillStringList(mCpuGovernorPref, govs, cur);
        if (govs.isEmpty()) mCpuGovernorPref.setSummary(emptyText);
        mCpuGovernorPref.setDialogTitle(
                getString(R.string.kernel_cpu_governor_title) + " · " + c.kind);

        if (mCoreControlPref != null) {
            int total = KernelController.getCpuCount();
            int online = 0;
            for (int cpu = 0; cpu < total; cpu++) {
                if (KernelController.isCoreOnline(cpu)) online++;
            }
            mCoreControlPref.setSummary(getString(R.string.kernel_core_control_summary,
                    online, total));
        }
    }

    private void fillCpuList(ListPreference pref, List<Long> freqs, long selected) {
        CharSequence[] entries = new CharSequence[freqs.size()];
        CharSequence[] values = new CharSequence[freqs.size()];
        for (int i = 0; i < freqs.size(); i++) {
            entries[i] = KernelController.formatCpuFreq(freqs.get(i));
            values[i] = Long.toString(freqs.get(i));
        }
        pref.setEntries(entries);
        pref.setEntryValues(values);
        pref.setValue(Long.toString(selected));
        pref.setSummary(KernelController.formatCpuFreq(selected));
        pref.setEnabled(freqs.size() > 0);
    }

    // ======================================================================
    // GPU
    // ======================================================================

    private void setupGpu() {
        if (!KernelController.isGpuSupported()) {
            removeCategory(KEY_GPU_CATEGORY);
            mGpuMinPref = mGpuGovernorPref = null;
        }
    }

    private void updateGpu() {
        if (mGpuMinPref == null) return;
        List<Long> levels = KernelController.getGpuLevels();
        int minLevel = clampInt(KernelController.getGpuMinLevel(), 0, levels.size() - 1);
        fillGpuList(mGpuMinPref, levels, 0, levels.size() - 1, minLevel);

        fillStringList(mGpuGovernorPref, KernelController.getGpuGovernors(),
                KernelController.getGpuGovernor());
    }

    /** Lists levels [from, to] slowest first, values are the level index. */
    private void fillGpuList(ListPreference pref, List<Long> levels, int from, int to,
            int selected) {
        int n = Math.max(to - from + 1, 0);
        CharSequence[] entries = new CharSequence[n];
        CharSequence[] values = new CharSequence[n];
        for (int i = 0; i < n; i++) {
            int level = to - i;
            entries[i] = KernelController.formatGpuFreq(levels.get(level));
            values[i] = Integer.toString(level);
        }
        pref.setEntries(entries);
        pref.setEntryValues(values);
        pref.setValue(Integer.toString(selected));
        pref.setSummary(KernelController.formatGpuFreq(levels.get(selected)));
    }

    // ======================================================================
    // ZRAM
    // ======================================================================

    private void setupZram() {
        if (!KernelController.isZramSupported()) {
            removeCategory(KEY_ZRAM_CATEGORY);
            mZramSizePref = null;
            return;
        }
        mTotalRam = KernelController.getTotalRam();
        mZramSizePref.setMin(0);
        mZramSizePref.setMax(KernelController.ZRAM_STEPS.length - 1);
        mZramSizePref.setSliderIncrement(1);
        mZramSizePref.setTickVisible(true);
        mZramSizePref.setUpdatesContinuously(true);
        mZramSizePref.setLabelFormater(v -> zramStepLabel((int) v));

        if (mZramApplyPref != null) {
            mZramApplyPref.setOnClickListener(v -> commitZram());
        }
    }

    private void updateZram() {
        if (mZramSizePref == null) return;
        long disksize = KernelController.getZramDisksize();
        String active = KernelController.getZramAlgorithm();

        if (mZramBusy) {
            mZramStatusPref.setSummary(R.string.kernel_zram_status_applying);
        } else if (disksize > 0) {
            mZramStatusPref.setSummary(getString(R.string.kernel_zram_status_active,
                    KernelController.formatBytes(disksize), active));
        } else {
            mZramStatusPref.setSummary(R.string.kernel_zram_status_disabled);
        }

        int step = mPendingZramStep >= 0 ? mPendingZramStep : currentZramStep(disksize);
        mZramSizePref.setValue(step);
        updateZramSizeSummary(step);

        String algo = mPendingZramAlgorithm != null ? mPendingZramAlgorithm : active;
        fillStringList(mZramAlgorithmPref, KernelController.getZramAlgorithms(), algo);

        updateZramApply();
    }

    private int currentZramStep(long disksize) {
        int saved = KernelController.getSavedZramPercent();
        if (saved >= 0) {
            for (int i = 0; i < KernelController.ZRAM_STEPS.length; i++) {
                if (KernelController.ZRAM_STEPS[i] == saved) return i;
            }
        }
        return KernelController.zramStepForSize(disksize, mTotalRam);
    }

    private void updateZramSizeSummary(int step) {
        int pct = KernelController.ZRAM_STEPS[step];
        if (pct == 0) {
            mZramSizePref.setSummary(R.string.kernel_zram_size_off);
        } else {
            mZramSizePref.setSummary(getString(R.string.kernel_zram_size_summary, pct,
                    KernelController.formatBytes(
                            KernelController.zramBytesForPercent(mTotalRam, pct))));
        }
        mZramSizePref.setSliderStateDescription(zramStepLabel(step));
    }

    private String zramStepLabel(int step) {
        int pct = KernelController.ZRAM_STEPS[clampInt(step, 0,
                KernelController.ZRAM_STEPS.length - 1)];
        return pct == 0 ? getString(R.string.off) : pct + "%";
    }

    private boolean hasPendingZram() {
        long disksize = KernelController.getZramDisksize();
        boolean sizeChanged = mPendingZramStep >= 0
                && mPendingZramStep != currentZramStep(disksize);
        boolean algoChanged = mPendingZramAlgorithm != null
                && !mPendingZramAlgorithm.equals(KernelController.getZramAlgorithm());
        return sizeChanged || algoChanged;
    }

    private void updateZramApply() {
        boolean pending = hasPendingZram();
        if (mZramApplyPref != null) {
            mZramApplyPref.setEnabled(pending && !mZramBusy);
        }
        mZramSizePref.setEnabled(!mZramBusy);
        mZramAlgorithmPref.setEnabled(!mZramBusy);
    }

    private void commitZram() {
        if (mZramBusy) return;
        long disksize = KernelController.getZramDisksize();
        int step = mPendingZramStep >= 0 ? mPendingZramStep : currentZramStep(disksize);
        String algo = mPendingZramAlgorithm != null
                ? mPendingZramAlgorithm : KernelController.getZramAlgorithm();
        final int pct = KernelController.ZRAM_STEPS[step];
        final long expectedSize = KernelController.zramBytesForPercent(mTotalRam, pct);
        final String expectedAlgo = algo;

        KernelController.commitZram(pct, algo);
        startZramPoll(() -> {
            long size = KernelController.getZramDisksize();
            // At 0% zram is only reset; comp_algorithm still takes the new value.
            return size == expectedSize
                    && (TextUtils.isEmpty(expectedAlgo)
                            || expectedAlgo.equals(KernelController.getZramAlgorithm()));
        });
    }

    private void startZramPoll(BooleanSupplier done) {
        mZramBusy = true;
        updateZram();
        final long deadline = SystemClock.elapsedRealtime() + ZRAM_TIMEOUT_MS;
        if (mZramPoll != null) mHandler.removeCallbacks(mZramPoll);
        mZramPoll = new Runnable() {
            @Override
            public void run() {
                boolean finished = done.getAsBoolean();
                if (!finished && SystemClock.elapsedRealtime() < deadline) {
                    mHandler.postDelayed(this, ZRAM_POLL_MS);
                    return;
                }
                mZramBusy = false;
                mPendingZramStep = -1;
                mPendingZramAlgorithm = null;
                if (!isAdded()) return;
                updateZram();
                if (!finished) {
                    mZramStatusPref.setSummary(getString(R.string.kernel_zram_status_failed,
                            mZramStatusPref.getSummary()));
                }
            }
        };
        mHandler.postDelayed(mZramPoll, ZRAM_POLL_MS);
    }

    // ======================================================================
    // Changes
    // ======================================================================

    @Override
    public boolean onPreferenceChange(Preference preference, Object newValue) {
        Context ctx = getContext();
        if (preference == mCpuMinPref || preference == mCpuMaxPref) {
            Cluster c = mClusters.get(mClusterIndex);
            long khz = Long.parseLong((String) newValue);
            long curMin = KernelController.getCpuMinLimit(c);
            long curMax = KernelController.getCpuMaxLimit(c);
            if (preference == mCpuMinPref) {
                // A floor above the cap raises the cap with it.
                if (khz > curMax && KernelController.setCpuMaxLimit(c, khz)) {
                    KernelController.saveCpuMax(ctx, c.policy, khz);
                }
                if (KernelController.setCpuMinLimit(c, khz)) {
                    KernelController.saveCpuMin(ctx, c.policy, khz);
                }
            } else {
                // A cap below the floor lowers the floor with it.
                if (khz < curMin && KernelController.setCpuMinLimit(c, khz)) {
                    KernelController.saveCpuMin(ctx, c.policy, khz);
                }
                if (KernelController.setCpuMaxLimit(c, khz)) {
                    KernelController.saveCpuMax(ctx, c.policy, khz);
                }
            }
            updateCpu();
            return false; // updateCpu() set the value read back from the kernel
        } else if (preference == mCpuGovernorPref) {
            Cluster c = mClusters.get(mClusterIndex);
            String gov = (String) newValue;
            if (KernelController.setCpuGovernor(c.policy, gov)) {
                KernelController.saveCpuGovernor(ctx, c.policy, gov);
            }
            updateCpu();
            return false;
        } else if (preference == mGpuMinPref) {
            // Level 0 is the fastest. kgsl clamps a floor faster than
            // max_pwrlevel down to it, so drop any cap left from an older
            // build (or from a shell) before raising the floor.
            int level = Integer.parseInt((String) newValue);
            if (level < KernelController.getGpuMaxLevel()) {
                KernelController.setGpuMaxLevel(0);
            }
            if (KernelController.setGpuMinLevel(level)) {
                KernelController.saveGpuMin(ctx, level);
            }
            updateGpu();
            return false;
        } else if (preference == mGpuGovernorPref) {
            String gov = (String) newValue;
            if (KernelController.setGpuGovernor(gov)) KernelController.saveGpuGovernor(ctx, gov);
            updateGpu();
            return false;
        } else if (preference == mZramSizePref) {
            mPendingZramStep = (Integer) newValue;
            updateZramSizeSummary(mPendingZramStep);
            updateZramApply();
            return true;
        } else if (preference == mZramAlgorithmPref) {
            mPendingZramAlgorithm = (String) newValue;
            mZramAlgorithmPref.setSummary(mPendingZramAlgorithm);
            updateZramApply();
            return true;
        }
        return false;
    }

    // ======================================================================
    // Helpers
    // ======================================================================

    private static void fillStringList(ListPreference pref, List<String> items, String selected) {
        if (pref == null) return;
        if (items.isEmpty()) {
            pref.setEnabled(false);
            pref.setSummary(R.string.kernel_unavailable);
            return;
        }
        CharSequence[] arr = items.toArray(new CharSequence[0]);
        pref.setEntries(arr);
        pref.setEntryValues(arr);
        pref.setEnabled(true);
        if (!TextUtils.isEmpty(selected)) {
            pref.setValue(selected);
            pref.setSummary(selected);
        } else {
            pref.setSummary(R.string.kernel_unavailable);
        }
    }

    private void removeCategory(String key) {
        PreferenceCategory cat = findPreference(key);
        if (cat != null) getPreferenceScreen().removePreference(cat);
    }

    /** Largest available frequency not above v (or the lowest one). */
    private static long snapDown(List<Long> freqs, long v) {
        long best = freqs.get(0);
        for (long f : freqs) {
            if (f <= v) best = f;
        }
        return best;
    }

    private static long clamp(long v, long lo, long hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
