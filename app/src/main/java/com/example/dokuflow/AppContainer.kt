package com.example.dokuflow

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import com.example.dokuflow.data.DeviceFiles
import com.example.dokuflow.data.DocumentLibrary
import com.example.dokuflow.data.OutputStore
import com.example.dokuflow.data.RecentFilesRepository
import com.example.dokuflow.data.SettingsRepository
import com.example.dokuflow.data.SignatureRepository
import com.example.dokuflow.office.OfficeRenderer
import com.example.dokuflow.pdf.PdfToolbox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "dokuflow")

/** Manual dependency container; one instance per process, owned by [DokuFlowApp]. */
class AppContainer(val application: Application) {
    private val appContext: Context = application

    /** For writes that must outlive a screen (e.g. saving the reading position on exit). */
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings = SettingsRepository(appContext.dataStore)
    val library = DocumentLibrary(appContext, RecentFilesRepository(appContext.dataStore))
    val signatures = SignatureRepository(appContext.dataStore)
    val output = OutputStore(appContext)
    val toolbox = PdfToolbox(appContext, output)
    val officeRenderer = OfficeRenderer(appContext)
    val deviceFiles = DeviceFiles(appContext)
}
