package com.example.engine

import android.graphics.Bitmap
import android.graphics.Color
import com.example.model.ExtractedImageElement
import com.example.model.ExtractedTextLine
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Automatically detects and crops non-text visual figures (photos, logos, charts, diagrams,
 * stamps, signatures) from a rendered PDF page or scanned document image.
 *
 * Text bounding boxes are masked out so text is NEVER duplicated inside cropped figures,
 * producing clean editable Office documents that keep both source text and source graphics.
 */
object VisualRegionExtractor {

    private const val GRID_W = 140
    private const val GRID_H = 190
    private const val MAX_REGIONS_PER_PAGE = 6

    fun extractVisualRegions(
        pageBitmap: Bitmap,
        textLines: List<ExtractedTextLine>
    ): List<ExtractedImageElement> {
        val w = pageBitmap.width
        val h = pageBitmap.height
        if (w < 64 || h < 64) return emptyList()

        // If the page has virtually no text (e.g. a pure photo or full-page illustration),
        // preserve the crisp source image directly so nothing is lost.
        val totalChars = textLines.sumOf { it.text.trim().length }
        if (totalChars < 8) {
            return listOfNotNull(cropToElement(pageBitmap, 0, 0, w, h, w, h, quality = 90))
        }

        val small = Bitmap.createScaledBitmap(pageBitmap, GRID_W, GRID_H, true)
        return try {
            val pixels = IntArray(GRID_W * GRID_H)
            small.getPixels(pixels, 0, GRID_W, 0, 0, GRID_W, GRID_H)

            // Estimate page background color from corners/margins (usually white/paper)
            val bgColor = estimateBackgroundColor(pixels, GRID_W, GRID_H)
            val bgR = Color.red(bgColor)
            val bgG = Color.green(bgColor)
            val bgB = Color.blue(bgColor)

            // Build text exclusion mask on the coarse grid
            val isTextMask = BooleanArray(GRID_W * GRID_H)
            for (line in textLines) {
                val x0 = ((line.leftNorm - 0.015f) * GRID_W).toInt().coerceIn(0, GRID_W - 1)
                val x1 = ((line.leftNorm + line.widthNorm + 0.015f) * GRID_W).toInt().coerceIn(x0, GRID_W - 1)
                val y0 = ((line.topNorm - 0.010f) * GRID_H).toInt().coerceIn(0, GRID_H - 1)
                val y1 = ((line.topNorm + line.heightNorm + 0.012f) * GRID_H).toInt().coerceIn(y0, GRID_H - 1)
                for (gy in y0..y1) {
                    val rowOff = gy * GRID_W
                    for (gx in x0..x1) {
                        isTextMask[rowOff + gx] = true
                    }
                }
            }

            // Mark non-background, non-text ink/color cells (skip outer 2px scan edge border)
            val rawFg = BooleanArray(GRID_W * GRID_H)
            for (gy in 2 until GRID_H - 2) {
                val rowOff = gy * GRID_W
                for (gx in 2 until GRID_W - 2) {
                    val idx = rowOff + gx
                    if (isTextMask[idx]) continue
                    val px = pixels[idx]
                    val dr = abs(Color.red(px) - bgR)
                    val dg = abs(Color.green(px) - bgG)
                    val db = abs(Color.blue(px) - bgB)
                    // Threshold ignores paper grain/shadows while catching photos, logos, diagrams, bars
                    if (dr + dg + db > 58 || maxOf(dr, dg, db) > 28) {
                        rawFg[idx] = true
                    }
                }
            }

            // 1-cell morphological dilation to connect nearby chart strokes / logo elements
            val fg = BooleanArray(GRID_W * GRID_H)
            for (gy in 2 until GRID_H - 2) {
                for (gx in 2 until GRID_W - 2) {
                    val idx = gy * GRID_W + gx
                    if (!rawFg[idx]) continue
                    for (dy in -1..1) {
                        for (dx in -1..1) {
                            val nIdx = (gy + dy) * GRID_W + (gx + dx)
                            if (!isTextMask[nIdx]) fg[nIdx] = true
                        }
                    }
                }
            }

            // Connected component flood-fill
            val visited = BooleanArray(GRID_W * GRID_H)
            val queue = IntArray(GRID_W * GRID_H)
            data class RawBox(
                var minX: Int,
                var minY: Int,
                var maxX: Int,
                var maxY: Int,
                var pixelCount: Int
            )

            val rawBoxes = mutableListOf<RawBox>()
            for (gy in 2 until GRID_H - 2) {
                for (gx in 2 until GRID_W - 2) {
                    val startIdx = gy * GRID_W + gx
                    if (!fg[startIdx] || visited[startIdx]) continue

                    var head = 0
                    var tail = 0
                    queue[tail++] = startIdx
                    visited[startIdx] = true

                    var minX = gx
                    var maxX = gx
                    var minY = gy
                    var maxY = gy
                    var count = 0

                    while (head < tail) {
                        val cur = queue[head++]
                        val cx = cur % GRID_W
                        val cy = cur / GRID_W
                        count++
                        if (cx < minX) minX = cx
                        if (cx > maxX) maxX = cx
                        if (cy < minY) minY = cy
                        if (cy > maxY) maxY = cy

                        val neighbors = intArrayOf(
                            if (cx > 0) cur - 1 else -1,
                            if (cx + 1 < GRID_W) cur + 1 else -1,
                            if (cy > 0) cur - GRID_W else -1,
                            if (cy + 1 < GRID_H) cur + GRID_W else -1
                        )
                        for (n in neighbors) {
                            if (n >= 0 && fg[n] && !visited[n]) {
                                visited[n] = true
                                queue[tail++] = n
                            }
                        }
                    }

                    val bw = maxX - minX + 1
                    val bh = maxY - minY + 1
                    val boxArea = bw * bh
                    val fillRatio = count.toFloat() / boxArea.coerceAtLeast(1)

                    // Filter out tiny specks, thin horizontal/vertical table borders, or giant full-page frames
                    val isSignificantSize = bw >= 10 && bh >= 10 && boxArea >= 140
                    val isNotThinLine = bw >= 7 && bh >= 7 && (bw.toFloat() / bh < 14f) && (bh.toFloat() / bw < 14f)
                    val isNotWholePageFrame = !(bw > GRID_W * 0.90f && bh > GRID_H * 0.88f && fillRatio < 0.25f)
                    val hasRealInk = fillRatio >= 0.14f

                    if (isSignificantSize && isNotThinLine && isNotWholePageFrame && hasRealInk) {
                        rawBoxes.add(RawBox(minX, minY, maxX, maxY, count))
                    }
                }
            }

            // Merge overlapping or very close visual boxes (e.g. multi-part logos or chart bars)
            val merged = mutableListOf<RawBox>()
            for (box in rawBoxes.sortedByDescending { (it.maxX - it.minX) * (it.maxY - it.minY) }) {
                val target = merged.firstOrNull { existing ->
                    box.minX <= existing.maxX + 4 &&
                        box.maxX >= existing.minX - 4 &&
                        box.minY <= existing.maxY + 4 &&
                        box.maxY >= existing.minY - 4
                }
                if (target != null) {
                    target.minX = min(target.minX, box.minX)
                    target.minY = min(target.minY, box.minY)
                    target.maxX = max(target.maxX, box.maxX)
                    target.maxY = max(target.maxY, box.maxY)
                    target.pixelCount += box.pixelCount
                } else {
                    merged.add(box)
                }
            }

            // Reject boxes that heavily overlap text lines (>45% of text area) so we never duplicate paragraphs
            val filtered = merged
                .filter { box ->
                    val bArea = ((box.maxX - box.minX + 1) * (box.maxY - box.minY + 1)).coerceAtLeast(1)
                    var textHits = 0
                    for (gy in box.minY..box.maxY) {
                        val rowOff = gy * GRID_W
                        for (gx in box.minX..box.maxX) {
                            if (isTextMask[rowOff + gx]) textHits++
                        }
                    }
                    textHits.toFloat() / bArea < 0.35f
                }
                .sortedBy { it.minY }
                .take(MAX_REGIONS_PER_PAGE)

            filtered.mapNotNull { box ->
                val padX = (w * 0.008f).toInt()
                val padY = (h * 0.008f).toInt()
                val leftPx = ((box.minX.toFloat() / GRID_W) * w).toInt().minus(padX).coerceIn(0, w - 16)
                val topPx = ((box.minY.toFloat() / GRID_H) * h).toInt().minus(padY).coerceIn(0, h - 16)
                val rightPx = (((box.maxX + 1).toFloat() / GRID_W) * w).toInt().plus(padX).coerceIn(leftPx + 16, w)
                val bottomPx = (((box.maxY + 1).toFloat() / GRID_H) * h).toInt().plus(padY).coerceIn(topPx + 16, h)
                cropToElement(pageBitmap, leftPx, topPx, rightPx - leftPx, bottomPx - topPx, w, h, quality = 88)
            }
        } finally {
            small.recycle()
        }
    }

