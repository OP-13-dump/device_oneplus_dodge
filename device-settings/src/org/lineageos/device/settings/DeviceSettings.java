/*
 * Copyright (C) 2018-2024 crDroid Android Project
 * Copyright (C) 2025 AlphaDroid
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.lineageos.device.settings;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Resources;
import android.os.UserHandle;
import android.util.Log;

import androidx.preference.PreferenceManager;

import java.util.Arrays;

/**
 * Shared alert-slider state helpers consumed by KeyHandler, Startup, and the Compose UI.
 */
public final class DeviceSettings {
    private static final String TAG = DeviceSettings.class.getSimpleName();

    private DeviceSettings() {}

    public static void sendUpdateBroadcast(Context context, int usage, int[] actions) {
        Intent intent = new Intent(Constants.ACTION_UPDATE_SLIDER_SETTINGS);
        intent.putExtra(Constants.EXTRA_SLIDER_USAGE, usage);
        intent.putExtra(Constants.EXTRA_SLIDER_ACTIONS, actions);
        intent.putExtra(Constants.EXTRA_SLIDER_APPS, getSliderApps(context));
        intent.setFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY);
        context.sendBroadcastAsUser(intent, UserHandle.CURRENT);
        Log.i(TAG, "update slider usage " + usage + " with actions: " + Arrays.toString(actions));
    }

    public static String[] getSliderApps(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return new String[] {
            prefs.getString(Constants.KEY_NOTIF_SLIDER_APP_TOP, ""),
            prefs.getString(Constants.KEY_NOTIF_SLIDER_APP_MIDDLE, ""),
            prefs.getString(Constants.KEY_NOTIF_SLIDER_APP_BOTTOM, "")
        };
    }

    public static void restoreSliderStates(Context context) {
        Resources res = context.getResources();
        SharedPreferences prefs = context.getSharedPreferences(
                context.getPackageName() + "_preferences", Context.MODE_PRIVATE);

        String usage = prefs.getString(Constants.KEY_NOTIF_SLIDER_USAGE,
                res.getString(R.string.config_defaultNotificationSliderUsage));

        int defaultsResId = getDefaultResIdForUsage(usage);
        if (defaultsResId == 0) {
            return;
        }

        String[] defaults = res.getStringArray(defaultsResId);
        if (defaults.length != 3) {
            return;
        }

        String actionTop = prefs.getString(Constants.KEY_NOTIF_SLIDER_ACTION_TOP, defaults[0]);
        String actionMiddle = prefs.getString(Constants.KEY_NOTIF_SLIDER_ACTION_MIDDLE, defaults[1]);
        String actionBottom = prefs.getString(Constants.KEY_NOTIF_SLIDER_ACTION_BOTTOM, defaults[2]);

        prefs.edit()
                .putString(Constants.KEY_NOTIF_SLIDER_USAGE, usage)
                .putString(Constants.KEY_NOTIF_SLIDER_ACTION_TOP, actionTop)
                .putString(Constants.KEY_NOTIF_SLIDER_ACTION_MIDDLE, actionMiddle)
                .putString(Constants.KEY_NOTIF_SLIDER_ACTION_BOTTOM, actionBottom)
                .commit();

        sendUpdateBroadcast(context, Integer.parseInt(usage), new int[] {
            Integer.parseInt(actionTop),
            Integer.parseInt(actionMiddle),
            Integer.parseInt(actionBottom)
        });
    }

    public static int getDefaultResIdForUsage(String usage) {
        if (usage == null) return 0;
        switch (usage) {
            case Constants.NOTIF_SLIDER_FOR_NOTIFICATION:
                return R.array.config_defaultSliderActionsForNotification;
            case Constants.NOTIF_SLIDER_FOR_FLASHLIGHT:
                return R.array.config_defaultSliderActionsForFlashlight;
            case Constants.NOTIF_SLIDER_FOR_BRIGHTNESS:
                return R.array.config_defaultSliderActionsForBrightness;
            case Constants.NOTIF_SLIDER_FOR_ROTATION:
                return R.array.config_defaultSliderActionsForRotation;
            case Constants.NOTIF_SLIDER_FOR_RINGER:
                return R.array.config_defaultSliderActionsForRinger;
            case Constants.NOTIF_SLIDER_FOR_NOTIFICATION_RINGER:
                return R.array.config_defaultSliderActionsForNotificationRinger;
            case Constants.NOTIF_SLIDER_FOR_APPLAUNCH:
                return R.array.config_defaultSliderActionsForApplaunch;
            default:
                return 0;
        }
    }
}
