package com.example.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.DocumentRepository
import com.example.model.AppDestination
import com.example.model.ConvertedFileItem
import com.example.model.FileCategory
import com.example.model.ImageQualityOption
import com.example.model.JpgExtensionOption
import com.example.model.PageSizeOption
import com.example.model.SelectedSourceFile
import com.example.model.SourceKind
import com.example.model.SplitMode
import com.example.model.TargetFormat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface OperationUiState {
    data object Idle : OperationUiState
    data class Running(val progress: Float, val statusMessage: String) : OperationUiState
    data class Success(
        val items: List<ConvertedFileItem>,
        val summary: String,
        val ocrPageCount: Int = 0,
        val preservedImageCount: Int = 0
    ) : OperationUiState
    data class Error(val message: String) : OperationUiState
}

data class ConverterUiState(
    val activeDestination: AppDestination = AppDestination.CONVERT,

    // Universal Any-to-Any Convert module state
    val convertSources: List<SelectedSourceFile> = emptyList(),
    val targetFormat: TargetFormat = TargetFormat.PDF,
    val pageSize: PageSizeOption = PageSizeOption.A4,
    val imageQuality: ImageQualityOption = ImageQualityOption.HIGH,
    val jpgExtension: JpgExtensionOption = JpgExtensionOption.JPG,
    val enableOcr: Boolean = true,
    val preserveVisualsInOffice: Boolean = false,
    val convertOutputName: String = "",
    val advancedOptionsExpanded: Boolean = false,

    // Merge module state
    val mergeSources: List<SelectedSourceFile> = emptyList(),
    val mergeThumbnails: Map<String, Bitmap> = emptyMap(),
    val mergeOutputName: String = "birlesik_belge",

    // Split module state
    val splitSource: SelectedSourceFile? = null,
    val splitThumbnails: List<Bitmap> = emptyList(),
    val isLoadingSplitThumbs: Boolean = false,
    val splitMode: SplitMode = SplitMode.SELECTED_PAGES,
    val selectedSplitPages: Set<Int> = emptySet(),
    val splitRangeInput: String = "",
    val splitChunkSize: Int = 1,
    val splitOutputName: String = "",

    // Files module state
    val convertedFiles: List<ConvertedFileItem> = emptyList(),
    val selectedFileFilter: FileCategory = FileCategory.ALL,

    // Shared operation & export state
    val operationState: OperationUiState = OperationUiState.Idle,
    val pendingExportItem: ConvertedFileItem? = null,
    val snackbarMessage: String? = null
)

class ConverterViewModel(application: Application) : AndroidViewModel(application) {

    val repository = DocumentRepository(application.applicationContext)

    private val _uiState = MutableStateFlow(ConverterUiState())
    val uiState: StateFlow<ConverterUiState> = _uiState.asStateFlow()

    init {
        refreshConvertedFiles()
    }

    fun navigateTo(destination: AppDestination) {
        _uiState.update { it.copy(activeDestination = destination) }
        if (destination == AppDestination.FILES) {
            refreshConvertedFiles()
        }
    }

    fun refreshConvertedFiles() {
        viewModelScope.launch {
            val files = repository.listConvertedFiles()
            _uiState.update { it.copy(convertedFiles = files) }
        }
    }

    // -------------------------------------------------------------------------
    // Universal Convert Module Actions
    // -------------------------------------------------------------------------
    fun selectTargetFormat(format: TargetFormat) {
        _uiState.update { it.copy(targetFormat = format) }
    }

    fun toggleAdvancedOptions() {
        _uiState.update { it.copy(advancedOptionsExpanded = !it.advancedOptionsExpanded) }
    }

