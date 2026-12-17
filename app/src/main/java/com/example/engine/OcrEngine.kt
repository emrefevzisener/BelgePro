package com.example.engine

import android.graphics.Bitmap
import android.graphics.Rect
import com.example.model.ExtractedPdfPage
import com.example.model.ExtractedTextLine
import com.example.model.TextAlignment
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

/**
 * On-device ML Kit OCR engine with spatial layout reconstruction.
 * Recognizes text from scanned PDF pages and camera/gallery photos offline,
 * reconstructing exact line positions, alignment, relative font sizes, headings,
 * paragraph spacing, and multi-column table cells so converted Office documents
 * mirror the visual writing layout of the original scan.
 */
object OcrEngine {

    internal data class RawOcrLine(
        val text: String,
        val box: Rect
    )

    suspend fun recognizePage(
        bitmap: Bitmap,
        pageNumber: Int,
        pageWidthPt: Float = 595f,
        pageHeightPt: Float = 842f
    ): ExtractedPdfPage {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val visionText: Text = try {
            val image = InputImage.fromBitmap(bitmap, 0)
            suspendCancellableCoroutine { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { result ->
                        if (cont.isActive) cont.resume(result)
                    }
                    .addOnFailureListener { err ->
                        if (cont.isActive) cont.resumeWithException(err)
                    }
            }
        } finally {
            recognizer.close()
        }

        val rawLines = mutableListOf<RawOcrLine>()
        for (block in visionText.textBlocks) {
            for (line in block.lines) {
                val txt = line.text.trim()
                val box = line.boundingBox
                if (txt.isNotEmpty() && box != null) {
                    rawLines.add(RawOcrLine(txt, box))
                }
            }
        }

        val reconstructed = reconstructSpatialLines(
            rawLines = rawLines,
            imageWidth = bitmap.width.coerceAtLeast(1),
            imageHeight = bitmap.height.coerceAtLeast(1),
            pageHeightPt = pageHeightPt
        )

        return ExtractedPdfPage(
            pageNumber = pageNumber,
            lines = reconstructed,
            isScannedOrEmpty = reconstructed.isEmpty(),
            pageWidthPt = pageWidthPt,
            pageHeightPt = pageHeightPt,
            ocrApplied = true
        )
    }

