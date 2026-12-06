/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.otg;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.service.quicksettings.TileService;
import android.util.Log;

import androidx.preference.PreferenceManager;

import org.lineageos.device.settings.Constants;
import org.lineageos.device.settings.utils.FileUtils;

/**
 * Controls the OPlus charger v2 USB OTG host-mode switch.
 */
public final class OtgController {
    private static final String TAG = "OtgController";
    private static final String PROP_POST_BOOT_DONE = "sys.device_settings.post_boot_done";
    private static final long WAIT_TIMEOUT_MS = 60_000;

    private OtgController() {}

    public static boolean isSystemUser() {
        return UserHandle.myUserId() == UserHandle.USER_SYSTEM;
    }

    /**
     * Returns true if OTG is on, false if off, or null if the sysfs node is unavailable.
     */
    public static Boolean getState() {
        if (!isSystemUser()
                || !FileUtils.isFileReadable(Constants.NODE_USB_OTG)
                || !FileUtils.isFileWritable(Constants.NODE_USB_OTG)) {
            return null;
        }
        String value = FileUtils.readLineTrimmed(Constants.NODE_USB_OTG);
        if ("1".equals(value)) return Boolean.TRUE;
        if ("0".equals(value)) return Boolean.FALSE;
        return null;
    }

    public static boolean setEnabled(Context context, boolean enabled) {
        Boolean previous = getState();
        if (previous == null) {
            return false;
        }
        String target = enabled ? "1" : "0";
        if (!target.equals(FileUtils.readLineTrimmed(Constants.NODE_USB_OTG))) {
            if (!FileUtils.writeLine(Constants.NODE_USB_OTG, target)
                    || !target.equals(FileUtils.readLineTrimmed(Constants.NODE_USB_OTG))) {
                Log.w(TAG, "Failed writing USB OTG node");
                return false;
            }
        }
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        if (!prefs.edit().putBoolean(Constants.KEY_USB_OTG, enabled).commit()) {
            FileUtils.writeLine(Constants.NODE_USB_OTG, previous ? "1" : "0");
            return false;
        }
        requestTileUpdate(context);
        return true;
    }

    public static void restoreOnBoot(Context context) {
        final Context appContext = context.getApplicationContext();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(appContext);
        if (!isSystemUser() || !prefs.contains(Constants.KEY_USB_OTG)) {
            return;
        }
        final boolean wanted = prefs.getBoolean(Constants.KEY_USB_OTG, false);
        new Thread(() -> {
            long deadline = SystemClock.elapsedRealtime() + WAIT_TIMEOUT_MS;
            while (SystemClock.elapsedRealtime() < deadline) {
                if ("1".equals(SystemProperties.get(PROP_POST_BOOT_DONE))
                        && FileUtils.isFileWritable(Constants.NODE_USB_OTG)) {
                    break;
                }
                SystemClock.sleep(500);
            }
            if (getState() != null) {
                String target = wanted ? "1" : "0";
                FileUtils.writeLine(Constants.NODE_USB_OTG, target);
                requestTileUpdate(appContext);
                Log.i(TAG, "Restored USB OTG state: " + wanted);
            } else {
                Log.w(TAG, "USB OTG node not ready during boot restore");
            }
        }, "OtgRestore").start();
    }

    private static void requestTileUpdate(Context context) {
        try {
            TileService.requestListeningState(
                    context, new ComponentName(context, OtgTileService.class));
        } catch (Exception ignored) {
        }
    }
}
