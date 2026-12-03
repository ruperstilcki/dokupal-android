package com.example.dokuflow

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class DokuFlowApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // PDFBox loads its fonts and glyph lists from the APK assets.
        PDFBoxResourceLoader.init(this)
        container = AppContainer(this)
        // Copies of Office documents are only needed while a preview is open.
        container.officeRenderer.clearCache()
        // Apply the saved light/dark choice before the first activity is created, so both the
        // Compose UI and the View-based PDF viewer start in the right mode (no flash).
        val themeMode = runBlocking { container.settings.themeMode.first() }
        AppCompatDelegate.setDefaultNightMode(themeMode.nightMode)
    }
}
