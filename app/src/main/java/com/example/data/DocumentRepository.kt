package com.example.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.example.engine.OcrEngine
import com.example.engine.OfficeParser
import com.example.engine.OoxmlWriter
import com.example.engine.PdfGenerator
import com.example.engine.PdfOperationsEngine
import com.example.engine.PdfTextExtractor
import com.example.engine.VisualRegionExtractor
import com.example.model.ConvertedFileItem
import com.example.model.ExtractedPdfPage
import com.example.model.FileCategory
import com.example.model.ImageQualityOption
import com.example.model.JpgExtensionOption
import com.example.model.PageSizeOption
import com.example.model.SelectedSourceFile
import com.example.model.SourceKind
import com.example.model.SplitMode
import com.example.model.TargetFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID

data class ConversionExecutionResult(
    val items: List<ConvertedFileItem>,
    val ocrPageCount: Int = 0,
    val preservedImageCount: Int = 0
)

/**
 * Universal any-to-any document & image conversion repository with automatic on-device OCR
 * for scanned PDFs and photos. Zero broad storage permissions required (uses SAF + FileProvider).
 */
class DocumentRepository(private val context: Context) {

    private val convertedDir: File
        get() = File(context.filesDir, "converted").apply { if (!exists()) mkdirs() }

    private val tempDir: File
        get() = File(context.cacheDir, "work_tmp").apply { if (!exists()) mkdirs() }

