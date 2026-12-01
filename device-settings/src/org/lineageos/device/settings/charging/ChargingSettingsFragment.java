/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.charging;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import androidx.preference.Preference;

import com.android.settingslib.widget.SegmentedButtonPreference;
import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import java.util.Locale;

import lineageos.health.HealthInterface;
import org.lineageos.device.settings.Constants;
import org.lineageos.device.settings.R;
import org.lineageos.device.settings.bypasschrg.BypassChargingController;
import org.lineageos.device.settings.fastcharge.FastChargeController;
import org.lineageos.device.settings.utils.FileUtils;

/**
 * Charging settings: bypass charging, PD mode, charging speed and the live
 * charging status. PD mode and charging speed use the same segmented button
 * group as O-Haptics' touch style.
 */
public class ChargingSettingsFragment extends SettingsBasePreferenceFragment {

    /** Button order, left to right; values match Constants / the controllers. */
    private static final String[] PD_MODES = {
        Constants.PD_MODE_AUTOMATIC,
        Constants.PD_MODE_FIXED,
        Constants.PD_MODE_5V,
    };
    private static final int[] PD_MODE_LABELS = {
        R.string.pd_mode_automatic,
        R.string.pd_mode_fixed,
        R.string.pd_mode_5v,
    };
    private static final int[] PD_MODE_ICONS = {
        R.drawable.ic_pd_auto,
        R.drawable.ic_pd_fixed,
        R.drawable.ic_pd_5v,
    };

    private static final String[] SPEEDS = {
        Constants.CHARGING_SPEED_NIGHT,
        Constants.CHARGING_SPEED_DEFAULT,
        Constants.CHARGING_SPEED_FAST,
    };
    private static final int[] SPEED_LABELS = {
        R.string.charging_speed_option_night,
        R.string.charging_speed_option_default,
        R.string.charging_speed_option_fast,
    };
    private static final int[] SPEED_ICONS = {
        R.drawable.ic_night_charging,
        R.drawable.ic_charging_speed,
        R.drawable.ic_fast_charging,
    };

    private SegmentedButtonPreference mPdModePref;
    private SegmentedButtonPreference mChargingSpeedPref;
    private Preference mChargingStatusPref;

    private PdModeController mPdModeController;
    private FastChargeController mFastChargeController;
    private BypassChargingController mBypassChargingController;

