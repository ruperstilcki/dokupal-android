package com.example.dokuflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException

/** Persists the recent-files list as JSON inside the app's Preferences DataStore. */
class RecentFilesRepository(private val dataStore: DataStore<Preferences>) {

    val recentFiles: Flow<List<RecentFile>> = dataStore.data
        .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { decode(it[KEY]) }
        .distinctUntilChanged()

    suspend fun find(uri: String): RecentFile? = recentFiles.first().firstOrNull { it.uri == uri }

    suspend fun upsert(entry: RecentFile): RecentFiles.UpsertResult {
        var result = RecentFiles.UpsertResult(emptyList(), emptyList())
        dataStore.edit { prefs ->
            result = RecentFiles.upsert(decode(prefs[KEY]), entry)
            prefs[KEY] = encode(result.files)
        }
        return result
    }

    suspend fun update(uri: String, transform: (RecentFile) -> RecentFile) {
        dataStore.edit { prefs ->
            prefs[KEY] = encode(RecentFiles.update(decode(prefs[KEY]), uri, transform))
        }
    }

    suspend fun remove(uri: String) {
        dataStore.edit { prefs -> prefs[KEY] = encode(RecentFiles.remove(decode(prefs[KEY]), uri)) }
    }

    /** Removes every entry that is not a favorite and returns what was removed. */
    suspend fun clear(): List<RecentFile> {
        var removed = emptyList<RecentFile>()
        dataStore.edit { prefs ->
            val (favorites, others) = decode(prefs[KEY]).partition { it.favorite }
            removed = others
            if (favorites.isEmpty()) prefs.remove(KEY) else prefs[KEY] = encode(favorites)
        }
        return removed
    }

    private fun decode(raw: String?): List<RecentFile> {
        if (raw.isNullOrEmpty()) return emptyList()
        return try {
            json.decodeFromString<List<RecentFile>>(raw)
        } catch (_: SerializationException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private fun encode(files: List<RecentFile>): String = json.encodeToString(files)

    private companion object {
        val KEY = stringPreferencesKey("recent_files")
        val json = Json { ignoreUnknownKeys = true }
    }
}