    private fun cropToElement(
        source: Bitmap,
        left: Int,
        top: Int,
        cropW: Int,
        cropH: Int,
        pageW: Int,
        pageH: Int,
        quality: Int
    ): ExtractedImageElement? {
        if (cropW < 24 || cropH < 24) return null
        val cropped = runCatching { Bitmap.createBitmap(source, left, top, cropW, cropH) }.getOrNull() ?: return null
        return try {
            val baos = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            val bytes = baos.toByteArray()
            if (bytes.size < 400) return null
            ExtractedImageElement(
                bytes = bytes,
                extension = "jpg",
                widthPx = cropW,
                heightPx = cropH,
                leftNorm = (left.toFloat() / pageW).coerceIn(0.01f, 0.94f),
                topNorm = (top.toFloat() / pageH).coerceIn(0.01f, 0.94f),
                widthNorm = (cropW.toFloat() / pageW).coerceIn(0.04f, 0.98f),
                heightNorm = (cropH.toFloat() / pageH).coerceIn(0.04f, 0.98f)
            )
        } finally {
            cropped.recycle()
        }
    }

    private fun estimateBackgroundColor(pixels: IntArray, w: Int, h: Int): Int {
        val sampleCoords = listOf(
            2 to 2, (w - 3) to 2, 2 to (h - 3), (w - 3) to (h - 3),
            (w / 2) to 2, (w / 2) to (h - 3), 2 to (h / 2), (w - 3) to (h / 2)
        )
        val reds = IntArray(sampleCoords.size)
        val greens = IntArray(sampleCoords.size)
        val blues = IntArray(sampleCoords.size)
        sampleCoords.forEachIndexed { i, (x, y) ->
            val px = pixels[y * w + x]
            reds[i] = Color.red(px)
            greens[i] = Color.green(px)
            blues[i] = Color.blue(px)
        }
        reds.sort()
        greens.sort()
        blues.sort()
        val mid = sampleCoords.size / 2
        return Color.rgb(reds[mid], greens[mid], blues[mid])
    }
}