    private final Handler mChargingStatusHandler = new Handler(Looper.getMainLooper());
    private final Runnable mChargingStatusRunnable = new Runnable() {
        @Override
        public void run() {
            updateChargingStatus();
            if (isResumed()) {
                mChargingStatusHandler.postDelayed(this, 1000);
            }
        }
    };

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.charging_settings, rootKey);

        mPdModeController = PdModeController.getInstance(getContext());
        mFastChargeController = FastChargeController.getInstance(getContext());
        mBypassChargingController = BypassChargingController.getInstance(getContext());

        mPdModePref = findPreference(Constants.KEY_PD_MODE);
        mChargingSpeedPref = findPreference(Constants.KEY_CHARGING_SPEED);
        mChargingStatusPref = findPreference(Constants.KEY_CHARGING_STATUS);

        setUpButtons(mPdModePref, PD_MODE_LABELS, PD_MODE_ICONS);
        if (mPdModePref != null) {
            mPdModePref.setOnButtonClickListener((group, checkedId, isChecked) -> {
                if (!isChecked) return;
                int index = group.indexOfChild(group.findViewById(checkedId));
                if (index < 0 || index >= PD_MODES.length) return;
                String mode = PD_MODES[index];
                if (mode.equals(mPdModeController.getMode())) return;
                if (!mPdModeController.setMode(mode)) {
                    // Node refused it; put the selection back.
                    updatePdMode();
                    return;
                }
                updateChargingStatus();
            });
        }

        setUpButtons(mChargingSpeedPref, SPEED_LABELS, SPEED_ICONS);
        if (mChargingSpeedPref != null) {
            mChargingSpeedPref.setOnButtonClickListener((group, checkedId, isChecked) -> {
                if (!isChecked) return;
                int index = group.indexOfChild(group.findViewById(checkedId));
                if (index < 0 || index >= SPEEDS.length) return;
                String mode = SPEEDS[index];
                if (mode.equals(mFastChargeController.getChargingSpeedMode())) return;
                mFastChargeController.setChargingSpeedMode(mode);
            });
        }

        updatePdMode();
        updateChargingSpeed();
    }

    @Override
    public void onResume() {
        super.onResume();
        updatePdMode();
        updateChargingSpeed();
        updateChargingStatus();
        mChargingStatusHandler.removeCallbacks(mChargingStatusRunnable);
        mChargingStatusHandler.postDelayed(mChargingStatusRunnable, 1000);
    }

    @Override
    public void onPause() {
        mChargingStatusHandler.removeCallbacks(mChargingStatusRunnable);
        super.onPause();
    }

    private void setUpButtons(SegmentedButtonPreference pref, int[] labels, int[] icons) {
        if (pref == null) return;
        for (int i = 0; i < labels.length; i++) {
            pref.setUpButton(i, getString(labels[i]), icons[i]);
            pref.setButtonVisibility(i, true);
        }
    }

    private void updatePdMode() {
        if (mPdModePref == null) return;
        boolean supported = mPdModeController.isSupported();
        select(mPdModePref, PD_MODES, supported ? mPdModeController.getMode() : null,
                Constants.PD_MODE_AUTOMATIC);
        setButtonsEnabled(mPdModePref, PD_MODES.length, supported);
    }

    private void updateChargingSpeed() {
        if (mChargingSpeedPref == null) return;
        boolean supported = mFastChargeController.isSupported();
        select(mChargingSpeedPref, SPEEDS,
                supported ? mFastChargeController.getChargingSpeedMode() : null,
                Constants.CHARGING_SPEED_DEFAULT);
        setButtonsEnabled(mChargingSpeedPref, SPEEDS.length, supported);
    }

    private static void select(SegmentedButtonPreference pref, String[] values, String value,
            String fallback) {
        int index = indexOf(values, value);
        if (index < 0) index = indexOf(values, fallback);
        pref.setCheckedIndex(Math.max(index, 0));
    }

    private static void setButtonsEnabled(SegmentedButtonPreference pref, int count,
            boolean enabled) {
        for (int i = 0; i < count; i++) {
            pref.setButtonEnabled(i, enabled);
        }
        pref.setEnabled(enabled);
    }

    private static int indexOf(String[] values, String value) {
        if (value == null) return -1;
        for (int i = 0; i < values.length; i++) {
            if (values[i].equals(value)) return i;
        }
        return -1;
    }

    private void updateChargingStatus() {
        if (mChargingStatusPref == null || mPdModeController == null) return;

        String protocol = readText(Constants.NODE_CHARGER_PROTOCOL, "Not connected");
        String pdMode = getPdModeLabel(mPdModeController.getMode());
        int[] contract = readPair(Constants.NODE_PD_CONTRACT);
        int[] input = readPair(Constants.NODE_CHARGING_INPUT);
        int pdAvailablePowerMw = readInt(Constants.NODE_PD_AVAILABLE_POWER, 0);
        int adapterPowerMw = readInt(Constants.NODE_ADAPTER_POWER, 0);
        int battCurrentMa = readInt(Constants.NODE_BATTERY_CURRENT, 0);
        int battTempDeciC = readInt(Constants.NODE_BATTERY_TEMP, Integer.MIN_VALUE);

        String contractText = formatVi(contract[0], contract[1]);
        double availableW = (pdAvailablePowerMw > 0 ? pdAvailablePowerMw : adapterPowerMw) / 1000.0;
        String availableText = availableW > 0.0
                ? String.format(Locale.US, "%.1f W", availableW) : "—";
        boolean inputCurrentValid = input[0] > 0 && Math.abs(input[1]) >= 50;
        double drawW;
        String inputText;
        if (inputCurrentValid) {
            inputText = formatVi(input[0], input[1]);
            drawW = (input[0] * (double) Math.abs(input[1])) / 1_000_000.0;
        } else if (input[0] > 0 && battCurrentMa < -50) {
            int battUv = readInt(Constants.NODE_BATTERY_VOLTAGE, 0);
            int battMv = battUv > 0 ? (battUv / 1000) : 8000;
            drawW = (battMv * (double) Math.abs(battCurrentMa)) / 1_000_000.0 / 0.90;
            int estMa = (int) ((drawW * 1_000_000.0) / input[0]);
            inputText = formatVi(input[0], estMa);
        } else if (input[0] > 0) {
            inputText = String.format(Locale.US, "%.2f V · current unavailable", input[0] / 1000.0);
            drawW = 0.0;
        } else {
            inputText = "Not reported";
            drawW = 0.0;
        }
        String drawText = drawW > 0.0
                ? String.format(Locale.US, "%.1f W", drawW)
                : "Not reported";

        // Oplus gauge current is negative while charging. Present positive as
        // current entering the battery, which makes bypass settle near +0.00 A.
        String batteryText = String.format(Locale.US, "%+.2f A", -battCurrentMa / 1000.0);
        String batteryTempText = battTempDeciC != Integer.MIN_VALUE
                ? String.format(Locale.US, "%.1f °C", battTempDeciC / 10.0)
                : "Not reported";

        String bypassText;
        if (mBypassChargingController != null) {
            BypassChargingController.BypassState bypass = mBypassChargingController.getState();
            if (bypass.globalStatus == Constants.BYPASS_ON
                    || (bypass.activeApp != null && bypass.currentLevel >= bypass.targetLevel)) {
                bypassText = "Active";
            } else if (bypass.globalStatus == Constants.BYPASS_WAITING || bypass.activeApp != null) {
                bypassText = String.format(Locale.US, "Waiting · %d%%", bypass.targetLevel);
            } else {
                bypassText = "Disabled";
            }
        } else {
            bypassText = "Disabled";
        }

        String limitText;
        try {
            HealthInterface health = HealthInterface.getInstance(getContext());
            limitText = (health != null && health.getEnabled())
                    ? String.format(Locale.US, "Active · %d%%", health.getLimit())
                    : "Disabled";
        } catch (Exception e) {
            limitText = "Disabled";
        }

        String summary = String.format(Locale.US,
                "Protocol        %s\n" +
                "PD mode         %s\n" +
                "Contract        %s\n" +
                "Available       %s\n" +
                "Actual input    %s\n" +
                "Power draw      %s\n" +
                "Battery         %s\n" +
                "Battery temp    %s\n" +
                "Bypass          %s\n" +
                "Charge limit    %s",
                protocol, pdMode, contractText, availableText, inputText,
                drawText, batteryText, batteryTempText, bypassText, limitText);
        mChargingStatusPref.setSummary(summary);
    }

    private String getPdModeLabel(String mode) {
        if (Constants.PD_MODE_FIXED.equals(mode)) return getString(R.string.pd_mode_fixed);
        if (Constants.PD_MODE_5V.equals(mode)) return getString(R.string.pd_mode_5v);
        return getString(R.string.pd_mode_automatic);
    }

    private static String readText(String path, String fallback) {
        String value = FileUtils.readLineTrimmed(path);
        return TextUtils.isEmpty(value) ? fallback : value;
    }

    private static int readInt(String path, int fallback) {
        try {
            String value = FileUtils.readLineTrimmed(path);
            return TextUtils.isEmpty(value) ? fallback : Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int[] readPair(String path) {
        int[] result = {0, 0};
        String value = FileUtils.readLineTrimmed(path);
        if (TextUtils.isEmpty(value)) return result;
        String[] parts = value.trim().split("\\s+");
        if (parts.length < 2) return result;
        try {
            result[0] = Integer.parseInt(parts[0]);
            result[1] = Integer.parseInt(parts[1]);
        } catch (NumberFormatException ignored) {
            result[0] = 0;
            result[1] = 0;
        }
        return result;
    }

    private static String formatVi(int mv, int ma) {
        if (mv <= 0 || ma == 0) return "—";
        return String.format(Locale.US, "%.2f V × %.2f A", mv / 1000.0, Math.abs(ma) / 1000.0);
    }
}
