package com.example.dokuflow.ui.viewer

import android.annotation.SuppressLint
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.util.SparseArray
import android.view.View
import androidx.core.util.size
import androidx.pdf.ExperimentalPdfApi
import androidx.pdf.PdfDocument
import androidx.pdf.view.PdfView
import androidx.pdf.viewer.fragment.PdfViewerFragment

/**
 * Thin extension of androidx.pdf's viewer that reports load results, the visible page and
 * immersive-mode requests to the Compose screen, and adds go-to-page, restoring the last
 * reading position and a color-inverted "night reading" mode.
 *
 * Must keep a public no-arg constructor: the FragmentManager recreates it reflectively.
 */
class DokuPdfViewerFragment : PdfViewerFragment() {

    interface Callbacks {
        fun onDocumentLoaded(pageCount: Int)
        fun onDocumentError(error: Throwable)
        fun onImmersiveModeRequested(enterImmersive: Boolean)
        fun onVisiblePageChanged(page: Int)
    }

    var callbacks: Callbacks? = null

    private var boundPdfView: PdfView? = null
    private var pageCount = 0
    private var initialPage: Int? = null
    /** Survives recreation so a rotation does not jump back to the saved page. */
    private var initialPageApplied = false
    private var nightReading = false

    private val viewportListener = object : PdfView.OnViewportChangedListener {
        override fun onViewportChanged(
            firstVisiblePage: Int,
            visiblePagesCount: Int,
            pageLocations: SparseArray<RectF>,
            zoomLevel: Float,
        ) {
            // Until the saved position is restored, page 0 is not a real reading position.
            if (!initialPageApplied) return
            callbacks?.onVisiblePageChanged(mostVisiblePage(firstVisiblePage, pageLocations))
        }
    }

    /**
     * The page covering most of the viewport. "First visible" would report page N while only
     * a sliver of its bottom is still on screen. [locations] are in view coordinates.
     */
    private fun mostVisiblePage(firstVisible: Int, locations: SparseArray<RectF>): Int {
        val viewHeight = boundPdfView?.height?.toFloat()?.takeIf { it > 0f } ?: return firstVisible
        var best = firstVisible
        var bestHeight = 0f
        for (i in 0 until locations.size) {
            val rect = locations.valueAt(i)
            val visibleHeight = minOf(rect.bottom, viewHeight) - maxOf(rect.top, 0f)
            if (visibleHeight > bestHeight) {
                bestHeight = visibleHeight
                best = locations.keyAt(i)
            }
        }
        return best
    }

    /** Closes the in-document search bar; returns false if it was not open. */
    fun closeSearchIfActive(): Boolean {
        if (!isTextSearchActive) return false
        isTextSearchActive = false
        return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        initialPageApplied = savedInstanceState?.getBoolean(KEY_INITIAL_PAGE_APPLIED) ?: false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_INITIAL_PAGE_APPLIED, initialPageApplied)
    }

    /** Fires once pages are actually laid out, i.e. when scrolling to a page is possible. */
    private val firstContentListener = object : PdfView.OnFirstContentLoadListener {
        override fun onFirstContentLoad() = maybeApplyInitialPage()
    }

    @OptIn(ExperimentalPdfApi::class)
    override fun onPdfViewCreated(pdfView: PdfView) {
        super.onPdfViewCreated(pdfView)
        boundPdfView = pdfView
        pdfView.addOnViewportChangedListener(viewportListener)
        pdfView.addOnFirstContentLoadListener(firstContentListener)
        applyNightReading()
    }

    override fun onDestroyView() {
        boundPdfView?.removeOnViewportChangedListener(viewportListener)
        boundPdfView?.removeOnFirstContentLoadListener(firstContentListener)
        boundPdfView = null
        super.onDestroyView()
    }

    // Note: the base class calls this *before* it hands the document to PdfView, so no
    // scrolling may happen here; the saved page is applied from [firstContentListener].
    override fun onLoadDocumentSuccess(document: PdfDocument) {
        super.onLoadDocumentSuccess(document)
        pageCount = document.pageCount
        callbacks?.onDocumentLoaded(pageCount)
    }

    /**
     * The base viewer shows an "edit" button that hands the PDF to an external annotation app,
     * and re-enables it after every load / immersive change based on this check. DokuFlow
     * provides its own editing tools, so the hand-off is disabled here. The hook is
     * library-group restricted; re-verify it whenever androidx.pdf is upgraded.
     */
    @SuppressLint("RestrictedApi")
    override fun checkAnnotationIntentResolvability(uri: Uri): Boolean = false

    override fun onLoadDocumentError(error: Throwable) {
        super.onLoadDocumentError(error)
        callbacks?.onDocumentError(error)
    }

    override fun onRequestImmersiveMode(enterImmersive: Boolean) {
        super.onRequestImmersiveMode(enterImmersive)
        callbacks?.onImmersiveModeRequested(enterImmersive)
    }

    /** Page (zero-based) to show once the document has loaded; applied only once per document. */
    fun setInitialPage(page: Int) {
        initialPage = page
        maybeApplyInitialPage()
    }

    fun goToPage(page: Int) {
        val view = boundPdfView ?: return
        if (pageCount <= 0 || view.pdfDocument == null) return
        view.scrollToPage(page.coerceIn(0, pageCount - 1))
    }

    fun setNightReading(enabled: Boolean) {
        if (nightReading == enabled) return
        nightReading = enabled
        applyNightReading()
    }

    /** Needs both the saved page (from storage) and a laid-out document; whichever comes last applies it. */
    private fun maybeApplyInitialPage() {
        val page = initialPage ?: return
        if (initialPageApplied || pageCount <= 0 || boundPdfView?.pdfDocument == null) return
        initialPageApplied = true
        if (page in 1 until pageCount) goToPage(page)
    }

    private fun applyNightReading() {
        val view = boundPdfView ?: return
        if (nightReading) {
            val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(INVERT_MATRIX) }
            view.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        } else {
            view.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    private companion object {
        const val KEY_INITIAL_PAGE_APPLIED = "dokuflow.initial_page_applied"

        val INVERT_MATRIX = floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        )
    }
}
