/*
 * SPDX-FileCopyrightText: 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.audio

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.service.quicksettings.TileService
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import org.lineageos.device.settings.R
import org.lineageos.device.settings.oreality.OrealityActivity

/** Panel of the Audio effects tile. */
class AudioPanelProvider : ContentProvider() {

    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val context = context ?: return null
        context.enforceCallingPermission(Manifest.permission.STATUS_BAR_SERVICE, TAG)
        val token = Binder.clearCallingIdentity()
        try {
            when (method) {
                METHOD_GET -> {}
                METHOD_SELECT -> {
                    select(context, extras?.getString(KEY_SECTION), extras?.getString(KEY_ITEM))
                    TileService.requestListeningState(
                        context, ComponentName(context, DolbyTileService::class.java))
                }
                else -> return null
            }
            return panel(context)
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun select(context: Context, section: String?, item: String?) {
        val value = item?.toIntOrNull() ?: return
        when (section) {
            SECTION_ENGINE -> AudioEffects.setMode(context, value)
            SECTION_OREALITY -> AudioEffects.withOrealityBlocking(context) {
                it.setEffectCategory(value)
            }
            SECTION_DOLBY -> DolbyController.get(context).setProfile(value)
        }
    }

    private fun panel(context: Context): Bundle {
        val mode = AudioEffects.getMode(context)
        val sections = arrayListOf(
            section(
                SECTION_ENGINE, null, mode,
                listOf(
                    item(AudioEffects.MODE_OFF, context.getString(R.string.audio_effects_mode_off),
                        icon(Icons.Rounded.Block)),
                    item(AudioEffects.MODE_OREALITY, context.getString(R.string.oreality_title),
                        Icon.createWithResource(context, R.drawable.ic_oreality)),
                    item(AudioEffects.MODE_DOLBY, context.getString(R.string.dolby_title),
                        Icon.createWithResource(context, R.drawable.ic_dolby_qs)),
                ),
            ),
        )
        when (mode) {
            AudioEffects.MODE_OREALITY -> {
                val current = AudioEffects.withOrealityBlocking(context) { it.effectCategory }
                sections += section(
                    SECTION_OREALITY, context.getString(R.string.oreality_mode_title), current,
                    options(context, R.array.oreality_mode_entries, R.array.oreality_mode_values)
                        .map { (v, label) -> item(v, label, icon(AudioIcons.orealityMode(v))) },
                )
            }
            AudioEffects.MODE_DOLBY -> sections += section(
                SECTION_DOLBY, context.getString(R.string.dolby_profile_title),
                DolbyController.get(context).getProfile(),
                options(context, R.array.dolby_profile_entries, R.array.dolby_profile_values)
                    .map { (v, label) -> item(v, label, icon(AudioIcons.dolbyProfile(v))) },
            )
        }
        val settings = PendingIntent.getActivity(
            context, 0,
            Intent(context, OrealityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Bundle().apply {
            putString(KEY_TITLE, context.getString(R.string.audio_effects_title))
            putParcelableArrayList(KEY_SECTIONS, sections)
            putParcelable(KEY_SETTINGS, settings)
        }
    }

    private fun options(context: Context, entries: Int, values: Int): List<Pair<Int, String>> {
        val names = context.resources.getStringArray(entries)
        return context.resources.getStringArray(values).map { it.toInt() }.zip(names)
    }

    private fun icon(vector: androidx.compose.ui.graphics.vector.ImageVector): Icon =
        synchronized(icons) { icons.getOrPut(vector.name) { AudioIcons.toIcon(vector) } }

    private fun section(id: String, title: String?, selected: Int?, items: List<Bundle>) =
        Bundle().apply {
            putString(KEY_ID, id)
            title?.let { putString(KEY_TITLE, it) }
            selected?.let { putString(KEY_SELECTED, it.toString()) }
            putParcelableArrayList(KEY_ITEMS, ArrayList(items))
        }

    private fun item(id: Int, label: String, icon: Icon) =
        Bundle().apply {
            putString(KEY_ID, id.toString())
            putString(KEY_LABEL, label)
            putParcelable(KEY_ICON, icon)
        }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun update(
        uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?,
    ) = 0

    private companion object {
        const val TAG = "AudioPanelProvider"
        const val METHOD_GET = "get_panel"
        const val METHOD_SELECT = "select"
        const val KEY_TITLE = "title"
        const val KEY_SECTIONS = "sections"
        const val KEY_ID = "id"
        const val KEY_ITEMS = "items"
        const val KEY_SELECTED = "selected"
        const val KEY_LABEL = "label"
        const val KEY_ICON = "icon"
        const val KEY_SETTINGS = "settings"
        const val KEY_SECTION = "section"
        const val KEY_ITEM = "item"
        const val SECTION_ENGINE = "engine"
        const val SECTION_OREALITY = "oreality"
        const val SECTION_DOLBY = "dolby"
        val icons = HashMap<String, Icon>()
    }
}
