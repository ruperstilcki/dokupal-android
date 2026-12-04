package com.example.dokuflow.ui.navigation

import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.dokuflow.AppContainer
import com.example.dokuflow.R
import com.example.dokuflow.data.RecentFile
import com.example.dokuflow.office.OfficeFormat
import com.example.dokuflow.ui.office.OfficeViewModel
import com.example.dokuflow.ui.office.OfficeViewerScreen
import com.example.dokuflow.ui.office.DocEditorScreen
import com.example.dokuflow.ui.office.DocEditorViewModel
import com.example.dokuflow.ui.office.SheetEditorScreen
import com.example.dokuflow.ui.office.SheetEditorViewModel
import com.example.dokuflow.ui.annotate.AnnotateScreen
import com.example.dokuflow.ui.annotate.AnnotateViewModel
import com.example.dokuflow.ui.home.DeviceFilesViewModel
import com.example.dokuflow.ui.home.HomeScreen
import com.example.dokuflow.ui.home.HomeViewModel
import com.example.dokuflow.ui.settings.LicensesScreen
import com.example.dokuflow.ui.settings.SettingsScreen
import com.example.dokuflow.ui.settings.SettingsViewModel
import com.example.dokuflow.data.SavedFile
import com.example.dokuflow.ui.tools.Tool
import com.example.dokuflow.ui.tools.pdf.CompressScreen
import com.example.dokuflow.ui.tools.pdf.OcrScreen
import com.example.dokuflow.ui.tools.pdf.OcrViewModel
import com.example.dokuflow.ui.tools.pdf.CompressViewModel
import com.example.dokuflow.ui.tools.pdf.PageNumbersScreen
import com.example.dokuflow.ui.tools.pdf.PageNumbersViewModel
import com.example.dokuflow.ui.tools.pdf.PasswordScreen
import com.example.dokuflow.ui.tools.pdf.PasswordViewModel
import com.example.dokuflow.ui.tools.pdf.ToImagesScreen
import com.example.dokuflow.ui.tools.pdf.ToImagesViewModel
import com.example.dokuflow.ui.tools.pdf.WatermarkScreen
import com.example.dokuflow.ui.tools.pdf.WatermarkViewModel
import com.example.dokuflow.ui.tools.images.ImagesToPdfScreen
import com.example.dokuflow.ui.tools.images.ImagesToPdfViewModel
import com.example.dokuflow.ui.tools.merge.MergeScreen
import com.example.dokuflow.ui.tools.merge.MergeViewModel
import com.example.dokuflow.ui.tools.organize.OrganizeScreen
import com.example.dokuflow.ui.tools.organize.OrganizeViewModel
import com.example.dokuflow.ui.tools.scan.ScanViewModel
import com.example.dokuflow.ui.tools.split.SplitScreen
import com.example.dokuflow.ui.tools.split.SplitViewModel
import com.example.dokuflow.ui.viewer.PdfViewerScreen
import com.example.dokuflow.ui.viewer.ViewerViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.IOException

@Serializable
data object HomeRoute

@Serializable
data class ViewerRoute(val uri: String, val name: String)

@Serializable
data class OfficeRoute(val uri: String, val name: String, val format: String)

@Serializable
data class SheetEditRoute(val uri: String, val name: String)

@Serializable
data class DocEditRoute(val uri: String, val name: String)

@Serializable
data object SettingsRoute

@Serializable
data object LicensesRoute

@Serializable
data object MergeRoute

@Serializable
data object ImagesToPdfRoute

@Serializable
data class OrganizeRoute(val uri: String, val name: String)

@Serializable
data class SplitRoute(val uri: String, val name: String)

/** One of the single-PDF tools added in v0.5 ([Tool] name in [tool]). */
@Serializable
data class PdfToolRoute(val uri: String, val name: String, val tool: String)

@Serializable
data class AnnotateRoute(val uri: String, val name: String, val page: Int = 0)

/**
 * Opening a document always returns to a stack of Home → Viewer, dropping any tool screens.
 * Office and text files go to the preview, everything else to the PDF viewer.
 */
private fun NavHostController.openFile(file: RecentFile) {
    val format = OfficeFormat.detect(file.name, file.mimeType)
    val route: Any = if (format != null) OfficeRoute(file.uri, file.name, format.name) else ViewerRoute(file.uri, file.name)
    navigate(route) { popUpTo<HomeRoute>() }
}

