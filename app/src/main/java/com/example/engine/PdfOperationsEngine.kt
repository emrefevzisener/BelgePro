package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import com.example.model.ImageQualityOption
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Native Android PDFium-backed (PdfRenderer) + PdfDocument operations engine:
 * - Page counting, thumbnails, and single-page high-DPI rendering for OCR
 * - PDF -> JPG / JPEG / PNG / WebP high-resolution rendering
 * - Direct Image -> JPG / JPEG / PNG / WebP conversion
 * - PDF Merge & PDF Split (selected pages, ranges, every page, fixed chunks)
 * - Pure-Kotlin ZIP archiver
 */
object PdfOperationsEngine {

    fun getPdfPageCount(pdfFile: File): Int {
        return ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer -> renderer.pageCount }
        }
    }

    fun renderPageBitmap(pdfFile: File, pageIndex0Based: Int, scale: Float = 2.0f): Bitmap? {
        return runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (pageIndex0Based !in 0 until renderer.pageCount) return null
                    renderer.openPage(pageIndex0Based).use { page ->
                        val w = (page.width * scale).toInt().coerceIn(300, 2400)
                        val h = (page.height * scale).toInt().coerceIn(300, 3400)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        bmp
                    }
                }
            }
        }.getOrNull()
    }

    fun renderAllThumbnails(pdfFile: File, maxWidthPx: Int = 240, maxPages: Int = 60): List<Bitmap> {
        val thumbs = mutableListOf<Bitmap>()
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val count = renderer.pageCount.coerceAtMost(maxPages)
                for (i in 0 until count) {
                    renderer.openPage(i).use { page ->
                        val scale = maxWidthPx.toFloat() / page.width.coerceAtLeast(1)
                        val w = (page.width * scale).toInt().coerceAtLeast(60)
                        val h = (page.height * scale).toInt().coerceAtLeast(80)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        thumbs.add(bmp)
                    }
                }
            }
        }
        return thumbs
    }

    fun renderFirstPageThumbnail(pdfFile: File, maxWidthPx: Int = 180): Bitmap? {
        return runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) return null
                    renderer.openPage(0).use { page ->
                        val scale = maxWidthPx.toFloat() / page.width.coerceAtLeast(1)
                        val w = (page.width * scale).toInt().coerceAtLeast(60)
                        val h = (page.height * scale).toInt().coerceAtLeast(80)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        }.getOrNull()
    }

    fun renderPagesAsJpegMap(
        pdfFile: File,
        pageNumbers1Based: Set<Int>,
        scale: Float = 1.6f,
        jpegQuality: Int = 85
    ): Map<Int, ByteArray> {
        val result = LinkedHashMap<Int, ByteArray>()
        if (pageNumbers1Based.isEmpty()) return result

        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                for (pageNum in pageNumbers1Based.sorted()) {
                    val idx = pageNum - 1
                    if (idx !in 0 until renderer.pageCount) continue
                    renderer.openPage(idx).use { page ->
                        val w = (page.width * scale).toInt().coerceIn(200, 1800)
                        val h = (page.height * scale).toInt().coerceIn(200, 2400)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        val baos = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality, baos)
                        bmp.recycle()
                        result[pageNum] = baos.toByteArray()
                    }
                }
            }
        }
        return result
    }

    // -------------------------------------------------------------------------
    // PDF -> Images (JPG / JPEG / PNG / WebP)
    // -------------------------------------------------------------------------
    fun convertPdfToImages(
        pdfFile: File,
        baseName: String,
        extension: String,
        quality: ImageQualityOption,
        outputDir: File,
        onProgress: (Float) -> Unit = {}
    ): List<File> {
        val ext = extension.lowercase().trimStart('.')
        val format = compressFormatForExtension(ext)
        val createdFiles = mutableListOf<File>()

        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val count = renderer.pageCount
                require(count > 0) { "PDF dosyası boş görünüyor." }

                for (i in 0 until count) {
                    renderer.openPage(i).use { page ->
                        val w = (page.width * quality.renderScale).toInt().coerceIn(200, 2600)
                        val h = (page.height * quality.renderScale).toInt().coerceIn(200, 3600)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)

                        val suffix = if (count > 1) "_sayfa_${i + 1}" else ""
                        val outFile = uniqueFile(outputDir, "${baseName}${suffix}", ext)
                        FileOutputStream(outFile).use { fos ->
                            bmp.compress(format, quality.jpegQuality, fos)
                        }
                        bmp.recycle()
                        createdFiles.add(outFile)
                    }
                    onProgress((i + 1).toFloat() / count)
                }
            }
        }
        return createdFiles
    }

    // -------------------------------------------------------------------------
    // Direct Image <-> Image Conversion (JPG, JPEG, PNG, WebP)
    // -------------------------------------------------------------------------
    fun convertImagesToFormat(
        context: Context,
        imageUris: List<Uri>,
        baseName: String,
        extension: String,
        quality: ImageQualityOption,
        outputDir: File,
        onProgress: (Float) -> Unit = {}
    ): List<File> {
        val ext = extension.lowercase().trimStart('.')
        val format = compressFormatForExtension(ext)
        val maxDim = when (quality) {
            ImageQualityOption.STANDARD -> 1600
            ImageQualityOption.HIGH -> 2400
            ImageQualityOption.PRINT -> 3600
        }
        val createdFiles = mutableListOf<File>()
        imageUris.forEachIndexed { idx, uri ->
            val bmp = PdfGenerator.loadOrientedBitmap(context, uri, maxDim = maxDim)
                ?: throw IllegalStateException("Görsel okunamadı.")
            val suffix = if (imageUris.size > 1) "_${idx + 1}" else ""
            val outFile = uniqueFile(outputDir, "${baseName}${suffix}", ext)
            FileOutputStream(outFile).use { fos ->
                bmp.compress(format, quality.jpegQuality, fos)
            }
            bmp.recycle()
            createdFiles.add(outFile)
            onProgress((idx + 1).toFloat() / imageUris.size)
        }
        return createdFiles
    }

    @Suppress("DEPRECATION")
    private fun compressFormatForExtension(ext: String): Bitmap.CompressFormat {
        return when (ext) {
            "png" -> Bitmap.CompressFormat.PNG
            "webp" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                Bitmap.CompressFormat.WEBP
            }
            else -> Bitmap.CompressFormat.JPEG
        }
    }

    // -------------------------------------------------------------------------
    // PDF Merge
    // -------------------------------------------------------------------------
    fun mergePdfs(
        sourcePdfFiles: List<File>,
        outputFile: File,
        renderScale: Float = 2.2f,
        onProgress: (Float) -> Unit = {}
    ) {
        require(sourcePdfFiles.size >= 2) { "Birleştirme için en az 2 PDF dosyası gereklidir." }

        val totalPages = sourcePdfFiles.sumOf { getPdfPageCount(it) }.coerceAtLeast(1)
        var processedPages = 0
        val outPdf = PdfDocument()
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        try {
            for (srcFile in sourcePdfFiles) {
                ParcelFileDescriptor.open(srcFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        for (i in 0 until renderer.pageCount) {
                            renderer.openPage(i).use { srcPage ->
                                val ptW = srcPage.width.coerceAtLeast(72)
                                val ptH = srcPage.height.coerceAtLeast(72)
                                val bmpW = (ptW * renderScale).toInt().coerceIn(200, 2400)
                                val bmpH = (ptH * renderScale).toInt().coerceIn(200, 3200)

                                val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                                bmp.eraseColor(Color.WHITE)
                                srcPage.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)

                                processedPages++
                                val pageInfo = PdfDocument.PageInfo.Builder(ptW, ptH, processedPages).create()
                                val outPage = outPdf.startPage(pageInfo)
                                val canvas: Canvas = outPage.canvas
                                canvas.drawColor(Color.WHITE)
                                canvas.drawBitmap(bmp, null, RectF(0f, 0f, ptW.toFloat(), ptH.toFloat()), drawPaint)
                                outPdf.finishPage(outPage)
                                bmp.recycle()

                                onProgress(processedPages.toFloat() / totalPages)
                            }
                        }
                    }
                }
            }

            FileOutputStream(outputFile).use { fos -> outPdf.writeTo(fos) }
        } finally {
            outPdf.close()
        }
    }

    // -------------------------------------------------------------------------
    // PDF Split
    // -------------------------------------------------------------------------
    fun parsePageRanges(rangeSpec: String, totalPages: Int): List<Int> {
        if (totalPages <= 0) return emptyList()
        val result = LinkedHashSet<Int>()
        val tokens = rangeSpec.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        for (token in tokens) {
            if (token.contains('-')) {
                val parts = token.split('-')
                if (parts.size == 2) {
                    val start = parts[0].trim().toIntOrNull()
                    val end = parts[1].trim().toIntOrNull()
                    if (start != null && end != null) {
                        val lo = minOf(start, end).coerceIn(1, totalPages)
                        val hi = maxOf(start, end).coerceIn(1, totalPages)
                        for (p in lo..hi) result.add(p)
                    }
                }
            } else {
                val single = token.toIntOrNull()
                if (single != null && single in 1..totalPages) result.add(single)
            }
        }
        return result.sorted()
    }

    fun extractPagesToPdf(
        sourcePdf: File,
        pages1Based: List<Int>,
        outputFile: File,
        renderScale: Float = 2.2f,
        onProgress: (Float) -> Unit = {}
    ) {
        require(pages1Based.isNotEmpty()) { "Ayırmak için en az bir geçerli sayfa seçin." }

        val outPdf = PdfDocument()
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        try {
            ParcelFileDescriptor.open(sourcePdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val validPages = pages1Based.filter { it in 1..renderer.pageCount }
                    require(validPages.isNotEmpty()) { "Seçilen sayfa aralığı belge sınırları dışında." }

                    validPages.forEachIndexed { outIdx, pageNum ->
                        renderer.openPage(pageNum - 1).use { srcPage ->
                            val ptW = srcPage.width.coerceAtLeast(72)
                            val ptH = srcPage.height.coerceAtLeast(72)
                            val bmpW = (ptW * renderScale).toInt().coerceIn(200, 2400)
                            val bmpH = (ptH * renderScale).toInt().coerceIn(200, 3200)

                            val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(Color.WHITE)
                            srcPage.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)

                            val pageInfo = PdfDocument.PageInfo.Builder(ptW, ptH, outIdx + 1).create()
                            val outPage = outPdf.startPage(pageInfo)
                            outPage.canvas.drawColor(Color.WHITE)
                            outPage.canvas.drawBitmap(bmp, null, RectF(0f, 0f, ptW.toFloat(), ptH.toFloat()), drawPaint)
                            outPdf.finishPage(outPage)
                            bmp.recycle()
                        }
                        onProgress((outIdx + 1).toFloat() / validPages.size)
                    }
                }
            }

            FileOutputStream(outputFile).use { fos -> outPdf.writeTo(fos) }
        } finally {
            outPdf.close()
        }
    }

    fun splitIntoChunks(
        sourcePdf: File,
        baseName: String,
        chunkSize: Int,
        outputDir: File,
        onProgress: (Float) -> Unit = {}
    ): List<File> {
        val totalPages = getPdfPageCount(sourcePdf)
        require(totalPages > 0) { "PDF dosyası boş." }
        val step = chunkSize.coerceAtLeast(1)
        val chunks = (1..totalPages).chunked(step)
        val createdFiles = mutableListOf<File>()

        chunks.forEachIndexed { idx, pageGroup ->
            val label = if (pageGroup.size == 1) {
                "${baseName}_sayfa_${pageGroup.first()}"
            } else {
                "${baseName}_bolum_${idx + 1}_s${pageGroup.first()}-${pageGroup.last()}"
            }
            val outFile = uniqueFile(outputDir, label, "pdf")
            extractPagesToPdf(
                sourcePdf = sourcePdf,
                pages1Based = pageGroup,
                outputFile = outFile,
                onProgress = { sub -> onProgress((idx + sub) / chunks.size) }
            )
            createdFiles.add(outFile)
        }
        return createdFiles
    }

    fun zipFiles(files: List<File>, outputZip: File): File {
        ZipOutputStream(FileOutputStream(outputZip)).use { zos ->
            val buf = ByteArray(8192)
            for (file in files) {
                zos.putNextEntry(ZipEntry(file.name))
                FileInputStream(file).use { fis ->
                    var read = fis.read(buf)
                    while (read != -1) {
                        zos.write(buf, 0, read)
                        read = fis.read(buf)
                    }
                }
                zos.closeEntry()
            }
        }
        return outputZip
    }

    fun uniqueFile(dir: File, rawBaseName: String, extension: String): File {
        if (!dir.exists()) dir.mkdirs()
        val safeBase = rawBaseName
            .replace(Regex("[^a-zA-Z0-9çÇğĞıİöÖşŞüÜ._\\- ]"), "_")
            .trim()
            .ifBlank { "belge" }
            .take(64)
        val cleanExt = extension.lowercase().trimStart('.')
        var candidate = File(dir, "$safeBase.$cleanExt")
        var counter = 2
        while (candidate.exists()) {
            candidate = File(dir, "${safeBase}_$counter.$cleanExt")
            counter++
        }
        return candidate
    }
}
