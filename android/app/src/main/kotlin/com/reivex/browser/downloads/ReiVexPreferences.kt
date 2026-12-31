package com.reivex.browser.downloads

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Small, app-local preferences store for browser protection and transfer settings. */
internal class ReiVexPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("reivex_preferences", Context.MODE_PRIVATE)

    suspend fun getPreference(key: String, defaultValue: String): String = withContext(Dispatchers.IO) {
        preferences.getString(key, defaultValue) ?: defaultValue
    }

    suspend fun getTransferPreset(): Map<String, String> = withContext(Dispatchers.IO) {
        val snapshot = preferences.all
        com.reivex.browser.portability.TransferPreferencesBackup.settings.associate { field ->
            field.key to ((snapshot[field.key] as? String) ?: field.fallback)
        }
    }

    suspend fun setTransferPreset(values: Map<String, String>) = withContext(Dispatchers.IO) {
        val allowed = com.reivex.browser.portability.TransferPreferencesBackup.settings.associateBy { it.key }
        require(values.keys == allowed.keys && values.all { (key, value) -> value in allowed.getValue(key).options })
        val old = preferences.edit()
        values.forEach { (key, value) -> old.putString(key, value) }
        check(old.commit()) { "Could not persist transfer preset" }
    }

    suspend fun setPreferences(values: Map<String, String>) = withContext(Dispatchers.IO) {
        val edit = preferences.edit()
        values.forEach { (key, value) -> edit.putString(key, value) }
        check(edit.commit()) { "Could not persist preferences" }
    }

    suspend fun setPreference(key: String, value: String) = withContext(Dispatchers.IO) {
        check(preferences.edit().putString(key, value).commit()) { "Could not persist preference" }
    }
}
