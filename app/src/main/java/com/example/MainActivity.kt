package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.model.AppDestination
import com.example.model.ConvertedFileItem
import com.example.ui.components.OperationOverlayDialog
import com.example.ui.screens.ConvertScreen
import com.example.ui.screens.FilesScreen
import com.example.ui.screens.MergeScreen
import com.example.ui.screens.SplitScreen
import com.example.ui.theme.BelgeProTheme
import com.example.util.FileShareHelper
import com.example.viewmodel.ConverterViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            BelgeProTheme {
                BelgeProApp()
            }
        }
    }
}

private data class NavTabMeta(
    val destination: AppDestination,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val NAV_TABS = listOf(
    NavTabMeta(AppDestination.CONVERT, R.string.nav_convert, Icons.Filled.SwapHoriz, Icons.Outlined.SwapHoriz),
    NavTabMeta(AppDestination.MERGE, R.string.nav_merge, Icons.AutoMirrored.Filled.MergeType, Icons.AutoMirrored.Filled.MergeType),
    NavTabMeta(AppDestination.SPLIT, R.string.nav_split, Icons.Filled.ContentCut, Icons.Outlined.ContentCut),
    NavTabMeta(AppDestination.FILES, R.string.nav_files, Icons.Filled.Folder, Icons.Outlined.Folder)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BelgeProApp(
    viewModel: ConverterViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var keepPresetTarget by remember { mutableStateOf(false) }

    BackHandler(enabled = state.activeDestination != AppDestination.CONVERT) {
        viewModel.navigateTo(AppDestination.CONVERT)
    }

    LaunchedEffect(state.snackbarMessage) {
        state.snackbarMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearSnackbar()
        }
    }

    // Zero-permission SAF & Photo Picker Launchers
    val anyDocumentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.setConvertSources(listOf(uri), autoSuggestTarget = !keepPresetTarget)
        }
        keepPresetTarget = false
    }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 50)
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.setConvertSources(uris, autoSuggestTarget = !keepPresetTarget)
        }
        keepPresetTarget = false
    }

    val mergePdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.addMergePdfs(uris)
    }

    val splitPdfPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.selectSplitPdf(uri)
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { destUri ->
        viewModel.completeExportToUri(destUri)
    }

    fun launchDocumentPicker() {
        anyDocumentPicker.launch(
            arrayOf(
                "application/pdf",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/msword",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "application/vnd.ms-excel",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                "application/vnd.ms-powerpoint",
                "application/vnd.oasis.opendocument.text",
                "application/vnd.oasis.opendocument.spreadsheet",
                "application/vnd.oasis.opendocument.presentation",
                "application/rtf",
                "text/rtf",
                "text/csv",
                "text/tab-separated-values",
                "text/plain",
                "text/html",
                "image/*",
                "*/*"
            )
        )
    }

    fun launchImagePicker() {
        imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    fun openConvertedFile(item: ConvertedFileItem) {
        val uri = viewModel.repository.getFileProviderUri(item.file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, item.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, item.displayName))
        }.onFailure {
            viewModel.showMessage(context.getString(R.string.error_no_app_to_open))
        }
    }

    fun shareFileToWhatsApp(item: ConvertedFileItem) {
        val uri = viewModel.repository.getFileProviderUri(item.file)
        val outcome = FileShareHelper.shareToWhatsApp(context, uri, item)
        outcome.infoMessage?.let { viewModel.showMessage(it) }
    }

    fun shareFileByEmail(item: ConvertedFileItem) {
        val uri = viewModel.repository.getFileProviderUri(item.file)
        val outcome = FileShareHelper.shareByEmail(context, uri, item)
        outcome.infoMessage?.let { viewModel.showMessage(it) }
    }

    fun shareConvertedFile(item: ConvertedFileItem) {
        val uri = viewModel.repository.getFileProviderUri(item.file)
        val outcome = FileShareHelper.shareViaChooser(context, uri, item)
        outcome.infoMessage?.let { viewModel.showMessage(it) }
    }

    fun saveConvertedFile(item: ConvertedFileItem) {
        viewModel.prepareExport(item)
        exportLauncher.launch(item.displayName)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 700.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground
                    )
                )
            },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar(
                        windowInsets = WindowInsets.navigationBars,
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        NAV_TABS.forEach { tab ->
                            val selected = state.activeDestination == tab.destination
                            NavigationBarItem(
                                selected = selected,
                                onClick = { viewModel.navigateTo(tab.destination) },
                                icon = {
                                    NavTabIcon(
                                        tab = tab,
                                        selected = selected,
                                        filesCount = state.convertedFiles.size
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("nav_${tab.destination.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        NAV_TABS.forEach { tab ->
                            val selected = state.activeDestination == tab.destination
                            NavigationRailItem(
                                selected = selected,
                                onClick = { viewModel.navigateTo(tab.destination) },
                                icon = {
                                    NavTabIcon(
                                        tab = tab,
                                        selected = selected,
                                        filesCount = state.convertedFiles.size
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("rail_${tab.destination.name.lowercase()}")
                            )
                        }
                    }
                }

                Crossfade(
                    targetState = state.activeDestination,
                    label = "main_tab_crossfade",
                    modifier = Modifier.weight(1f)
                ) { dest ->
                    when (dest) {
                        AppDestination.CONVERT -> ConvertScreen(
                            state = state,
                            onSelectTargetFormat = viewModel::selectTargetFormat,
                            onQuickPresetClick = { preset ->
                                viewModel.selectTargetFormat(preset.targetFormat)
                                keepPresetTarget = true
                                if (preset.pickImages) launchImagePicker() else launchDocumentPicker()
                            },
                            onPickAnyDocument = {
                                keepPresetTarget = false
                                launchDocumentPicker()
                            },
                            onPickImages = {
                                keepPresetTarget = false
                                launchImagePicker()
                            },
                            onRemoveSource = viewModel::removeConvertSource,
                            onClearSources = viewModel::clearConvertSources,
                            onToggleAdvancedOptions = viewModel::toggleAdvancedOptions,
                            onPageSizeChange = viewModel::setPageSize,
                            onImageQualityChange = viewModel::setImageQuality,
                            onJpgExtensionChange = viewModel::setJpgExtension,
                            onEnableOcrChange = viewModel::setEnableOcr,
                            onPreserveVisualsChange = viewModel::setPreserveVisualsInOffice,
                            onOutputNameChange = viewModel::setConvertOutputName,
                            onStartConversion = viewModel::startConversion
                        )

                        AppDestination.MERGE -> MergeScreen(
                            state = state,
                            onAddPdfs = { mergePdfPicker.launch(arrayOf("application/pdf")) },
                            onMoveItem = viewModel::moveMergeItem,
                            onRemoveItem = viewModel::removeMergeItem,
                            onClearList = viewModel::clearMergeList,
                            onOutputNameChange = viewModel::setMergeOutputName,
                            onStartMerge = viewModel::startMerge
                        )

                        AppDestination.SPLIT -> SplitScreen(
                            state = state,
                            onPickPdf = { splitPdfPicker.launch(arrayOf("application/pdf")) },
                            onClearSource = viewModel::clearSplitSource,
                            onSplitModeChange = viewModel::setSplitMode,
                            onTogglePage = viewModel::toggleSplitPage,
                            onSelectAllPages = viewModel::selectAllSplitPages,
                            onRangeInputChange = viewModel::setSplitRangeInput,
                            onChunkSizeChange = viewModel::setSplitChunkSize,
                            onOutputNameChange = viewModel::setSplitOutputName,
                            onStartSplit = viewModel::startSplit
                        )

                        AppDestination.FILES -> FilesScreen(
                            state = state,
                            onSelectFilter = viewModel::setFileFilter,
                            onOpenFile = ::openConvertedFile,
                            onSaveFile = ::saveConvertedFile,
                            onShareWhatsApp = ::shareFileToWhatsApp,
                            onShareEmail = ::shareFileByEmail,
                            onShareFile = ::shareConvertedFile,
                            onDeleteFile = viewModel::deleteFile,
                            onGoToConvert = { viewModel.navigateTo(AppDestination.CONVERT) }
                        )
                    }
                }
            }
        }
    }

    OperationOverlayDialog(
        state = state.operationState,
        onDismiss = viewModel::dismissOperationDialog,
        onOpenFile = ::openConvertedFile,
        onSaveFile = ::saveConvertedFile,
        onShareWhatsApp = ::shareFileToWhatsApp,
        onShareEmail = ::shareFileByEmail,
        onShareFile = ::shareConvertedFile
    )
}

@Composable
private fun NavTabIcon(
    tab: NavTabMeta,
    selected: Boolean,
    filesCount: Int
) {
    val icon = if (selected) tab.selectedIcon else tab.unselectedIcon
    if (tab.destination == AppDestination.FILES && filesCount > 0) {
        BadgedBox(
            badge = {
                Badge {
                    Text(if (filesCount > 99) "99+" else "$filesCount")
                }
            }
        ) {
            Icon(imageVector = icon, contentDescription = null)
        }
    } else {
        Icon(imageVector = icon, contentDescription = null)
    }
}
