/*
 * Copyright (C) 2016 The CyanogenMod Project
 * Copyright (C) 2017 The LineageOS Project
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

import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_CLASS_NAME;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_ICON_RESID;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_INTENT_ACTION;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_INTENT_TARGET_CLASS;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_INTENT_TARGET_PACKAGE;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_KEY;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_KEYWORDS;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_RANK;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_SCREEN_TITLE;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_SUMMARY_ON;
import static android.provider.SearchIndexablesContract.COLUMN_INDEX_RAW_TITLE;
import static android.provider.SearchIndexablesContract.INDEXABLES_RAW_COLUMNS;
import static android.provider.SearchIndexablesContract.INDEXABLES_XML_RES_COLUMNS;
import static android.provider.SearchIndexablesContract.NON_INDEXABLES_KEYS_COLUMNS;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.provider.SearchIndexablesProvider;

/**
 * Indexes each Dodge Hub page for Settings search. The UI is Compose, so there are no
 * preference XMLs to index; every entry is raw data that targets a per-page activity-alias
 * (see AndroidManifest.xml), which DeviceSettingsActivity maps to its initial page.
 */
public class ConfigPanelSearchIndexablesProvider extends SearchIndexablesProvider {
    private static final String TAG = "ConfigPanelSearchIndexablesProvider";

    private static final String ACTION = "com.android.settings.action.EXTRA_SETTINGS";
    private static final String ALIAS_PREFIX = "org.lineageos.device.settings.search.";

    private static final class Entry {
        final String key;
        final int titleRes;
        final int summaryRes;
        final int keywordsRes;
        final String alias;

        Entry(String key, int titleRes, int summaryRes, int keywordsRes, String alias) {
            this.key = key;
            this.titleRes = titleRes;
            this.summaryRes = summaryRes;
            this.keywordsRes = keywordsRes;
            this.alias = alias;
        }
    }

    private static final Entry[] ENTRIES = {
        new Entry("dodge_hub", R.string.device_title, 0,
                R.string.search_keywords_hub, null),
        new Entry("dodge_gpu", R.string.gpu_manager_title, R.string.parts_gpu_manager_summary,
                R.string.search_keywords_gpu, "Gpu"),
        new Entry("dodge_cpu", R.string.kernel_manager_title, R.string.parts_kernel_manager_summary,
                R.string.search_keywords_cpu, "Cpu"),
        new Entry("dodge_core", R.string.kernel_core_control_title,
                R.string.parts_core_control_summary, R.string.search_keywords_core, "Core"),
        new Entry("dodge_game_bar", R.string.game_bar_title, R.string.parts_game_bar_summary,
                R.string.search_keywords_game_bar, "GameBar"),
        new Entry("dodge_display", R.string.parts_display_labs_title,
                R.string.parts_display_labs_summary, R.string.search_keywords_display, "Display"),
        new Entry("dodge_charging", R.string.charging_settings_title,
                R.string.parts_charging_summary, R.string.search_keywords_charging, "Charging"),
        new Entry("dodge_bypass", R.string.bypass_charging_title, 0,
                R.string.search_keywords_bypass, "Bypass"),
        new Entry("dodge_slider", R.string.notification_slider_category_title,
                R.string.parts_alert_slider_summary, R.string.search_keywords_slider, "Slider"),
        new Entry("dodge_haptics", R.string.ohaptics_title, R.string.parts_ohaptics_summary,
                R.string.search_keywords_haptics, "Haptics"),
        new Entry("dodge_speaker", R.string.clear_speaker_title,
                R.string.parts_clear_speaker_summary, R.string.search_keywords_speaker, "Speaker"),
        new Entry("dodge_otg", R.string.usb_otg_title, R.string.usb_otg_summary,
                R.string.search_keywords_otg, null),
    };

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor queryXmlResources(String[] projection) {
        return new MatrixCursor(INDEXABLES_XML_RES_COLUMNS);
    }

    @Override
    public Cursor queryRawData(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(INDEXABLES_RAW_COLUMNS);
        Context context = getContext();
        String screenTitle = context.getString(R.string.device_title);
        for (Entry e : ENTRIES) {
            Object[] row = new Object[INDEXABLES_RAW_COLUMNS.length];
            row[COLUMN_INDEX_RAW_RANK] = 0;
            row[COLUMN_INDEX_RAW_TITLE] = context.getString(e.titleRes);
            row[COLUMN_INDEX_RAW_SUMMARY_ON] = e.summaryRes != 0 ? context.getString(e.summaryRes) : null;
            row[COLUMN_INDEX_RAW_KEYWORDS] = context.getString(e.keywordsRes);
            row[COLUMN_INDEX_RAW_SCREEN_TITLE] = screenTitle;
            row[COLUMN_INDEX_RAW_CLASS_NAME] = null;
            row[COLUMN_INDEX_RAW_ICON_RESID] = R.drawable.ic_settings_device;
            row[COLUMN_INDEX_RAW_INTENT_ACTION] = ACTION;
            row[COLUMN_INDEX_RAW_INTENT_TARGET_PACKAGE] = context.getPackageName();
            row[COLUMN_INDEX_RAW_INTENT_TARGET_CLASS] = e.alias != null
                    ? ALIAS_PREFIX + e.alias
                    : DeviceSettingsActivity.class.getName();
            row[COLUMN_INDEX_RAW_KEY] = e.key;
            cursor.addRow(row);
        }
        return cursor;
    }

    @Override
    public Cursor queryNonIndexableKeys(String[] projection) {
        return new MatrixCursor(NON_INDEXABLES_KEYS_COLUMNS);
    }
}
