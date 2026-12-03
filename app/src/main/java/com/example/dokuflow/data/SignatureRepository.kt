package com.example.dokuflow.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.dokuflow.pdf.annotate.Signature
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Signatures the user chose to remember, newest first. Stored as vector strokes, never as images. */
class SignatureRepository(private val dataStore: DataStore<Preferences>) {

    val signatures: Flow<List<Signature>> = dataStore.data.map { decode(it[KEY]) }

    suspend fun add(signature: Signature) {
        dataStore.edit { prefs ->
            val updated = (listOf(signature) + decode(prefs[KEY])).take(MAX_SIGNATURES)
            prefs[KEY] = json.encodeToString(updated)
        }
    }

    suspend fun remove(id: Long) {
        dataStore.edit { prefs ->
            prefs[KEY] = json.encodeToString(decode(prefs[KEY]).filterNot { it.id == id })
        }
    }

    private fun decode(raw: String?): List<Signature> {
        if (raw.isNullOrEmpty()) return emptyList()
        return try {
            json.decodeFromString(raw)
        } catch (_: SerializationException) {
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private companion object {
        val KEY = stringPreferencesKey("signatures")
        const val MAX_SIGNATURES = 4
        val json = Json { ignoreUnknownKeys = true }
    }
}
