package app.dokupal

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import app.dokupal.data.DeviceFiles
import app.dokupal.data.DocumentLibrary
import app.dokupal.data.OutputStore
import app.dokupal.data.RecentFilesRepository
import app.dokupal.data.SettingsRepository
import app.dokupal.data.SignatureRepository
import app.dokupal.office.OfficeRenderer
import app.dokupal.pdf.PdfToolbox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "dokupal")

/** Manual dependency container; one instance per process, owned by [DokuPalApp]. */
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