    fun setConvertSources(uris: List<Uri>, autoSuggestTarget: Boolean = true) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                uris.map { uri -> repository.inspectUri(uri, inspectPdfPages = false) }
            }.onSuccess { inspected ->
                val primary = inspected.firstOrNull()
                val suggestedName = primary?.displayName?.substringBeforeLast('.') ?: ""
                _uiState.update { current ->
                    val smartTarget = if (autoSuggestTarget && primary != null) {
                        suggestSmartTarget(primary, current.targetFormat)
                    } else {
                        current.targetFormat
                    }
                    current.copy(
                        convertSources = inspected,
                        convertOutputName = suggestedName,
                        targetFormat = smartTarget
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(snackbarMessage = err.localizedMessage ?: "Dosya bilgileri okunamadı.")
                }
            }
        }
    }

    private fun suggestSmartTarget(source: SelectedSourceFile, currentTarget: TargetFormat): TargetFormat {
        val ext = source.extension.lowercase()
        if (ext == currentTarget.extension || (ext == "jpeg" && currentTarget == TargetFormat.JPG)) {
            return when (source.kind) {
                SourceKind.PDF -> TargetFormat.DOCX
                SourceKind.IMAGE -> TargetFormat.PDF
                SourceKind.OFFICE_WORD -> TargetFormat.PDF
                SourceKind.OFFICE_EXCEL -> TargetFormat.PDF
                SourceKind.OFFICE_PPT -> TargetFormat.PDF
                else -> TargetFormat.PDF
            }
        }
        return currentTarget
    }

    fun removeConvertSource(id: String) {
        _uiState.update { state ->
            state.copy(convertSources = state.convertSources.filterNot { it.id == id })
        }
    }

    fun clearConvertSources() {
        _uiState.update { it.copy(convertSources = emptyList(), convertOutputName = "") }
    }

    fun setPageSize(option: PageSizeOption) = _uiState.update { it.copy(pageSize = option) }
    fun setImageQuality(option: ImageQualityOption) = _uiState.update { it.copy(imageQuality = option) }
    fun setJpgExtension(option: JpgExtensionOption) = _uiState.update { it.copy(jpgExtension = option) }
    fun setEnableOcr(enabled: Boolean) = _uiState.update { it.copy(enableOcr = enabled) }
    fun setPreserveVisualsInOffice(enabled: Boolean) = _uiState.update { it.copy(preserveVisualsInOffice = enabled) }
    fun setConvertOutputName(name: String) = _uiState.update { it.copy(convertOutputName = name) }

    fun startConversion() {
        val state = _uiState.value
        if (state.convertSources.isEmpty()) {
            _uiState.update { it.copy(snackbarMessage = "Lütfen önce dönüştürülecek dosyayı seçin.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(operationState = OperationUiState.Running(0.05f, "Hazırlanıyor...")) }
            runCatching {
                repository.runUniversalConversion(
                    sources = state.convertSources,
                    targetFormat = state.targetFormat,
                    pageSize = state.pageSize,
                    imageQuality = state.imageQuality,
                    jpgExtension = state.jpgExtension,
                    enableOcr = state.enableOcr,
                    preserveVisualsInOffice = state.preserveVisualsInOffice,
                    customOutputName = state.convertOutputName,
                    onProgress = { progress, msg ->
                        _uiState.update { it.copy(operationState = OperationUiState.Running(progress, msg)) }
                    }
                )
            }.onSuccess { result ->
                refreshConvertedFiles()
                val summary = if (result.items.size == 1) {
                    "${result.items.first().displayName} başarıyla oluşturuldu."
                } else {
                    "${result.items.size} dosya başarıyla oluşturuldu."
                }
                _uiState.update {
                    it.copy(
                        operationState = OperationUiState.Success(
                            items = result.items,
                            summary = summary,
                            ocrPageCount = result.ocrPageCount,
                            preservedImageCount = result.preservedImageCount
                        )
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        operationState = OperationUiState.Error(
                            err.localizedMessage ?: "Dönüştürme sırasında beklenmeyen bir hata oluştu."
                        )
                    )
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Merge Module Actions
    // -------------------------------------------------------------------------
    fun addMergePdfs(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            runCatching {
                val inspected = uris.map { repository.inspectUri(it, inspectPdfPages = true) }
                val newThumbs = mutableMapOf<String, Bitmap>()
                inspected.forEach { src ->
                    repository.loadFirstPageThumb(src.uri)?.let { bmp -> newThumbs[src.id] = bmp }
                }
                inspected to newThumbs
            }.onSuccess { (inspected, thumbs) ->
                _uiState.update {
                    it.copy(
                        mergeSources = it.mergeSources + inspected,
                        mergeThumbnails = it.mergeThumbnails + thumbs
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(snackbarMessage = err.localizedMessage ?: "PDF eklenemedi.") }
            }
        }
    }

    fun moveMergeItem(index: Int, delta: Int) {
        _uiState.update { state ->
            val list = state.mergeSources.toMutableList()
            val target = index + delta
            if (index !in list.indices || target !in list.indices) return@update state
            val item = list.removeAt(index)
            list.add(target, item)
            state.copy(mergeSources = list)
        }
    }

    fun removeMergeItem(id: String) {
        _uiState.update { state ->
            state.copy(
                mergeSources = state.mergeSources.filterNot { it.id == id },
                mergeThumbnails = state.mergeThumbnails - id
            )
        }
    }

    fun clearMergeList() {
        _uiState.update { it.copy(mergeSources = emptyList(), mergeThumbnails = emptyMap()) }
    }

    fun setMergeOutputName(name: String) = _uiState.update { it.copy(mergeOutputName = name) }

    fun startMerge() {
        val state = _uiState.value
        if (state.mergeSources.size < 2) {
            _uiState.update { it.copy(snackbarMessage = "Birleştirmek için en az 2 PDF dosyası ekleyin.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(operationState = OperationUiState.Running(0.05f, "PDF'ler birleştiriliyor...")) }
            runCatching {
                repository.mergePdfs(
                    sources = state.mergeSources,
                    outputName = state.mergeOutputName,
                    onProgress = { progress, msg ->
                        _uiState.update { it.copy(operationState = OperationUiState.Running(progress, msg)) }
                    }
                )
            }.onSuccess { mergedItem ->
                refreshConvertedFiles()
                _uiState.update {
                    it.copy(
                        operationState = OperationUiState.Success(
                            items = listOf(mergedItem),
                            summary = "${state.mergeSources.size} PDF tek dosyada birleştirildi."
                        )
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(operationState = OperationUiState.Error(err.localizedMessage ?: "Birleştirme başarısız oldu."))
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Split Module Actions
    // -------------------------------------------------------------------------
    fun selectSplitPdf(uri: Uri) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoadingSplitThumbs = true,
                    splitThumbnails = emptyList(),
                    selectedSplitPages = emptySet()
                )
            }
            runCatching {
                val inspected = repository.inspectUri(uri, inspectPdfPages = true)
                val thumbs = repository.loadPdfThumbnails(uri)
                inspected to thumbs
            }.onSuccess { (inspected, thumbs) ->
                val defaultName = inspected.displayName.substringBeforeLast('.')
                val defaultSelected = if (thumbs.isNotEmpty()) setOf(1) else emptySet()
                _uiState.update {
                    it.copy(
                        splitSource = inspected,
                        splitThumbnails = thumbs,
                        isLoadingSplitThumbs = false,
                        selectedSplitPages = defaultSelected,
                        splitOutputName = defaultName,
                        splitRangeInput = if ((inspected.pageCount ?: 1) > 1) "1-${minOf(2, inspected.pageCount ?: 1)}" else "1"
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingSplitThumbs = false,
                        snackbarMessage = err.localizedMessage ?: "PDF yüklenemedi."
                    )
                }
            }
        }
    }

    fun clearSplitSource() {
        _uiState.update {
            it.copy(
                splitSource = null,
                splitThumbnails = emptyList(),
                selectedSplitPages = emptySet(),
                splitRangeInput = "",
                splitOutputName = ""
            )
        }
    }

    fun setSplitMode(mode: SplitMode) = _uiState.update { it.copy(splitMode = mode) }
    fun setSplitRangeInput(input: String) = _uiState.update { it.copy(splitRangeInput = input) }
    fun setSplitChunkSize(size: Int) = _uiState.update { it.copy(splitChunkSize = size.coerceIn(1, 100)) }
    fun setSplitOutputName(name: String) = _uiState.update { it.copy(splitOutputName = name) }

    fun toggleSplitPage(pageNum1Based: Int) {
        _uiState.update { state ->
            val updated = state.selectedSplitPages.toMutableSet()
            if (!updated.add(pageNum1Based)) updated.remove(pageNum1Based)
            state.copy(selectedSplitPages = updated)
        }
    }

    fun selectAllSplitPages(selectAll: Boolean) {
        _uiState.update { state ->
            val total = state.splitSource?.pageCount ?: state.splitThumbnails.size
            val updated = if (selectAll && total > 0) (1..total).toSet() else emptySet()
            state.copy(selectedSplitPages = updated)
        }
    }

    fun startSplit() {
        val state = _uiState.value
        val src = state.splitSource ?: run {
            _uiState.update { it.copy(snackbarMessage = "Önce ayırmak istediğiniz PDF'yi seçin.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(operationState = OperationUiState.Running(0.05f, "PDF ayrılıyor...")) }
            runCatching {
                repository.splitPdf(
                    source = src,
                    mode = state.splitMode,
                    selectedPages = state.selectedSplitPages,
                    rangeText = state.splitRangeInput,
                    chunkSize = state.splitChunkSize,
                    outputName = state.splitOutputName,
                    onProgress = { progress, msg ->
                        _uiState.update { it.copy(operationState = OperationUiState.Running(progress, msg)) }
                    }
                )
            }.onSuccess { results ->
                refreshConvertedFiles()
                val summary = if (results.size == 1) {
                    "${results.first().displayName} oluşturuldu."
                } else {
                    "${results.size} çıktı dosyası oluşturuldu (toplu ZIP dahil)."
                }
                _uiState.update { it.copy(operationState = OperationUiState.Success(results, summary)) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(operationState = OperationUiState.Error(err.localizedMessage ?: "PDF ayırma başarısız oldu."))
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Files & Export Actions
    // -------------------------------------------------------------------------
    fun setFileFilter(category: FileCategory) = _uiState.update { it.copy(selectedFileFilter = category) }

    fun deleteFile(item: ConvertedFileItem) {
        viewModelScope.launch {
            repository.deleteConvertedFile(item)
            refreshConvertedFiles()
            _uiState.update { it.copy(snackbarMessage = "${item.displayName} silindi.") }
        }
    }

    fun prepareExport(item: ConvertedFileItem) = _uiState.update { it.copy(pendingExportItem = item) }

    fun completeExportToUri(destUri: Uri?) {
        val item = _uiState.value.pendingExportItem
        _uiState.update { it.copy(pendingExportItem = null) }
        if (item == null || destUri == null) return

        viewModelScope.launch {
            runCatching {
                repository.exportToDestinationUri(item.file, destUri)
            }.onSuccess {
                _uiState.update { it.copy(snackbarMessage = "${item.displayName} cihaza kaydedildi.") }
            }.onFailure { err ->
                _uiState.update { it.copy(snackbarMessage = err.localizedMessage ?: "Dosya kaydedilemedi.") }
            }
        }
    }

    fun dismissOperationDialog() = _uiState.update { it.copy(operationState = OperationUiState.Idle) }
    fun clearSnackbar() = _uiState.update { it.copy(snackbarMessage = null) }
    fun showMessage(msg: String) = _uiState.update { it.copy(snackbarMessage = msg) }
}
