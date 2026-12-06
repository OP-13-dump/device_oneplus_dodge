/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.display;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.ServiceManager;
import android.os.UserHandle;
import android.service.quicksettings.TileService;
import android.util.Log;

import androidx.preference.PreferenceManager;

import org.lineageos.device.settings.Constants;

/**
 * Controls global SurfaceFlinger display saturation boost (0% to 200%, default 100%).
 */
public final class SaturationController {
    private static final String TAG = "SaturationController";
    public static final int MIN = 0;
    public static final int MAX = 200;
    public static final int DEFAULT = 100;

    // SurfaceFlinger accepts a global factor from 0.0 to 2.0 via this transaction.
    private static final int SET_SATURATION_BOOST = 1022;

    private static final String KEY_LAST_CUSTOM = "display_saturation_last_custom";
    private static final int FALLBACK_CUSTOM = 130;

    private SaturationController() {}

    public static boolean isSupported() {
        return UserHandle.myUserId() == UserHandle.USER_SYSTEM;
    }

    /** Applies a level transiently (e.g. while dragging) without persisting it. */
    public static boolean preview(int level) {
        return apply(clamp(level));
    }

    /** Toggles between the default level and the last non-default level used. */
    public static boolean toggle(Context context) {
        int current = getSaved(context);
        if (current != DEFAULT) {
            return set(context, DEFAULT);
        }
        int custom = clamp(PreferenceManager.getDefaultSharedPreferences(context)
                .getInt(KEY_LAST_CUSTOM, FALLBACK_CUSTOM));
        return set(context, custom == DEFAULT ? FALLBACK_CUSTOM : custom);
    }

    public static int getSaved(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return clamp(prefs.getInt(Constants.KEY_DISPLAY_SATURATION, DEFAULT));
    }

    public static boolean set(Context context, int level) {
        int clamped = clamp(level);
        if (!apply(clamped)) {
            return false;
        }
        SharedPreferences.Editor editor = PreferenceManager.getDefaultSharedPreferences(context)
                .edit()
                .putInt(Constants.KEY_DISPLAY_SATURATION, clamped);
        if (clamped != DEFAULT) {
            editor.putInt(KEY_LAST_CUSTOM, clamped);
        }
        editor.apply();
        requestTileUpdate(context);
        return true;
    }

    public static void restore(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        if (prefs.contains(Constants.KEY_DISPLAY_SATURATION)) {
            apply(getSaved(context));
        }
    }

    private static boolean apply(int level) {
        if (!isSupported() || level < MIN || level > MAX) {
            return false;
        }
        IBinder surfaceFlinger = ServiceManager.getService("SurfaceFlinger");
        if (surfaceFlinger == null) {
            Log.w(TAG, "SurfaceFlinger service not available");
            return false;
        }
        Parcel data = Parcel.obtain();
        try {
            data.writeInterfaceToken("android.ui.ISurfaceComposer");
            data.writeFloat(level / 100f);
            return surfaceFlinger.transact(SET_SATURATION_BOOST, data, null, 0);
        } catch (RemoteException | SecurityException e) {
            Log.w(TAG, "Cannot apply display saturation", e);
            return false;
        } finally {
            data.recycle();
        }
    }

    private static void requestTileUpdate(Context context) {
        try {
            TileService.requestListeningState(
                    context, new ComponentName(context, SaturationTileService.class));
        } catch (Exception ignored) {
        }
    }

    private static int clamp(int level) {
        return Math.max(MIN, Math.min(MAX, level));
    }
}
