package com.example.dokuflow.ui.settings

import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dokuflow.data.DocumentLibrary
import com.example.dokuflow.data.SettingsRepository
import com.example.dokuflow.data.ThemeMode
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val settings: SettingsRepository,
    private val library: DocumentLibrary,
) : ViewModel() {

    val themeMode: StateFlow<ThemeMode?> = settings.themeMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val nightReading: StateFlow<Boolean> = settings.nightReading
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            settings.setThemeMode(mode)
            // Recreates the activity in the new mode; navigation state is restored.
            AppCompatDelegate.setDefaultNightMode(mode.nightMode)
        }
    }

    fun setNightReading(enabled: Boolean) {
        viewModelScope.launch { settings.setNightReading(enabled) }
    }

    fun clearRecents() {
        viewModelScope.launch { library.forgetAll() }
    }
}