/** Opens a tool that works on one existing PDF. */
private fun NavHostController.openTool(tool: Tool, uri: String, name: String) {
    when (tool) {
        Tool.ANNOTATE -> navigate(AnnotateRoute(uri, name))
        Tool.ORGANIZE -> navigate(OrganizeRoute(uri, name))
        Tool.SPLIT -> navigate(SplitRoute(uri, name))
        Tool.OCR, Tool.COMPRESS, Tool.PAGE_NUMBERS, Tool.WATERMARK, Tool.PROTECT, Tool.UNLOCK, Tool.PDF_TO_IMAGES ->
            navigate(PdfToolRoute(uri, name, tool.name))
        Tool.SCAN, Tool.MERGE, Tool.IMAGES_TO_PDF -> Unit
    }
}

@Composable
fun AppNavHost(container: AppContainer, incomingDocuments: Flow<Uri>) {
    val navController = rememberNavController()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    /** Registers [uri] in the library (taking a lasting read grant), then runs [then]. */
    val withDocument: (Uri, (RecentFile) -> Unit) -> Unit = remember(scope, container) {
        { uri, then ->
            scope.launch {
                try {
                    then(container.library.open(uri))
                } catch (_: IOException) {
                    Toast.makeText(context, R.string.home_open_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val openDocument: (Uri) -> Unit = remember(navController, withDocument) {
        { uri -> withDocument(uri) { file -> navController.openFile(file) } }
    }

    LaunchedEffect(incomingDocuments) {
        incomingDocuments.collect { openDocument(it) }
    }

    NavHost(navController = navController, startDestination = HomeRoute) {
        composable<HomeRoute> {
            HomeScreen(
                viewModel = viewModel { HomeViewModel(container.library) },
                scanViewModel = viewModel { ScanViewModel(container.application, container.toolbox) },
                filesViewModel = viewModel { DeviceFilesViewModel(container.deviceFiles) },
                onOpenDocument = openDocument,
                onOpenRecent = { navController.openFile(it) },
                onOpenSettings = dropUnlessResumed { navController.navigate(SettingsRoute) },
                onOpenTool = { tool ->
                    when (tool) {
                        Tool.MERGE -> navController.navigate(MergeRoute)
                        Tool.IMAGES_TO_PDF -> navController.navigate(ImagesToPdfRoute)
                        else -> Unit
                    }
                },
                onOpenToolWithDocument = { tool, uri ->
                    withDocument(uri) { file -> navController.openTool(tool, file.uri, file.name) }
                },
            )
        }
        composable<ViewerRoute> { entry ->
            val route = entry.toRoute<ViewerRoute>()
            PdfViewerScreen(
                uri = route.uri,
                name = route.name,
                viewModel = viewModel {
                    ViewerViewModel(container.application, route.uri, container.library, container.settings, container.toolbox, container.applicationScope)
                },
                onBack = dropUnlessResumed { navController.popBackStack() },
                onOpenTool = { tool ->
                    // Ignore a second tap while the first navigation is still running.
                    if (entry.lifecycle.currentState == Lifecycle.State.RESUMED) navController.openTool(tool, route.uri, route.name)
                },
                onAnnotate = { page -> navController.navigate(AnnotateRoute(route.uri, route.name, page)) },
            )
        }
        composable<OfficeRoute> { entry ->
            val route = entry.toRoute<OfficeRoute>()
            val format = remember(route.format) { OfficeFormat.valueOf(route.format) }
            OfficeViewerScreen(
                uri = route.uri,
                name = route.name,
                viewModel = viewModel {
                    OfficeViewModel(container.application, route.uri.toUri(), route.name, format, container.officeRenderer, container.library)
                },
                onBack = dropUnlessResumed { navController.popBackStack() },
                onEditCells = dropUnlessResumed { navController.navigate(SheetEditRoute(route.uri, route.name)) },
                onEditText = dropUnlessResumed { navController.navigate(DocEditRoute(route.uri, route.name)) },
            )
        }
        composable<DocEditRoute> { entry ->
            val route = entry.toRoute<DocEditRoute>()
            DocEditorScreen(
                uri = route.uri,
                name = route.name,
                viewModel = viewModel {
                    DocEditorViewModel(container.application, route.uri.toUri(), route.name, container.officeRenderer, container.output)
                },
                onBack = dropUnlessResumed { navController.popBackStack() },
                onOpenResult = { openDocument(it.uri) },
            )
        }
        composable<SheetEditRoute> { entry ->
            val route = entry.toRoute<SheetEditRoute>()
            SheetEditorScreen(
                uri = route.uri,
                name = route.name,
                viewModel = viewModel {
                    SheetEditorViewModel(container.application, route.uri.toUri(), route.name, container.officeRenderer, container.output)
                },
                onBack = dropUnlessResumed { navController.popBackStack() },
                onOpenResult = { openDocument(it.uri) },
            )
        }
        composable<SettingsRoute> {
            SettingsScreen(
                viewModel = viewModel { SettingsViewModel(container.settings, container.library) },
                onBack = dropUnlessResumed { navController.popBackStack() },
                onOpenLicenses = dropUnlessResumed { navController.navigate(LicensesRoute) },
            )
        }
        composable<LicensesRoute> {
            LicensesScreen(onBack = dropUnlessResumed { navController.popBackStack() })
        }
        composable<MergeRoute> {
            MergeScreen(
                viewModel = viewModel { MergeViewModel(container.application, container.toolbox) },
                onBack = dropUnlessResumed { navController.popBackStack() },
                onOpenResult = { openDocument(it.uri) },
            )
        }
        composable<ImagesToPdfRoute> {
            ImagesToPdfScreen(
                viewModel = viewModel { ImagesToPdfViewModel(container.application, container.toolbox) },
                onBack = dropUnlessResumed { navController.popBackStack() },
                onOpenResult = { openDocument(it.uri) },
            )
        }
        composable<OrganizeRoute> { entry ->
            val route = entry.toRoute<OrganizeRoute>()
            OrganizeScreen(
                viewModel = viewModel {
                    OrganizeViewModel(
                        context = container.application,
                        uri = route.uri.toUri(),
                        documentName = route.name,
                        toolbox = container.toolbox,
                        applicationScope = container.applicationScope,
                    )
                },
                documentName = route.name,
                onBack = dropUnlessResumed { navController.popBackStack() },
                onOpenResult = { openDocument(it.uri) },
            )
        }
        composable<AnnotateRoute> { entry ->
            val route = entry.toRoute<AnnotateRoute>()
            AnnotateScreen(
                viewModel = viewModel {
                    AnnotateViewModel(
                        context = container.application,
                        uri = route.uri.toUri(),
                        documentName = route.name,
                        initialPage = route.page,
                        toolbox = container.toolbox,
                        signatureRepository = container.signatures,
                        applicationScope = container.applicationScope,
                    )
                },
                documentName = route.name,
                onBack = dropUnlessResumed { navController.popBackStack() },
                onOpenResult = { openDocument(it.uri) },
            )
        }
        composable<PdfToolRoute> { entry ->
            val route = entry.toRoute<PdfToolRoute>()
            val uri = route.uri.toUri()
            val onBack = dropUnlessResumed { navController.popBackStack() }
            val onOpenResult: (SavedFile) -> Unit = { openDocument(it.uri) }
            val app = container.application
            val toolbox = container.toolbox
            when (Tool.valueOf(route.tool)) {
                Tool.OCR -> OcrScreen(
                    viewModel { OcrViewModel(app, uri, route.name, toolbox) }, route.name, onBack, onOpenResult,
                )
                Tool.COMPRESS -> CompressScreen(
                    viewModel { CompressViewModel(app, uri, route.name, toolbox) }, route.name, onBack, onOpenResult,
                )
                Tool.PAGE_NUMBERS -> PageNumbersScreen(
                    viewModel { PageNumbersViewModel(app, uri, route.name, toolbox) }, route.name, onBack, onOpenResult,
                )
                Tool.WATERMARK -> WatermarkScreen(
                    viewModel { WatermarkViewModel(app, uri, route.name, toolbox) }, route.name, onBack, onOpenResult,
                )
                Tool.PROTECT, Tool.UNLOCK -> PasswordScreen(
                    viewModel { PasswordViewModel(app, uri, route.name, unlock = route.tool == Tool.UNLOCK.name, toolbox) },
                    route.name, onBack, onOpenResult,
                )
                Tool.PDF_TO_IMAGES -> ToImagesScreen(
                    viewModel { ToImagesViewModel(app, uri, route.name, toolbox) }, route.name, onBack, onOpenResult,
                )
                else -> LaunchedEffect(Unit) { navController.popBackStack() }
            }
        }
        composable<SplitRoute> { entry ->
            val route = entry.toRoute<SplitRoute>()
            SplitScreen(
                viewModel = viewModel {
                    SplitViewModel(container.application, route.uri.toUri(), route.name, container.toolbox)
                },
                documentName = route.name,
                onBack = dropUnlessResumed { navController.popBackStack() },
                onOpenResult = { openDocument(it.uri) },
            )
        }
    }
}
