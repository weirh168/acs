package com.wangzan101.mika.settings

import android.content.Context

/** Persistent creator-mode and selected-preset state shared by chat and settings. */
object CreatorPrefs {
    private const val NAME = "acs_creator"
    private const val CREATOR = "creator_mode"
    private const val PRESET = "preset_id"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun creatorMode(context: Context): Boolean = prefs(context).getBoolean(CREATOR, false)

    fun setCreatorMode(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(CREATOR, on).apply()
    }

    fun presetId(context: Context): String? =
        prefs(context).getString(PRESET, null)?.takeIf(String::isNotBlank)

    fun setPresetId(context: Context, id: String?) {
        prefs(context).edit().apply {
            if (id.isNullOrBlank()) remove(PRESET) else putString(PRESET, id)
        }.apply()
    }
}