    /**
     * Pure spatial layout analyzer (also testable without Android Bitmap).
     * Clusters OCR lines sharing the same baseline into multi-column rows, computes
     * proportional font sizes, alignment, heading hierarchy, and inter-paragraph gaps.
     */
    internal fun reconstructSpatialLines(
        rawLines: List<RawOcrLine>,
        imageWidth: Int,
        imageHeight: Int,
        pageHeightPt: Float = 842f
    ): List<ExtractedTextLine> {
        if (rawLines.isEmpty()) return emptyList()

        // Sort top-to-bottom by vertical center, then left-to-right
        val sorted = rawLines.sortedWith(
            compareBy<RawOcrLine> { it.box.centerY() }.thenBy { it.box.left }
        )

        // Group lines on the same visual row (handles scanned tables & 2-column layouts)
        val rowBuckets = mutableListOf<MutableList<RawOcrLine>>()
        for (item in sorted) {
            val matchingRow = rowBuckets.firstOrNull { bucket ->
                val ref = bucket.first().box
                val tol = maxOf(6, (minOf(ref.height(), item.box.height()) * 0.55f).toInt())
                abs(ref.centerY() - item.box.centerY()) <= tol
            }
            if (matchingRow != null) {
                matchingRow.add(item)
            } else {
                rowBuckets.add(mutableListOf(item))
            }
        }

        val heights = rawLines.map { it.box.height().coerceAtLeast(8) }.sorted()
        val medianHeightPx = heights[heights.size / 2].toFloat().coerceAtLeast(10f)
        val avgPageLeft = rawLines.minOf { it.box.left }.toFloat() / imageWidth
        val avgPageRight = rawLines.maxOf { it.box.right }.toFloat() / imageWidth
        val contentCenterNorm = ((avgPageLeft + avgPageRight) / 2f).coerceIn(0.35f, 0.65f)

        val result = mutableListOf<ExtractedTextLine>()
        var prevBottomNorm = 0f

        rowBuckets.forEachIndexed { idx, bucket ->
            val ordered = bucket.sortedBy { it.box.left }
            val minLeft = ordered.first().box.left
            val maxRight = ordered.last().box.right
            val minTop = ordered.minOf { it.box.top }
            val maxBottom = ordered.maxOf { it.box.bottom }

            val leftNorm = (minLeft.toFloat() / imageWidth).coerceIn(0f, 0.95f)
            val rightNorm = (maxRight.toFloat() / imageWidth).coerceIn(leftNorm + 0.02f, 1f)
            val topNorm = (minTop.toFloat() / imageHeight).coerceIn(0f, 0.96f)
            val bottomNorm = (maxBottom.toFloat() / imageHeight).coerceIn(topNorm + 0.01f, 1f)
            val widthNorm = (rightNorm - leftNorm).coerceIn(0.04f, 1f)
            val heightNorm = (bottomNorm - topNorm).coerceIn(0.012f, 0.25f)

            // Detect multi-column cells separated by clear horizontal whitespace
            val cells = mutableListOf<String>()
            val combined = StringBuilder()
            val curCell = StringBuilder()
            var prevRight = ordered.first().box.left

            ordered.forEachIndexed { cIdx, part ->
                val gapPx = part.box.left - prevRight
                val charWidthApprox = (part.box.height() * 0.52f).coerceAtLeast(6f)
                if (cIdx > 0) {
                    if (gapPx > charWidthApprox * 3.0f) {
                        cells.add(curCell.toString().trim())
                        curCell.clear()
                        combined.append("   ")
                    } else {
                        curCell.append(' ')
                        combined.append(' ')
                    }
                }
                curCell.append(part.text)
                combined.append(part.text)
                prevRight = part.box.right
            }
            if (curCell.isNotEmpty()) cells.add(curCell.toString().trim())

            val fullText = combined.toString().trim()
            if (fullText.isEmpty()) return@forEachIndexed

            val rowHeightPx = ordered.maxOf { it.box.height() }.toFloat()
            val estimatedFontPt = ((rowHeightPx / imageHeight) * pageHeightPt * 0.85f).coerceIn(8.5f, 34f)
            val sizeRatio = rowHeightPx / medianHeightPx

            val isAllCapsShort = fullText.length in 3..70 &&
                fullText.any { it.isLetter() } &&
                fullText.filter { it.isLetter() }.all { it.isUpperCase() }
            val isHeading = (sizeRatio >= 1.28f && fullText.length <= 120) || (sizeRatio >= 1.12f && isAllCapsShort)
            val isBold = isHeading || isAllCapsShort

            // Infer visual alignment from horizontal box placement
            val boxCenterNorm = (leftNorm + rightNorm) / 2f
            val leftMargin = leftNorm - avgPageLeft
            val rightMargin = avgPageRight - rightNorm
            val alignment = when {
                cells.size > 1 -> TextAlignment.LEFT
                widthNorm < 0.72f && abs(boxCenterNorm - contentCenterNorm) < 0.06f && leftMargin > 0.08f && rightMargin > 0.08f ->
                    TextAlignment.CENTER
                widthNorm < 0.65f && leftMargin > 0.25f && rightMargin < 0.06f ->
                    TextAlignment.RIGHT
                else -> TextAlignment.LEFT
            }

            val gapNorm = if (idx == 0) 0f else (topNorm - prevBottomNorm).coerceAtLeast(0f)
            prevBottomNorm = bottomNorm

            result.add(
                ExtractedTextLine(
                    text = fullText,
                    cells = cells.ifEmpty { listOf(fullText) },
                    fontSize = estimatedFontPt,
                    isHeading = isHeading,
                    isBold = isBold,
                    isItalic = false,
                    alignment = alignment,
                    leftNorm = leftNorm,
                    topNorm = topNorm,
                    widthNorm = widthNorm,
                    heightNorm = heightNorm,
                    spaceBeforeNorm = gapNorm
                )
            )
        }

        return result
    }
}
