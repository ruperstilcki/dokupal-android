package com.example.dokuflow.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.dokuflow.data.DocumentLibrary
import com.example.dokuflow.data.RecentFile
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class HomeViewModel(private val library: DocumentLibrary) : ViewModel() {

    /** null while loading, so the empty state does not flash before the list arrives. */
    val recentFiles: StateFlow<List<RecentFile>?> = library.recentFiles
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun remove(file: RecentFile) {
        viewModelScope.launch { library.forget(file.uri) }
    }

    fun toggleFavorite(file: RecentFile) {
        viewModelScope.launch { library.toggleFavorite(file.uri) }
    }

    fun clearAll() {
        viewModelScope.launch { library.forgetAll() }
    }
}
