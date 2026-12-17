package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import com.example.model.DocumentBlock
import com.example.model.ExtractedPdfPage
import com.example.model.PageSizeOption
import com.example.model.ParsedDocument
import com.example.model.TextAlignment
import com.example.model.TextSpan
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min

/**
 * Pure Android/Kotlin PDF renderer with exact run-level formatting preservation
 * (bold, italic, underline, colors, alignment, indentation) and Searchable OCR PDF support.
 */
object PdfGenerator {

    fun generateFromParsedDocument(
        doc: ParsedDocument,
        pageSize: PageSizeOption,
        outputFile: File,
        onProgress: (Float) -> Unit = {}
    ) {
        val pdf = PdfDocument()
        try {
            val baseW = if (pageSize == PageSizeOption.ORIGINAL) PageSizeOption.A4.widthPt else pageSize.widthPt
            val baseH = if (pageSize == PageSizeOption.ORIGINAL) PageSizeOption.A4.heightPt else pageSize.heightPt
            val margin = 44f
            val footerHeight = 24f

            val h1Paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#181A1F")
                textSize = 18f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val h2Paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#235AD1")
                textSize = 14.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val h3Paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#374151")
                textSize = 12.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1F2937")
                textSize = 11f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val tableHeaderPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#181A1F")
                textSize = 9.5f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val tableCellPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1F2937")
                textSize = 9f
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            }
            val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#6B7280")
                textSize = 8.5f
            }
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#D1D5DB")
                strokeWidth = 0.8f
                style = Paint.Style.STROKE
            }
            val headerBgPaint = Paint().apply {
                color = Color.parseColor("#EAEFF5")
                style = Paint.Style.FILL
            }
            val zebraBgPaint = Paint().apply {
                color = Color.parseColor("#F9FAFB")
                style = Paint.Style.FILL
            }
            val accentLinePaint = Paint().apply {
                color = Color.parseColor("#D94330")
                strokeWidth = 1.5f
            }

            var pageNum = 0
            val totalSections = doc.sections.size.coerceAtLeast(1)

            doc.sections.forEachIndexed { secIdx, section ->
                val pageW = if (section.isLandscapeSlide) maxOf(baseW, baseH) else minOf(baseW, baseH)
                val pageH = if (section.isLandscapeSlide) minOf(baseW, baseH) else maxOf(baseW, baseH)
                val contentW = (pageW - margin * 2).toInt().coerceAtLeast(100)
                val maxY = pageH - margin - footerHeight

                var currentPage: PdfDocument.Page? = null
                var canvas: Canvas? = null
                var cursorY = margin

                fun startNewPage() {
                    currentPage?.let { finished ->
                        canvas?.drawText(
                            "${doc.title}  •  Sayfa $pageNum",
                            margin,
                            pageH - 18f,
                            footerPaint
                        )
                        pdf.finishPage(finished)
                    }
                    pageNum++
                    val info = PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create()
                    currentPage = pdf.startPage(info)
                    canvas = currentPage!!.canvas
                    canvas!!.drawColor(Color.WHITE)
                    cursorY = margin
                }

                startNewPage()

                for (block in section.blocks) {
                    when (block) {
                        is DocumentBlock.Heading -> {
                            val paint = TextPaint(
                                when (block.level) {
                                    1 -> h1Paint
                                    2 -> h2Paint
                                    else -> h3Paint
                                }
                            ).apply {
                                typeface = Typeface.create(resolveBaseTypeface(block.fontFamily), Typeface.BOLD)
                            }
                            block.colorHex?.let { hex ->
                                runCatching { paint.color = Color.parseColor("#$hex") }
                            }
                            val textSeq = buildStyledCharSequence(block.text, block.spans)
                            val layout = buildStaticLayout(textSeq, paint, contentW, toLayoutAlignment(block.alignment))
                            if (cursorY + layout.height + 14f > maxY) startNewPage()
                            canvas!!.save()
                            canvas!!.translate(margin, cursorY)
                            layout.draw(canvas!!)
                            canvas!!.restore()
                            cursorY += layout.height + 4f
                            if (block.level == 1 && block.alignment == TextAlignment.LEFT) {
                                canvas!!.drawLine(margin, cursorY, margin + 72f, cursorY, accentLinePaint)
                                cursorY += 10f
                            } else {
                                cursorY += 6f
                            }
                        }

                        is DocumentBlock.Paragraph -> {
                            val paint = TextPaint(bodyPaint).apply {
                                textSize = block.fontSizePt.coerceIn(7.5f, 36f)
                                val style = when {
                                    block.isBold && block.isItalic -> Typeface.BOLD_ITALIC
                                    block.isBold -> Typeface.BOLD
                                    block.isItalic -> Typeface.ITALIC
                                    else -> Typeface.NORMAL
                                }
                                typeface = Typeface.create(resolveBaseTypeface(block.fontFamily), style)
                                isUnderlineText = block.isUnderline
                                block.colorHex?.let { hex ->
                                    runCatching { color = Color.parseColor("#$hex") }
                                }
                            }
                            val indent = block.leftIndentPt.coerceIn(0f, contentW * 0.4f)
                            val textSeq = buildStyledCharSequence(block.text, block.spans)
                            val layout = buildStaticLayout(
                                textSeq,
                                paint,
                                (contentW - indent.toInt()).coerceAtLeast(80),
                                toLayoutAlignment(block.alignment)
                            )
                            cursorY += block.spaceBeforePt.coerceIn(0f, 24f)
                            if (cursorY + layout.height > maxY && cursorY > margin + 20f) startNewPage()
                            canvas!!.save()
                            canvas!!.translate(margin + indent, cursorY)
                            layout.draw(canvas!!)
                            canvas!!.restore()
                            cursorY += layout.height + 7f
                        }

                        is DocumentBlock.BulletItem -> {
                            val indent = 14f + block.level * 12f
                            val textSeq = SpannableStringBuilder("•  ").append(buildStyledCharSequence(block.text, block.spans))
                            val layout = buildStaticLayout(textSeq, bodyPaint, (contentW - indent.toInt()).coerceAtLeast(80), Layout.Alignment.ALIGN_NORMAL)
                            if (cursorY + layout.height > maxY && cursorY > margin + 20f) startNewPage()
                            canvas!!.save()
                            canvas!!.translate(margin + indent, cursorY)
                            layout.draw(canvas!!)
                            canvas!!.restore()
                            cursorY += layout.height + 5f
                        }

                        is DocumentBlock.TableBlock -> {
                            val colCount = (block.rows.maxOfOrNull { it.size } ?: 1).coerceIn(1, 14)
                            val colWidth = contentW.toFloat() / colCount
                            val cellPad = 5f

                            block.rows.forEachIndexed { rowIdx, row ->
                                val isHeader = rowIdx == 0 && block.hasHeaderRow
                                val paint = if (isHeader) tableHeaderPaint else tableCellPaint
                                val cellLayouts = (0 until colCount).map { col ->
                                    val cellText = row.getOrNull(col) ?: ""
                                    buildStaticLayout(
                                        cellText,
                                        paint,
                                        (colWidth - cellPad * 2).toInt().coerceAtLeast(24),
                                        Layout.Alignment.ALIGN_NORMAL
                                    )
                                }
                                val rowHeight = (cellLayouts.maxOfOrNull { it.height } ?: 14) + cellPad * 2
                                if (cursorY + rowHeight > maxY) startNewPage()

                                val rowRect = RectF(margin, cursorY, margin + contentW, cursorY + rowHeight)
                                if (isHeader) canvas!!.drawRect(rowRect, headerBgPaint)
                                else if (rowIdx % 2 == 1) canvas!!.drawRect(rowRect, zebraBgPaint)

                                for (col in 0 until colCount) {
                                    val cellLeft = margin + col * colWidth
                                    canvas!!.drawRect(RectF(cellLeft, cursorY, cellLeft + colWidth, cursorY + rowHeight), borderPaint)
                                    canvas!!.save()
                                    canvas!!.translate(cellLeft + cellPad, cursorY + cellPad)
                                    cellLayouts[col].draw(canvas!!)
                                    canvas!!.restore()
                                }
                                cursorY += rowHeight
                            }
                            cursorY += 12f
                        }

                        is DocumentBlock.ImageBlock -> {
                            val bmp = decodeSampledBitmap(block.bytes, 1400, 1400)
                            if (bmp != null) {
                                val maxImgW = contentW.toFloat()
                                val maxImgH = (maxY - margin) * 0.65f
                                val scale = min(maxImgW / bmp.width, maxImgH / bmp.height).coerceAtMost(1f)
                                val drawW = bmp.width * scale
                                val drawH = bmp.height * scale
                                if (cursorY + drawH > maxY && cursorY > margin + 20f) startNewPage()
                                val left = margin + (contentW - drawW) / 2f
                                canvas!!.drawBitmap(bmp, null, RectF(left, cursorY, left + drawW, cursorY + drawH), null)
                                bmp.recycle()
                                cursorY += drawH + 12f
                            }
                        }
                    }
                }

                currentPage?.let { finished ->
                    canvas?.drawText(
                        "${doc.title}  •  Sayfa $pageNum",
                        margin,
                        pageH - 18f,
                        footerPaint
                    )
                    pdf.finishPage(finished)
                }

                onProgress((secIdx + 1).toFloat() / totalSections)
            }

            FileOutputStream(outputFile).use { fos -> pdf.writeTo(fos) }
        } finally {
            pdf.close()
        }
    }

    /**
     * Converts images into a crisp PDF. When OCR pages are supplied, embeds an invisible
     * searchable/selectable text layer at exact pixel coordinates on top of every scanned image.
     */
    fun generateFromImages(
        context: Context,
        imageUris: List<Uri>,
        pageSize: PageSizeOption,
        outputFile: File,
        ocrPagesByIndex: Map<Int, ExtractedPdfPage> = emptyMap(),
        onProgress: (Float) -> Unit = {}
    ) {
        require(imageUris.isNotEmpty()) { "En az bir görsel seçilmelidir." }
        val pdf = PdfDocument()
        val hiddenOcrPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.TRANSPARENT
        }
        try {
            imageUris.forEachIndexed { idx, uri ->
                val bitmap = loadOrientedBitmap(context, uri, maxDim = 2200)
                    ?: throw IllegalStateException("Görsel okunamadı: ${uri.lastPathSegment}")

                val (pageW, pageH, margin) = when (pageSize) {
                    PageSizeOption.ORIGINAL -> {
                        val maxSide = 1200f
                        val scale = min(maxSide / bitmap.width, maxSide / bitmap.height).coerceAtMost(1f)
                        Triple(
                            (bitmap.width * scale).toInt().coerceAtLeast(72),
                            (bitmap.height * scale).toInt().coerceAtLeast(72),
                            0f
                        )
                    }
                    else -> Triple(pageSize.widthPt, pageSize.heightPt, 24f)
                }

                val pageInfo = PdfDocument.PageInfo.Builder(pageW, pageH, idx + 1).create()
                val page = pdf.startPage(pageInfo)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)

                val availW = pageW - margin * 2
                val availH = pageH - margin * 2
                val scale = min(availW / bitmap.width, availH / bitmap.height)
                val drawW = bitmap.width * scale
                val drawH = bitmap.height * scale
                val left = (pageW - drawW) / 2f
                val top = (pageH - drawH) / 2f

                val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(bitmap, null, RectF(left, top, left + drawW, top + drawH), drawPaint)

                // Overlay invisible searchable OCR text aligned with the image coordinates
                ocrPagesByIndex[idx]?.lines?.forEach { line ->
                    hiddenOcrPaint.textSize = (line.heightNorm * drawH * 0.85f).coerceIn(6f, 36f)
                    val x = left + line.leftNorm * drawW
                    val y = top + (line.topNorm + line.heightNorm * 0.85f) * drawH
                    canvas.drawText(line.text, x, y, hiddenOcrPaint)
                }

                bitmap.recycle()
                pdf.finishPage(page)
                onProgress((idx + 1).toFloat() / imageUris.size)
            }

            FileOutputStream(outputFile).use { fos -> pdf.writeTo(fos) }
        } finally {
            pdf.close()
        }
    }

    fun loadOrientedBitmap(context: Context, uri: Uri, maxDim: Int = 2200): Bitmap? {
        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        }
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return null

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, maxDim, maxDim)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val rawBitmap = context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return rawBitmap
        }
        val rotated = Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
        if (rotated !== rawBitmap) rawBitmap.recycle()
        return rotated
    }

    private fun buildStyledCharSequence(fallbackText: String, spans: List<TextSpan>): CharSequence {
        if (spans.isEmpty()) return fallbackText
        val ssb = SpannableStringBuilder()
        for (span in spans) {
            val start = ssb.length
            ssb.append(span.text)
            val end = ssb.length
            if (end <= start) continue
            val style = when {
                span.isBold && span.isItalic -> Typeface.BOLD_ITALIC
                span.isBold -> Typeface.BOLD
                span.isItalic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            if (style != Typeface.NORMAL) {
                ssb.setSpan(StyleSpan(style), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (span.isUnderline) {
                ssb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            span.fontSizePt?.let { pt ->
                ssb.setSpan(AbsoluteSizeSpan(pt.toInt().coerceIn(7, 42), false), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            span.colorHex?.let { hex ->
                runCatching {
                    ssb.setSpan(ForegroundColorSpan(Color.parseColor("#$hex")), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        return if (ssb.isBlank()) fallbackText else ssb
    }

    private fun resolveBaseTypeface(fontFamily: String?): Typeface {
        val lower = fontFamily?.lowercase().orEmpty()
        return when {
            lower.contains("times") || lower.contains("georgia") || lower.contains("cambria") || lower.contains("garamond") || (lower.contains("serif") && !lower.contains("sans")) ->
                Typeface.SERIF
            lower.contains("courier") || lower.contains("consolas") || lower.contains("mono") ->
                Typeface.MONOSPACE
            else -> Typeface.SANS_SERIF
        }
    }

    private fun toLayoutAlignment(alignment: TextAlignment): Layout.Alignment {
        return when (alignment) {
            TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            TextAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
    }

    private fun buildStaticLayout(
        text: CharSequence,
        paint: TextPaint,
        width: Int,
        alignment: Layout.Alignment
    ): StaticLayout {
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(16))
            .setAlignment(alignment)
            .setLineSpacing(2f, 1.15f)
            .setIncludePad(false)
            .build()
    }

    private fun decodeSampledBitmap(bytes: ByteArray, reqWidth: Int, reqHeight: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        opts.inSampleSize = calculateInSampleSize(opts.outWidth, opts.outHeight, reqWidth, reqHeight)
        opts.inJustDecodeBounds = false
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun calculateInSampleSize(width: Int, height: Int, reqW: Int, reqH: Int): Int {
        var inSampleSize = 1
        while (width / inSampleSize > reqW * 2 || height / inSampleSize > reqH * 2) {
            inSampleSize *= 2
        }
        return inSampleSize
    }
}