    suspend fun inspectUri(uri: Uri, inspectPdfPages: Boolean = false): SelectedSourceFile = withContext(Dispatchers.IO) {
        var displayName = "belge"
        var sizeBytes = 0L

        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) displayName = cursor.getString(nameIdx) ?: displayName
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
            }
        }

        val mime = context.contentResolver.getType(uri).orEmpty().lowercase()
        var ext = displayName.substringAfterLast('.', "").lowercase()
        if (ext.isBlank() || ext == displayName.lowercase()) {
            ext = inferExtensionFromMime(mime)
            if (ext.isNotBlank()) displayName = "$displayName.$ext"
        }

        val pageCount = if (inspectPdfPages || ext == "pdf") {
            val tmp = copyUriToTemp(uri, "inspect.pdf")
            try {
                PdfOperationsEngine.getPdfPageCount(tmp)
            } catch (_: Exception) {
                null
            } finally {
                tmp.delete()
            }
        } else null

        SelectedSourceFile(
            id = UUID.randomUUID().toString(),
            uri = uri,
            displayName = displayName,
            extension = ext,
            sizeBytes = sizeBytes,
            pageCount = pageCount
        )
    }

    private fun inferExtensionFromMime(mime: String): String {
        return when {
            mime == "application/pdf" -> "pdf"
            mime.contains("wordprocessingml") -> "docx"
            mime == "application/msword" -> "doc"
            mime.contains("spreadsheetml") -> "xlsx"
            mime == "application/vnd.ms-excel" -> "xls"
            mime.contains("presentationml") -> "pptx"
            mime == "application/vnd.ms-powerpoint" -> "ppt"
            mime.contains("jpeg") -> "jpg"
            mime.contains("png") -> "png"
            mime.contains("webp") -> "webp"
            mime.contains("csv") -> "csv"
            mime.contains("plain") -> "txt"
            else -> ""
        }
    }

    suspend fun loadPdfThumbnails(uri: Uri): List<Bitmap> = withContext(Dispatchers.IO) {
        val tmp = copyUriToTemp(uri, "thumbs.pdf")
        try {
            PdfOperationsEngine.renderAllThumbnails(tmp, maxWidthPx = 220, maxPages = 60)
        } finally {
            tmp.delete()
        }
    }

    suspend fun loadFirstPageThumb(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        val tmp = copyUriToTemp(uri, "first_thumb.pdf")
        try {
            PdfOperationsEngine.renderFirstPageThumbnail(tmp, maxWidthPx = 140)
        } finally {
            tmp.delete()
        }
    }

    // =========================================================================
    // UNIVERSAL ANY-TO-ANY CONVERSION MATRIX
    // =========================================================================
    suspend fun runUniversalConversion(
        sources: List<SelectedSourceFile>,
        targetFormat: TargetFormat,
        pageSize: PageSizeOption,
        imageQuality: ImageQualityOption,
        jpgExtension: JpgExtensionOption,
        enableOcr: Boolean,
        preserveVisualsInOffice: Boolean,
        customOutputName: String,
        onProgress: (Float, String) -> Unit
    ): ConversionExecutionResult = withContext(Dispatchers.IO) {
        require(sources.isNotEmpty()) { "Lütfen önce en az bir dosya seçin." }
        val primary = sources.first()
        val baseName = customOutputName.trim().ifBlank {
            primary.displayName.substringBeforeLast('.').ifBlank { "belge" }
        }
        val allImages = sources.all { it.kind == SourceKind.IMAGE }
        var ocrPagesProcessed = 0
        var preservedImageCount = 0

        val producedFiles: List<File> = when {
            // -----------------------------------------------------------------
            // BRANCH A: SOURCE IS IMAGE(S) (JPG, JPEG, PNG, WebP, BMP)
            // -----------------------------------------------------------------
            allImages -> {
                when (targetFormat) {
                    TargetFormat.JPG, TargetFormat.PNG, TargetFormat.WEBP -> {
                        val ext = if (targetFormat == TargetFormat.JPG) jpgExtension.ext else targetFormat.extension
                        onProgress(0.15f, "Görseller ${ext.uppercase()} formatına dönüştürülüyor...")
                        val imgs = PdfOperationsEngine.convertImagesToFormat(
                            context = context,
                            imageUris = sources.map { it.uri },
                            baseName = baseName,
                            extension = ext,
                            quality = imageQuality,
                            outputDir = convertedDir,
                            onProgress = { p -> onProgress(0.15f + p * 0.75f, "Görsel işleniyor...") }
                        )
                        bundleIfMultiple(imgs, "${baseName}_gorseller")
                    }

                    TargetFormat.PDF -> {
                        val ocrMap = LinkedHashMap<Int, ExtractedPdfPage>()
                        if (enableOcr) {
                            sources.forEachIndexed { idx, src ->
                                onProgress(0.08f + (idx.toFloat() / sources.size) * 0.45f, "Görsel ${idx + 1}/${sources.size} OCR ile taranıyor...")
                                val bmp = PdfGenerator.loadOrientedBitmap(context, src.uri, maxDim = 2000)
                                if (bmp != null) {
                                    try {
                                        val recognized = OcrEngine.recognizePage(bmp, idx + 1)
                                        if (recognized.lines.isNotEmpty()) {
                                            ocrMap[idx] = recognized
                                            ocrPagesProcessed++
                                        }
                                    } finally {
                                        bmp.recycle()
                                    }
                                }
                            }
                        }
                        onProgress(0.58f, "Aranabilir PDF oluşturuluyor...")
                        val outFile = PdfOperationsEngine.uniqueFile(convertedDir, baseName, "pdf")
                        PdfGenerator.generateFromImages(
                            context = context,
                            imageUris = sources.map { it.uri },
                            pageSize = pageSize,
                            outputFile = outFile,
                            ocrPagesByIndex = ocrMap,
                            onProgress = { p -> onProgress(0.60f + p * 0.35f, "PDF yazılıyor...") }
                        )
                        listOf(outFile)
                    }

                    TargetFormat.DOCX, TargetFormat.XLSX, TargetFormat.PPTX, TargetFormat.TXT, TargetFormat.CSV -> {
                        val ocrPages = mutableListOf<ExtractedPdfPage>()
                        val pageImages = LinkedHashMap<Int, ByteArray>()
                        val needsVisualExtraction = targetFormat == TargetFormat.DOCX ||
                            targetFormat == TargetFormat.PPTX ||
                            targetFormat == TargetFormat.XLSX

                        sources.forEachIndexed { idx, src ->
                            onProgress(
                                0.08f + (idx.toFloat() / sources.size) * 0.62f,
                                "Taranmış görsel ${idx + 1}/${sources.size} metin ve görselleriyle analiz ediliyor..."
                            )
                            val bmp = PdfGenerator.loadOrientedBitmap(context, src.uri, maxDim = 2000)
                                ?: throw IllegalStateException("Görsel okunamadı: ${src.displayName}")
                            try {
                                val recognizedBase = if (enableOcr) {
                                    OcrEngine.recognizePage(bmp, idx + 1)
                                } else {
                                    ExtractedPdfPage(
                                        pageNumber = idx + 1,
                                        lines = emptyList(),
                                        isScannedOrEmpty = true,
                                        pageWidthPt = if (bmp.width > bmp.height) 842f else 595f,
                                        pageHeightPt = if (bmp.width > bmp.height) 595f else 842f
                                    )
                                }
                                if (recognizedBase.ocrApplied && recognizedBase.lines.isNotEmpty()) ocrPagesProcessed++

                                val extractedFigures = if (needsVisualExtraction) {
                                    VisualRegionExtractor.extractVisualRegions(bmp, recognizedBase.lines)
                                } else emptyList()
                                preservedImageCount += extractedFigures.size

                                val enrichedPage = recognizedBase.copy(images = extractedFigures)
                                ocrPages.add(enrichedPage)

                                if (preserveVisualsInOffice || (enrichedPage.lines.isEmpty() && extractedFigures.isEmpty())) {
                                    val baos = ByteArrayOutputStream()
                                    bmp.compress(Bitmap.CompressFormat.JPEG, 88, baos)
                                    pageImages[idx + 1] = baos.toByteArray()
                                }
                            } finally {
                                bmp.recycle()
                            }
                        }

                        onProgress(0.78f, "Düzenlenebilir ${targetFormat.badgeLabel} oluşturuluyor...")
                        listOf(writeStructuredTarget(baseName, targetFormat, ocrPages, pageImages, preserveVisualsInOffice))
                    }
                }
            }

            // -----------------------------------------------------------------
            // BRANCH B: SOURCE IS PDF (NORMAL OR SCANNED)
            // -----------------------------------------------------------------
            primary.kind == SourceKind.PDF -> {
                val tmpPdf = copyUriToTemp(primary.uri, "in_pdf.pdf")
                try {
                    when (targetFormat) {
                        TargetFormat.JPG, TargetFormat.PNG, TargetFormat.WEBP -> {
                            val ext = if (targetFormat == TargetFormat.JPG) jpgExtension.ext else targetFormat.extension
                            onProgress(0.10f, "PDF sayfaları ${ext.uppercase()} görseline dönüştürülüyor...")
                            val imgs = PdfOperationsEngine.convertPdfToImages(
                                pdfFile = tmpPdf,
                                baseName = baseName,
                                extension = ext,
                                quality = imageQuality,
                                outputDir = convertedDir,
                                onProgress = { p -> onProgress(0.10f + p * 0.80f, "Sayfa işleniyor...") }
                            )
                            bundleIfMultiple(imgs, "${baseName}_gorseller")
                        }

                        TargetFormat.PDF -> {
                            // Re-create clean/searchable PDF (runs OCR on scanned pages if requested!)
                            onProgress(0.15f, "PDF sayfaları işleniyor...")
                            val pageCount = PdfOperationsEngine.getPdfPageCount(tmpPdf)
                            val outFile = PdfOperationsEngine.uniqueFile(convertedDir, "${baseName}_ocr", "pdf")
                            val tempImgFiles = mutableListOf<File>()
                            val ocrMap = LinkedHashMap<Int, ExtractedPdfPage>()
                            try {
                                for (i in 0 until pageCount) {
                                    onProgress(0.15f + (i.toFloat() / pageCount) * 0.55f, "Sayfa ${i + 1}/$pageCount taranıyor (OCR)...")
                                    val bmp = PdfOperationsEngine.renderPageBitmap(tmpPdf, i, scale = 2.0f) ?: continue
                                    try {
                                        if (enableOcr) {
                                            val rec = OcrEngine.recognizePage(bmp, i + 1)
                                            if (rec.lines.isNotEmpty()) {
                                                ocrMap[i] = rec
                                                ocrPagesProcessed++
                                            }
                                        }
                                        val imgTmp = File(tempDir, "pdf_re_$i.jpg")
                                        FileOutputStream(imgTmp).use { fos -> bmp.compress(Bitmap.CompressFormat.JPEG, 92, fos) }
                                        tempImgFiles.add(imgTmp)
                                    } finally {
                                        bmp.recycle()
                                    }
                                }
                                PdfGenerator.generateFromImages(
                                    context = context,
                                    imageUris = tempImgFiles.map { Uri.fromFile(it) },
                                    pageSize = pageSize,
                                    outputFile = outFile,
                                    ocrPagesByIndex = ocrMap,
                                    onProgress = { p -> onProgress(0.70f + p * 0.25f, "Aranabilir PDF yazılıyor...") }
                                )
                            } finally {
                                tempImgFiles.forEach { it.delete() }
                            }
                            listOf(outFile)
                        }

                        TargetFormat.DOCX, TargetFormat.XLSX, TargetFormat.PPTX, TargetFormat.TXT, TargetFormat.CSV -> {
                            onProgress(0.10f, "PDF metin, yazı tipi ve görselleri analiz ediliyor...")
                            val pageCount = PdfOperationsEngine.getPdfPageCount(tmpPdf)
                            val extracted = PdfTextExtractor.extractPages(tmpPdf, pageCount).toMutableList()
                            val supportsVisuals = targetFormat == TargetFormat.DOCX ||
                                targetFormat == TargetFormat.PPTX ||
                                targetFormat == TargetFormat.XLSX

                            // Automatic OCR on scanned pages + visual figure extraction for pages with graphics/diagrams/photos
                            extracted.forEachIndexed { idx, page ->
                                val needsOcr = enableOcr && page.isScannedOrEmpty
                                val needsVisualCrop = supportsVisuals && page.images.isEmpty() && idx < 25
                                if (needsOcr || needsVisualCrop) {
                                    val statusText = if (needsOcr) {
                                        "Taranmış sayfa ${page.pageNumber}/$pageCount OCR ve görsel analizi yapılıyor..."
                                    } else {
                                        "Sayfa ${page.pageNumber}/$pageCount görselleri çıkarılıyor..."
                                    }
                                    onProgress(
                                        0.18f + (idx.toFloat() / extracted.size.coerceAtLeast(1)) * 0.50f,
                                        statusText
                                    )
                                    val renderScale = if (needsOcr) 2.1f else 1.5f
                                    val bmp = PdfOperationsEngine.renderPageBitmap(tmpPdf, idx, scale = renderScale)
                                    if (bmp != null) {
                                        try {
                                            var updatedPage = page
                                            if (needsOcr) {
                                                val ocrPage = OcrEngine.recognizePage(
                                                    bitmap = bmp,
                                                    pageNumber = page.pageNumber,
                                                    pageWidthPt = page.pageWidthPt,
                                                    pageHeightPt = page.pageHeightPt
                                                )
                                                if (ocrPage.lines.isNotEmpty()) {
                                                    updatedPage = ocrPage.copy(images = page.images)
                                                    ocrPagesProcessed++
                                                }
                                            }
                                            if (supportsVisuals && updatedPage.images.isEmpty()) {
                                                val croppedFigures = VisualRegionExtractor.extractVisualRegions(bmp, updatedPage.lines)
                                                if (croppedFigures.isNotEmpty()) {
                                                    updatedPage = updatedPage.copy(images = croppedFigures)
                                                }
                                            }
                                            extracted[idx] = updatedPage
                                        } finally {
                                            bmp.recycle()
                                        }
                                    }
                                }
                            }

                            preservedImageCount = extracted.sumOf { it.images.size }

                            val pagesNeedingFullPreview = extracted
                                .filter { preserveVisualsInOffice || (it.lines.isEmpty() && it.images.isEmpty()) }
                                .map { it.pageNumber }
                                .toSet()

                            val pageImages = if (pagesNeedingFullPreview.isNotEmpty() &&
                                (targetFormat == TargetFormat.DOCX || targetFormat == TargetFormat.PPTX)
                            ) {
                                onProgress(0.74f, "Sayfa önizlemeleri hazırlanıyor...")
                                PdfOperationsEngine.renderPagesAsJpegMap(tmpPdf, pagesNeedingFullPreview, scale = 1.6f)
                            } else emptyMap()

                            onProgress(0.84f, "Düzenlenebilir ${targetFormat.badgeLabel} oluşturuluyor...")
                            listOf(writeStructuredTarget(baseName, targetFormat, extracted, pageImages, preserveVisualsInOffice))
                        }
                    }
                } finally {
                    tmpPdf.delete()
                }
            }

            // -----------------------------------------------------------------
            // BRANCH C: SOURCE IS OFFICE / DATA (DOCX, DOC, XLSX, XLS, PPTX, PPT, ODT, RTF, CSV, TXT, HTML)
            // -----------------------------------------------------------------
            else -> {
                onProgress(0.15f, "Belge biçimi ve içeriği ayrıştırılıyor...")
                val parsedDoc = context.contentResolver.openInputStream(primary.uri)?.use { stream ->
                    OfficeParser.parse(stream, primary.displayName, primary.extension)
                } ?: throw IllegalStateException("Dosya açılamadı.")

                when (targetFormat) {
                    TargetFormat.PDF -> {
                        onProgress(0.45f, "Biçim korumalı PDF oluşturuluyor...")
                        val outFile = PdfOperationsEngine.uniqueFile(convertedDir, baseName, "pdf")
                        PdfGenerator.generateFromParsedDocument(
                            doc = parsedDoc,
                            pageSize = pageSize,
                            outputFile = outFile,
                            onProgress = { p -> onProgress(0.45f + p * 0.50f, "PDF sayfaları yazılıyor...") }
                        )
                        listOf(outFile)
                    }

                    TargetFormat.DOCX -> {
                        onProgress(0.65f, "Düzenlenebilir Word (.docx) oluşturuluyor...")
                        preservedImageCount = parsedDoc.sections.sumOf { sec ->
                            sec.blocks.count { it is com.example.model.DocumentBlock.ImageBlock }
                        }
                        val outFile = PdfOperationsEngine.uniqueFile(convertedDir, baseName, "docx")
                        OoxmlWriter.writeEditableDocxFromParsedDocument(parsedDoc, outFile)
                        listOf(outFile)
                    }

                    TargetFormat.XLSX, TargetFormat.PPTX, TargetFormat.TXT, TargetFormat.CSV -> {
                        onProgress(0.55f, "Düzenlenebilir ${targetFormat.badgeLabel} hazırlanıyor...")
                        val pages = OfficeParser.toExtractedPages(parsedDoc)
                        preservedImageCount = pages.sumOf { it.images.size }
                        listOf(writeStructuredTarget(baseName, targetFormat, pages, emptyMap(), false))
                    }

                    TargetFormat.JPG, TargetFormat.PNG, TargetFormat.WEBP -> {
                        // Office -> crisp styled temp PDF -> High-Res Images!
                        val tmpPdf = File(tempDir, "${System.nanoTime()}_office_render.pdf")
                        try {
                            onProgress(0.35f, "Belge görsel katmana işleniyor...")
                            PdfGenerator.generateFromParsedDocument(parsedDoc, pageSize, tmpPdf)
                            val ext = if (targetFormat == TargetFormat.JPG) jpgExtension.ext else targetFormat.extension
                            onProgress(0.60f, "${ext.uppercase()} görselleri üretiliyor...")
                            val imgs = PdfOperationsEngine.convertPdfToImages(
                                pdfFile = tmpPdf,
                                baseName = baseName,
                                extension = ext,
                                quality = imageQuality,
                                outputDir = convertedDir,
                                onProgress = { p -> onProgress(0.60f + p * 0.35f, "Sayfa işleniyor...") }
                            )
                            bundleIfMultiple(imgs, "${baseName}_gorseller")
                        } finally {
                            tmpPdf.delete()
                        }
                    }
                }
            }
        }

        onProgress(1f, "Tamamlandı")
        ConversionExecutionResult(
            items = producedFiles.map { toConvertedItem(it) },
            ocrPageCount = ocrPagesProcessed,
            preservedImageCount = preservedImageCount
        )
    }

    private fun writeStructuredTarget(
        baseName: String,
        targetFormat: TargetFormat,
        pages: List<ExtractedPdfPage>,
        pageImages: Map<Int, ByteArray>,
        preserveVisuals: Boolean
    ): File {
        val outFile = PdfOperationsEngine.uniqueFile(convertedDir, baseName, targetFormat.extension)
        when (targetFormat) {
            TargetFormat.DOCX -> OoxmlWriter.writeEditableDocx(baseName, pages, pageImages, preserveVisuals, outFile)
            TargetFormat.XLSX -> OoxmlWriter.writeEditableXlsx(baseName, pages, outFile)
            TargetFormat.PPTX -> OoxmlWriter.writeEditablePptx(baseName, pages, pageImages, preserveVisuals, outFile)
            TargetFormat.TXT -> OoxmlWriter.writePlainText(pages, outFile)
            TargetFormat.CSV -> OoxmlWriter.writeCsv(pages, outFile)
            else -> throw IllegalArgumentException("Desteklenmeyen hedef format: $targetFormat")
        }
        return outFile
    }

    private fun bundleIfMultiple(files: List<File>, zipBaseName: String): List<File> {
        return if (files.size > 1) {
            val zipFile = PdfOperationsEngine.uniqueFile(convertedDir, zipBaseName, "zip")
            PdfOperationsEngine.zipFiles(files, zipFile)
            listOf(zipFile) + files
        } else {
            files
        }
    }

    suspend fun mergePdfs(
        sources: List<SelectedSourceFile>,
        outputName: String,
        onProgress: (Float, String) -> Unit
    ): ConvertedFileItem = withContext(Dispatchers.IO) {
        require(sources.size >= 2) { "Birleştirme için en az 2 PDF seçin." }
        val tmpFiles = mutableListOf<File>()
        try {
            onProgress(0.10f, "PDF dosyaları hazırlanıyor...")
            sources.forEachIndexed { idx, src ->
                tmpFiles.add(copyUriToTemp(src.uri, "merge_$idx.pdf"))
            }
            val safeName = outputName.trim().ifBlank { "birlesik_belge" }
            val outFile = PdfOperationsEngine.uniqueFile(convertedDir, safeName, "pdf")
            PdfOperationsEngine.mergePdfs(
                sourcePdfFiles = tmpFiles,
                outputFile = outFile,
                onProgress = { p -> onProgress(0.15f + p * 0.85f, "Sayfalar birleştiriliyor...") }
            )
            toConvertedItem(outFile)
        } finally {
            tmpFiles.forEach { it.delete() }
        }
    }

    suspend fun splitPdf(
        source: SelectedSourceFile,
        mode: SplitMode,
        selectedPages: Set<Int>,
        rangeText: String,
        chunkSize: Int,
        outputName: String,
        onProgress: (Float, String) -> Unit
    ): List<ConvertedFileItem> = withContext(Dispatchers.IO) {
        val tmpPdf = copyUriToTemp(source.uri, "split_src.pdf")
        try {
            val totalPages = PdfOperationsEngine.getPdfPageCount(tmpPdf)
            val baseName = outputName.trim().ifBlank {
                source.displayName.substringBeforeLast('.').ifBlank { "ayrilmis_belge" }
            }

            val produced: List<File> = when (mode) {
                SplitMode.SELECTED_PAGES -> {
                    val pages = selectedPages.sorted()
                    require(pages.isNotEmpty()) { "Lütfen en az bir sayfa seçin." }
                    val outFile = PdfOperationsEngine.uniqueFile(convertedDir, "${baseName}_secili", "pdf")
                    PdfOperationsEngine.extractPagesToPdf(tmpPdf, pages, outFile) { p -> onProgress(p, "Seçili sayfalar ayrılıyor...") }
                    listOf(outFile)
                }

                SplitMode.PAGE_RANGE -> {
                    val pages = PdfOperationsEngine.parsePageRanges(rangeText, totalPages)
                    require(pages.isNotEmpty()) { "Geçerli bir sayfa aralığı girin (Örn: 1-3, 5)." }
                    val outFile = PdfOperationsEngine.uniqueFile(convertedDir, "${baseName}_aralik", "pdf")
                    PdfOperationsEngine.extractPagesToPdf(tmpPdf, pages, outFile) { p -> onProgress(p, "Belirtilen sayfalar çıkarılıyor...") }
                    listOf(outFile)
                }

                SplitMode.EVERY_PAGE -> {
                    val files = PdfOperationsEngine.splitIntoChunks(tmpPdf, baseName, 1, convertedDir) { p ->
                        onProgress(p * 0.9f, "Her sayfa ayrı PDF yapılıyor...")
                    }
                    bundleIfMultiple(files, "${baseName}_tum_sayfalar")
                }

                SplitMode.FIXED_CHUNK -> {
                    val step = chunkSize.coerceIn(1, totalPages.coerceAtLeast(1))
                    val files = PdfOperationsEngine.splitIntoChunks(tmpPdf, baseName, step, convertedDir) { p ->
                        onProgress(p * 0.9f, "Eşit parçalara bölünüyor...")
                    }
                    bundleIfMultiple(files, "${baseName}_parcalar")
                }
            }

            onProgress(1f, "Tamamlandı")
            produced.map { toConvertedItem(it) }
        } finally {
            tmpPdf.delete()
        }
    }

    suspend fun listConvertedFiles(): List<ConvertedFileItem> = withContext(Dispatchers.IO) {
        convertedDir.listFiles()
            ?.filter { it.isFile && it.length() > 0 }
            ?.sortedByDescending { it.lastModified() }
            ?.map { toConvertedItem(it) }
            ?: emptyList()
    }

    suspend fun deleteConvertedFile(item: ConvertedFileItem) = withContext(Dispatchers.IO) {
        if (item.file.exists()) item.file.delete()
    }

    suspend fun exportToDestinationUri(sourceFile: File, destUri: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(destUri)?.use { out ->
            FileInputStream(sourceFile).use { input -> input.copyTo(out) }
        } ?: throw IllegalStateException("Hedef konuma yazılamadı.")
    }

    fun getFileProviderUri(file: File): Uri {
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    private fun copyUriToTemp(uri: Uri, name: String): File {
        val dest = File(tempDir, "${System.nanoTime()}_$name")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { output -> input.copyTo(output) }
        } ?: throw IllegalStateException("Seçilen dosya okunamadı.")
        return dest
    }

    private fun toConvertedItem(file: File): ConvertedFileItem {
        val ext = file.extension.lowercase()
        val (mime, category) = when (ext) {
            "pdf" -> "application/pdf" to FileCategory.PDF
            "docx", "doc" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to FileCategory.WORD
            "xlsx", "xls" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to FileCategory.EXCEL
            "pptx", "ppt" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation" to FileCategory.POWERPOINT
            "jpg", "jpeg" -> "image/jpeg" to FileCategory.IMAGE
            "png" -> "image/png" to FileCategory.IMAGE
            "webp" -> "image/webp" to FileCategory.IMAGE
            "txt" -> "text/plain" to FileCategory.TEXT
            "csv" -> "text/csv" to FileCategory.TEXT
            "zip" -> "application/zip" to FileCategory.ARCHIVE
            else -> "application/octet-stream" to FileCategory.ALL
        }
        return ConvertedFileItem(
            id = file.absolutePath,
            file = file,
            displayName = file.name,
            extension = ext,
            mimeType = mime,
            sizeBytes = file.length(),
            createdAtMillis = file.lastModified(),
            category = category
        )
    }
}
