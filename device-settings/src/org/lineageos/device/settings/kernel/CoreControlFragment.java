/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.kernel;

import android.os.Bundle;

import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;
import androidx.preference.SwitchPreferenceCompat;

import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import org.lineageos.device.settings.R;
import org.lineageos.device.settings.kernel.KernelController.Cluster;

import java.util.ArrayList;
import java.util.List;

/**
 * One switch per core, grouped by cluster. cpu0 cannot be unplugged on arm64
 * and stays on.
 */
public class CoreControlFragment extends SettingsBasePreferenceFragment
        implements Preference.OnPreferenceChangeListener {

    private static final String KEY_CORE_PREFIX = "kernel_core_";

    private final List<SwitchPreferenceCompat> mSwitches = new ArrayList<>();

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.core_control_settings, rootKey);
        PreferenceScreen screen = getPreferenceScreen();

        for (Cluster c : KernelController.getClusters()) {
            PreferenceCategory cat = new PreferenceCategory(getContext());
            cat.setKey("kernel_cluster_" + c.policy);
            cat.setTitle(c.label);
            screen.addPreference(cat);

            for (int cpu : c.cpus) {
                SwitchPreferenceCompat sw = new SwitchPreferenceCompat(getContext());
                sw.setKey(KEY_CORE_PREFIX + cpu);
                sw.setTitle(getString(R.string.kernel_core_title, cpu));
                sw.setIcon(R.drawable.ic_cpu_core);
                sw.setPersistent(false);
                sw.setOnPreferenceChangeListener(this);
                cat.addPreference(sw);
                mSwitches.add(sw);
            }
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        updateSwitches();
    }

    private void updateSwitches() {
        for (SwitchPreferenceCompat sw : mSwitches) {
            int cpu = cpuOf(sw);
            boolean toggleable = KernelController.isCoreToggleable(cpu);
            boolean online = KernelController.isCoreOnline(cpu);
            sw.setChecked(online);
            sw.setEnabled(toggleable);
            if (!toggleable) {
                sw.setSummary(R.string.kernel_core_always_on);
            } else {
                sw.setSummary(online ? R.string.kernel_core_online
                        : R.string.kernel_core_offline);
            }
        }
    }

    @Override
    public boolean onPreferenceChange(Preference preference, Object newValue) {
        int cpu = cpuOf(preference);
        boolean online = (Boolean) newValue;
        if (KernelController.setCoreOnline(cpu, online)) {
            KernelController.saveCoreOnline(getContext(), cpu, online);
        }
        // Show what the kernel actually did; it may refuse (e.g. EBUSY).
        updateSwitches();
        return false;
    }

    private static int cpuOf(Preference p) {
        return Integer.parseInt(p.getKey().substring(KEY_CORE_PREFIX.length()));
    }
}
