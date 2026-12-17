package com.example.engine

import com.example.model.ExtractedImageElement
import com.example.model.ExtractedPdfPage
import com.example.model.ExtractedTextLine
import com.example.model.TextAlignment
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.util.zip.Inflater
import kotlin.math.abs

/**
 * Pure-Kotlin PDF binary/content-stream parser and layout-aware text & image extractor.
 * Extracts Unicode text (including Turkish via ToUnicode CMaps), font family & styles (Bold/Italic),
 * RGB/Grayscale colors, exact normalized coordinates, alignment, table columns, and embedded PDF images
 * with their CTM transformation positions.
 */
object PdfTextExtractor {

    private val win1254: Charset = runCatching { Charset.forName("windows-1254") }.getOrDefault(Charsets.ISO_8859_1)

    private data class PdfObject(
        val id: Int,
        val header: String,
        val streamBytes: ByteArray?
    )

    private data class FontMeta(
        val isBold: Boolean = false,
        val isItalic: Boolean = false,
        val fontFamily: String? = null
    )

    private data class TextFragment(
        val text: String,
        val x: Float,
        val y: Float,
        val fontSize: Float,
        val isBold: Boolean,
        val isItalic: Boolean,
        val colorHex: String?,
        val fontFamily: String?
    )

    private data class Matrix2D(
        val a: Float = 1f,
        val b: Float = 0f,
        val c: Float = 0f,
        val d: Float = 1f,
        val e: Float = 0f,
        val f: Float = 0f
    ) {
        fun multiply(other: Matrix2D): Matrix2D {
            // PDF cm concatenates M' = other * this
            return Matrix2D(
                a = other.a * a + other.b * c,
                b = other.a * b + other.b * d,
                c = other.c * a + other.d * c,
                d = other.c * b + other.d * d,
                e = other.e * a + other.f * c + e,
                f = other.e * b + other.f * d + f
            )
        }

        fun transformPoint(px: Float, py: Float): Pair<Float, Float> {
            return (a * px + c * py + e) to (b * px + d * py + f)
        }
    }

    fun extractPages(pdfFile: File, expectedPageCount: Int): List<ExtractedPdfPage> {
        val rawBytes = runCatching { pdfFile.readBytes() }.getOrNull()
            ?: return createEmptyFallback(expectedPageCount)

        val objects = parseAllObjects(rawBytes)
        if (objects.isEmpty()) {
            return createEmptyFallback(expectedPageCount)
        }

        val fontCmaps = buildFontCMaps(objects)
        val fontStyles = buildFontStyles(objects)
        val mergedCmap = HashMap<Int, String>().apply {
            fontCmaps.values.forEach { putAll(it) }
        }

        val pageObjIds = resolveOrderedPageIds(objects)
        val pageCount = maxOf(expectedPageCount, pageObjIds.size).coerceAtLeast(1)

        val results = mutableListOf<ExtractedPdfPage>()
        for (idx in 0 until pageCount) {
            val pageObj = pageObjIds.getOrNull(idx)?.let { objects[it] }
            val (pageW, pageH) = pageObj?.let { extractMediaBox(it, objects) } ?: (595f to 842f)
            val (lines, images) = if (pageObj != null) {
                extractPageContent(pageObj, objects, fontCmaps, fontStyles, mergedCmap, pageW, pageH)
            } else {
                emptyList<ExtractedTextLine>() to emptyList<ExtractedImageElement>()
            }

            val isScanned = lines.isEmpty() || lines.sumOf { it.text.length } < 4
            // If a page is a scanned image-only PDF (1 giant full-page JPEG + no text),
            // let VisualRegionExtractor crop clean figures after OCR instead of duplicating the full scan
            val filteredImages = if (isScanned) {
                images.filterNot { it.widthNorm > 0.85f && it.heightNorm > 0.85f }
            } else {
                images
            }

            results.add(
                ExtractedPdfPage(
                    pageNumber = idx + 1,
                    lines = lines,
                    isScannedOrEmpty = isScanned,
                    pageWidthPt = pageW,
                    pageHeightPt = pageH,
                    ocrApplied = false,
                    images = filteredImages
                )
            )
        }
        return results
    }

    private fun createEmptyFallback(count: Int): List<ExtractedPdfPage> {
        val n = count.coerceAtLeast(1)
        return (1..n).map { ExtractedPdfPage(pageNumber = it, lines = emptyList(), isScannedOrEmpty = true) }
    }

    private fun extractMediaBox(pageObj: PdfObject, objects: Map<Int, PdfObject>): Pair<Float, Float> {
        fun parseBox(header: String): Pair<Float, Float>? {
            val match = Regex("""/MediaBox\s*\[\s*([\d.\-]+)\s+([\d.\-]+)\s+([\d.\-]+)\s+([\d.\-]+)\s*]""").find(header)
                ?: return null
            val x0 = match.groupValues[1].toFloatOrNull() ?: 0f
            val y0 = match.groupValues[2].toFloatOrNull() ?: 0f
            val x1 = match.groupValues[3].toFloatOrNull() ?: 595f
            val y1 = match.groupValues[4].toFloatOrNull() ?: 842f
            val w = abs(x1 - x0).coerceIn(100f, 3000f)
            val h = abs(y1 - y0).coerceIn(100f, 3000f)
            return w to h
        }
        parseBox(pageObj.header)?.let { return it }
        val parentId = Regex("""/Parent\s+(\d+)\s+\d+\s+R""").find(pageObj.header)?.groupValues?.get(1)?.toIntOrNull()
        parentId?.let { objects[it]?.header }?.let { parseBox(it) }?.let { return it }
        return 595f to 842f
    }

    private fun buildFontStyles(objects: Map<Int, PdfObject>): Map<Int, FontMeta> {
        val map = mutableMapOf<Int, FontMeta>()
        for ((id, obj) in objects) {
            val baseFont = Regex("""/BaseFont\s*/([^\s/<>\[\]()]+)""").find(obj.header)?.groupValues?.get(1) ?: continue
            val clean = baseFont.substringAfter('+') // Strip subset prefix like ABCDEF+Arial-Bold
            val lower = clean.lowercase()
            val bold = lower.contains("bold") || lower.contains("black") || lower.contains("heavy") || lower.contains("demi") || lower.contains("-bd")
            val italic = lower.contains("italic") || lower.contains("oblique") || lower.contains("-it")
            val family = mapPdfFontToOfficeFamily(lower)
            map[id] = FontMeta(isBold = bold, isItalic = italic, fontFamily = family)
        }
        return map
    }

    private fun mapPdfFontToOfficeFamily(lowerBaseFont: String): String {
        return when {
            lowerBaseFont.contains("times") -> "Times New Roman"
            lowerBaseFont.contains("georgia") -> "Georgia"
            lowerBaseFont.contains("cambria") -> "Cambria"
            lowerBaseFont.contains("garamond") -> "Garamond"
            lowerBaseFont.contains("serif") && !lowerBaseFont.contains("sans") -> "Times New Roman"
            lowerBaseFont.contains("courier") || lowerBaseFont.contains("consolas") || lowerBaseFont.contains("mono") -> "Courier New"
            lowerBaseFont.contains("verdana") -> "Verdana"
            lowerBaseFont.contains("tahoma") -> "Tahoma"
            lowerBaseFont.contains("trebuchet") -> "Trebuchet MS"
            lowerBaseFont.contains("helvetica") || lowerBaseFont.contains("arial") || lowerBaseFont.contains("roboto") -> "Arial"
            else -> "Calibri"
        }
    }

    private fun parseAllObjects(raw: ByteArray): Map<Int, PdfObject> {
        val latin = String(raw, Charsets.ISO_8859_1)
        val objects = LinkedHashMap<Int, PdfObject>()

        val objRegex = Regex("""(?m)(\d+)\s+\d+\s+obj\b""")
        val matches = objRegex.findAll(latin).toList()

        for (match in matches) {
            val objId = match.groupValues[1].toIntOrNull() ?: continue
            val contentStart = match.range.last + 1
            val endObjIdx = latin.indexOf("endobj", contentStart)
            if (endObjIdx == -1) continue

            val streamKeywordIdx = findStreamKeyword(latin, contentStart, endObjIdx)
            if (streamKeywordIdx != -1) {
                val header = latin.substring(contentStart, streamKeywordIdx).trim()
                var dataStart = streamKeywordIdx + 6
                if (dataStart < raw.size && raw[dataStart] == '\r'.code.toByte()) dataStart++
                if (dataStart < raw.size && raw[dataStart] == '\n'.code.toByte()) dataStart++

                val endStreamIdx = latin.lastIndexOf("endstream", endObjIdx)
                val dataEnd = if (endStreamIdx > dataStart) {
                    var e = endStreamIdx
                    if (e > dataStart && raw[e - 1] == '\n'.code.toByte()) e--
                    if (e > dataStart && raw[e - 1] == '\r'.code.toByte()) e--
                    e
                } else dataStart

                val slice = if (dataEnd > dataStart) raw.copyOfRange(dataStart, dataEnd) else ByteArray(0)
                val decoded = if (header.contains("/FlateDecode")) inflateBytes(slice) else slice
                objects[objId] = PdfObject(objId, header, decoded)
            } else {
                val header = latin.substring(contentStart, endObjIdx).trim()
                objects[objId] = PdfObject(objId, header, null)
            }
        }

        // Unpack PDF 1.5+ compressed Object Streams
        val objStmList = objects.values.filter { it.header.contains("/ObjStm") && it.streamBytes != null }
        for (objStm in objStmList) {
            val data = objStm.streamBytes ?: continue
            val firstOffset = Regex("""/First\s+(\d+)""").find(objStm.header)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val count = Regex("""/N\s+(\d+)""").find(objStm.header)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (firstOffset <= 0 || firstOffset >= data.size) continue

            val indexPart = String(data, 0, firstOffset, Charsets.ISO_8859_1).trim()
            val nums = indexPart.split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
            val pairs = mutableListOf<Pair<Int, Int>>()
            var p = 0
            while (p + 1 < nums.size && pairs.size < count) {
                pairs.add(nums[p] to nums[p + 1])
                p += 2
            }
            for (k in pairs.indices) {
                val (nestedId, relOff) = pairs[k]
                val absStart = firstOffset + relOff
                val absEnd = if (k + 1 < pairs.size) firstOffset + pairs[k + 1].second else data.size
                if (absStart in 0 until absEnd && absEnd <= data.size) {
                    val nestedHeader = String(data, absStart, absEnd - absStart, Charsets.ISO_8859_1).trim()
                    if (!objects.containsKey(nestedId)) {
                        objects[nestedId] = PdfObject(nestedId, nestedHeader, null)
                    }
                }
            }
        }

        return objects
    }

    private fun findStreamKeyword(text: String, start: Int, end: Int): Int {
        var idx = text.indexOf("stream", start)
        while (idx != -1 && idx < end) {
            val beforeOk = idx == start || text[idx - 1].isWhitespace() || text[idx - 1] == '>'
            val afterPos = idx + 6
            val afterOk = afterPos < end && (text[afterPos] == '\n' || text[afterPos] == '\r')
            if (beforeOk && afterOk) return idx
            idx = text.indexOf("stream", idx + 6)
        }
        return -1
    }

    private fun inflateBytes(input: ByteArray): ByteArray {
        if (input.isEmpty()) return input
        return tryInflate(input, nowrap = false) ?: tryInflate(input, nowrap = true) ?: input
    }

    private fun tryInflate(input: ByteArray, nowrap: Boolean): ByteArray? {
        val inflater = Inflater(nowrap)
        return try {
            inflater.setInput(input)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var guard = 0
            while (!inflater.finished() && guard < 2000) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    out.write(buf, 0, count)
                }
                guard++
            }
            val result = out.toByteArray()
            if (result.isNotEmpty()) result else null
        } catch (_: Exception) {
            null
        } finally {
            inflater.end()
        }
    }

    private fun resolveOrderedPageIds(objects: Map<Int, PdfObject>): List<Int> {
        val rootPages = objects.values.firstOrNull { obj ->
            obj.header.contains(Regex("""/Type\s*/Pages\b""")) && !obj.header.contains("/Parent")
        }
        val ordered = mutableListOf<Int>()
        if (rootPages != null) {
            collectPagesRecursive(rootPages.id, objects, ordered, mutableSetOf())
        }
        if (ordered.isNotEmpty()) return ordered

        return objects.values
            .filter { obj ->
                obj.header.contains(Regex("""/Type\s*/Page\b""")) &&
                    !obj.header.contains(Regex("""/Type\s*/Pages\b"""))
            }
            .map { it.id }
    }

    private fun collectPagesRecursive(
        nodeId: Int,
        objects: Map<Int, PdfObject>,
        out: MutableList<Int>,
        visited: MutableSet<Int>
    ) {
        if (!visited.add(nodeId)) return
        val obj = objects[nodeId] ?: return
        val kidsMatch = Regex("""/Kids\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL).find(obj.header)
        if (kidsMatch != null) {
            val refs = Regex("""(\d+)\s+\d+\s+R""").findAll(kidsMatch.groupValues[1])
            for (ref in refs) {
                val childId = ref.groupValues[1].toIntOrNull() ?: continue
                collectPagesRecursive(childId, objects, out, visited)
            }
        } else if (obj.header.contains(Regex("""/Type\s*/Page\b"""))) {
            out.add(nodeId)
        }
    }

    private fun buildFontCMaps(objects: Map<Int, PdfObject>): Map<Int, Map<Int, String>> {
        val result = mutableMapOf<Int, Map<Int, String>>()
        for ((id, obj) in objects) {
            val toUniRef = Regex("""/ToUnicode\s+(\d+)\s+\d+\s+R""").find(obj.header)?.groupValues?.get(1)?.toIntOrNull()
            if (toUniRef != null) {
                val cmapStream = objects[toUniRef]?.streamBytes ?: continue
                val cmap = parseCMap(String(cmapStream, Charsets.ISO_8859_1))
                if (cmap.isNotEmpty()) result[id] = cmap
            }
        }
        return result
    }

    private fun parseCMap(cmapText: String): Map<Int, String> {
        val map = HashMap<Int, String>()
        val bfCharBlocks = Regex("""beginbfchar(.*?)endbfchar""", RegexOption.DOT_MATCHES_ALL).findAll(cmapText)
        for (block in bfCharBlocks) {
            val entries = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>""").findAll(block.groupValues[1])
            for (entry in entries) {
                val src = entry.groupValues[1].toIntOrNull(16) ?: continue
                val dst = decodeHexToUtf16(entry.groupValues[2])
                if (dst.isNotEmpty()) map[src] = dst
            }
        }
        val bfRangeBlocks = Regex("""beginbfrange(.*?)endbfrange""", RegexOption.DOT_MATCHES_ALL).findAll(cmapText)
        for (block in bfRangeBlocks) {
            for (line in block.groupValues[1].lines()) {
                val direct = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>""").find(line)
                if (direct != null) {
                    val start = direct.groupValues[1].toIntOrNull(16) ?: continue
                    val end = direct.groupValues[2].toIntOrNull(16) ?: continue
                    var target = direct.groupValues[3].toIntOrNull(16) ?: continue
                    if (end - start in 0..512) {
                        for (code in start..end) {
                            map[code] = target.toChar().toString()
                            target++
                        }
                    }
                    continue
                }
                val arrayMatch = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>\s*\[(.*?)]""").find(line)
                if (arrayMatch != null) {
                    val start = arrayMatch.groupValues[1].toIntOrNull(16) ?: continue
                    val vals = Regex("""<([0-9A-Fa-f]+)>""").findAll(arrayMatch.groupValues[3]).toList()
                    vals.forEachIndexed { idx, m ->
                        val dst = decodeHexToUtf16(m.groupValues[1])
                        if (dst.isNotEmpty()) map[start + idx] = dst
                    }
                }
            }
        }
        return map
    }

    private fun decodeHexToUtf16(hex: String): String {
        val clean = if (hex.length % 2 != 0) "0$hex" else hex
        val bytes = ByteArray(clean.length / 2) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
        return if (bytes.size >= 2 && bytes.size % 2 == 0) {
            String(bytes, Charsets.UTF_16BE)
        } else {
            String(bytes, win1254)
        }
    }

    private fun extractPageContent(
        pageObj: PdfObject,
        objects: Map<Int, PdfObject>,
        fontCmaps: Map<Int, Map<Int, String>>,
        fontStyles: Map<Int, FontMeta>,
        fallbackCmap: Map<Int, String>,
        pageW: Float,
        pageH: Float
    ): Pair<List<ExtractedTextLine>, List<ExtractedImageElement>> {
        val pageFontMap = resolvePageResourceSubMap(pageObj, objects, "Font")
        val pageXObjMap = resolvePageResourceSubMap(pageObj, objects, "XObject")

        val contentIds = mutableListOf<Int>()
        val singleRef = Regex("""/Contents\s+(\d+)\s+\d+\s+R""").find(pageObj.header)
        if (singleRef != null) {
            singleRef.groupValues[1].toIntOrNull()?.let { contentIds.add(it) }
        } else {
            val arrayRef = Regex("""/Contents\s*\[(.*?)]""", RegexOption.DOT_MATCHES_ALL).find(pageObj.header)
            if (arrayRef != null) {
                Regex("""(\d+)\s+\d+\s+R""").findAll(arrayRef.groupValues[1]).forEach { m ->
                    m.groupValues[1].toIntOrNull()?.let { contentIds.add(it) }
                }
            }
        }

        val combinedStream = StringBuilder()
        for (cid in contentIds) {
            val streamBytes = objects[cid]?.streamBytes ?: continue
            combinedStream.append(String(streamBytes, Charsets.ISO_8859_1)).append('\n')
        }
        if (combinedStream.isEmpty()) return emptyList<ExtractedTextLine>() to emptyList()

        val (fragments, images) = parseContentStream(
            stream = combinedStream.toString(),
            pageFontMap = pageFontMap,
            pageXObjMap = pageXObjMap,
            objects = objects,
            fontCmaps = fontCmaps,
            fontStyles = fontStyles,
            fallbackCmap = fallbackCmap,
            pageW = pageW,
            pageH = pageH
        )
        return groupFragmentsIntoLines(fragments, pageW, pageH) to images
    }

    private fun resolvePageResourceSubMap(
        pageObj: PdfObject,
        objects: Map<Int, PdfObject>,
        sectionName: String
    ): Map<String, Int> {
        val map = mutableMapOf<String, Int>()
        var resourcesText = pageObj.header
        val resRef = Regex("""/Resources\s+(\d+)\s+\d+\s+R""").find(pageObj.header)?.groupValues?.get(1)?.toIntOrNull()
        if (resRef != null) resourcesText = objects[resRef]?.header ?: resourcesText

        val indirectRef = Regex("""/$sectionName\s+(\d+)\s+\d+\s+R""").find(resourcesText)?.groupValues?.get(1)?.toIntOrNull()
        val dictText = if (indirectRef != null) {
            objects[indirectRef]?.header ?: ""
        } else {
            val inlineMatch = Regex("""/$sectionName\s*<<(.*?)>>""", RegexOption.DOT_MATCHES_ALL).find(resourcesText)
            inlineMatch?.groupValues?.get(1) ?: if (sectionName == "Font") resourcesText else ""
        }

        Regex("""/([A-Za-z0-9_+.-]+)\s+(\d+)\s+\d+\s+R""").findAll(dictText).forEach { m ->
            val name = m.groupValues[1]
            val objId = m.groupValues[2].toIntOrNull() ?: return@forEach
            map[name] = objId
        }
        return map
    }

    private fun parseContentStream(
        stream: String,
        pageFontMap: Map<String, Int>,
        pageXObjMap: Map<String, Int>,
        objects: Map<Int, PdfObject>,
        fontCmaps: Map<Int, Map<Int, String>>,
        fontStyles: Map<Int, FontMeta>,
        fallbackCmap: Map<Int, String>,
        pageW: Float,
        pageH: Float
    ): Pair<List<TextFragment>, List<ExtractedImageElement>> {
        val fragments = mutableListOf<TextFragment>()
        val extractedImages = mutableListOf<ExtractedImageElement>()
        val seenImgKeys = HashSet<String>()

        var inText = false
        var curX = 0f
        var curY = 0f
        var curFontSize = 11f
        var curFontName = ""
        var curColorHex: String? = null

        var ctm = Matrix2D()
        val ctmStack = ArrayDeque<Matrix2D>()
        val operandStack = mutableListOf<String>()

        var i = 0
        val len = stream.length
        while (i < len) {
            val ch = stream[i]
            when {
                ch.isWhitespace() -> i++
                ch == '%' -> while (i < len && stream[i] != '\n' && stream[i] != '\r') i++
                ch == '(' -> {
                    val (lit, nextIdx) = readLiteralString(stream, i)
                    operandStack.add("L:$lit")
                    i = nextIdx
                }
                ch == '<' && i + 1 < len && stream[i + 1] != '<' -> {
                    val end = stream.indexOf('>', i + 1)
                    if (end == -1) break
                    val hex = stream.substring(i + 1, end).replace(Regex("\\s+"), "")
                    operandStack.add("H:$hex")
                    i = end + 1
                }
                ch == '<' && i + 1 < len && stream[i + 1] == '<' -> i += 2
                ch == '>' && i + 1 < len && stream[i + 1] == '>' -> i += 2
                ch == '[' -> {
                    val (arrContent, nextIdx) = readArray(stream, i)
                    operandStack.add("A:$arrContent")
                    i = nextIdx
                }
                ch == '/' -> {
                    val start = i + 1
                    i++
                    while (i < len && !stream[i].isWhitespace() && stream[i] !in "()<>[]{}/%") i++
                    operandStack.add("N:${stream.substring(start, i)}")
                }
                else -> {
                    val start = i
                    while (i < len && !stream[i].isWhitespace() && stream[i] !in "()<>[]{}/%") i++
                    val token = stream.substring(start, i)

                    if (token.toFloatOrNull() != null) {
                        operandStack.add(token)
                    } else {
                        when (token) {
                            "q" -> {
                                if (ctmStack.size < 64) ctmStack.addLast(ctm)
                            }
                            "Q" -> {
                                if (ctmStack.isNotEmpty()) ctm = ctmStack.removeLast()
                            }
                            "cm" -> if (operandStack.size >= 6) {
                                val a = operandStack[operandStack.size - 6].toFloatOrNull() ?: 1f
                                val b = operandStack[operandStack.size - 5].toFloatOrNull() ?: 0f
                                val c = operandStack[operandStack.size - 4].toFloatOrNull() ?: 0f
                                val d = operandStack[operandStack.size - 3].toFloatOrNull() ?: 1f
                                val e = operandStack[operandStack.size - 2].toFloatOrNull() ?: 0f
                                val f = operandStack[operandStack.size - 1].toFloatOrNull() ?: 0f
                                ctm = ctm.multiply(Matrix2D(a, b, c, d, e, f))
                            }
                            "Do" -> if (operandStack.isNotEmpty()) {
                                val nameOp = operandStack.last()
                                if (nameOp.startsWith("N:")) {
                                    val xName = nameOp.removePrefix("N:")
                                    val objId = pageXObjMap[xName]
                                    val imgObj = objId?.let { objects[it] }
                                    if (imgObj != null && extractedImages.size < 12) {
                                        extractImageFromXObject(imgObj, ctm, pageW, pageH, seenImgKeys)?.let {
                                            extractedImages.add(it)
                                        }
                                    }
                                }
                            }
                            "rg" -> if (operandStack.size >= 3) {
                                val r = ((operandStack[operandStack.size - 3].toFloatOrNull() ?: 0f) * 255f).toInt().coerceIn(0, 255)
                                val g = ((operandStack[operandStack.size - 2].toFloatOrNull() ?: 0f) * 255f).toInt().coerceIn(0, 255)
                                val b = ((operandStack[operandStack.size - 1].toFloatOrNull() ?: 0f) * 255f).toInt().coerceIn(0, 255)
                                curColorHex = if (r > 240 && g > 240 && b > 240) null else String.format("%02X%02X%02X", r, g, b)
                            }
                            "g" -> if (operandStack.isNotEmpty()) {
                                val gray = ((operandStack.last().toFloatOrNull() ?: 0f) * 255f).toInt().coerceIn(0, 255)
                                curColorHex = if (gray > 240) null else String.format("%02X%02X%02X", gray, gray, gray)
                            }
                            "BT" -> {
                                inText = true
                                curX = 0f
                                curY = 0f
                            }
                            "ET" -> inText = false
                            "Tf" -> if (operandStack.size >= 2) {
                                curFontSize = operandStack.last().toFloatOrNull()?.let { abs(it) } ?: curFontSize
                                val nameOp = operandStack[operandStack.size - 2]
                                if (nameOp.startsWith("N:")) curFontName = nameOp.removePrefix("N:")
                            }
                            "Tm" -> if (inText && operandStack.size >= 6) {
                                val a = operandStack[operandStack.size - 6].toFloatOrNull() ?: 1f
                                val d = operandStack[operandStack.size - 3].toFloatOrNull() ?: 1f
                                val tx = operandStack[operandStack.size - 2].toFloatOrNull() ?: curX
                                val ty = operandStack[operandStack.size - 1].toFloatOrNull() ?: curY
                                val (px, py) = ctm.transformPoint(tx, ty)
                                curX = px
                                curY = py
                                val scale = maxOf(abs(a), abs(d))
                                if (scale > 1.5f && curFontSize <= 2f) curFontSize = scale
                            }
                            "Td", "TD" -> if (inText && operandStack.size >= 2) {
                                curX += operandStack[operandStack.size - 2].toFloatOrNull() ?: 0f
                                curY += operandStack[operandStack.size - 1].toFloatOrNull() ?: 0f
                            }
                            "T*" -> if (inText) curY -= (curFontSize * 1.2f)
                            "Tj", "'", "\"" -> if (inText && operandStack.isNotEmpty()) {
                                if (token == "'" || token == "\"") curY -= (curFontSize * 1.2f)
                                val fontObjId = pageFontMap[curFontName]
                                val cmap = fontObjId?.let { fontCmaps[it] } ?: fallbackCmap
                                val style = fontObjId?.let { fontStyles[it] } ?: FontMeta()
                                val decoded = decodeOperand(operandStack.last(), cmap)
                                if (decoded.isNotEmpty()) {
                                    fragments.add(
                                        TextFragment(
                                            text = decoded,
                                            x = curX,
                                            y = curY,
                                            fontSize = curFontSize,
                                            isBold = style.isBold,
                                            isItalic = style.isItalic,
                                            colorHex = curColorHex,
                                            fontFamily = style.fontFamily
                                        )
                                    )
                                    curX += decoded.length * (curFontSize * 0.48f)
                                }
                            }
                            "TJ" -> if (inText && operandStack.isNotEmpty()) {
                                val lastOp = operandStack.last()
                                if (lastOp.startsWith("A:")) {
                                    val fontObjId = pageFontMap[curFontName]
                                    val cmap = fontObjId?.let { fontCmaps[it] } ?: fallbackCmap
                                    val style = fontObjId?.let { fontStyles[it] } ?: FontMeta()
                                    val decoded = decodeTjArray(lastOp.removePrefix("A:"), cmap)
                                    if (decoded.isNotEmpty()) {
                                        fragments.add(
                                            TextFragment(
                                                text = decoded,
                                                x = curX,
                                                y = curY,
                                                fontSize = curFontSize,
                                                isBold = style.isBold,
                                                isItalic = style.isItalic,
                                                colorHex = curColorHex,
                                                fontFamily = style.fontFamily
                                            )
                                        )
                                        curX += decoded.length * (curFontSize * 0.48f)
                                    }
                                }
                            }
                        }
                        operandStack.clear()
                    }
                }
            }
        }
        return fragments to extractedImages.sortedBy { it.topNorm }
    }

    private fun extractImageFromXObject(
        imgObj: PdfObject,
        ctm: Matrix2D,
        pageW: Float,
        pageH: Float,
        seenKeys: MutableSet<String>
    ): ExtractedImageElement? {
        if (!imgObj.header.contains("/Image")) return null
        val bytes = imgObj.streamBytes ?: return null
        if (bytes.size < 200 || bytes.size > 12_000_000) return null

        // Directly support embedded JPEG (/DCTDecode) streams — crisp zero-loss extraction
        val isJpeg = (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xD8
        if (!isJpeg) return null

        // Transform the PDF image unit square [0,0]..[1,1] via current CTM
        val p0 = ctm.transformPoint(0f, 0f)
        val p1 = ctm.transformPoint(1f, 0f)
        val p2 = ctm.transformPoint(0f, 1f)
        val p3 = ctm.transformPoint(1f, 1f)

        val minX = minOf(p0.first, p1.first, p2.first, p3.first).coerceIn(0f, pageW)
        val maxX = maxOf(p0.first, p1.first, p2.first, p3.first).coerceIn(minX, pageW)
        val minY = minOf(p0.second, p1.second, p2.second, p3.second).coerceIn(0f, pageH)
        val maxY = maxOf(p0.second, p1.second, p2.second, p3.second).coerceIn(minY, pageH)

        val rectW = maxX - minX
        val rectH = maxY - minY
        if (rectW < 18f || rectH < 18f) return null

        val leftNorm = (minX / pageW).coerceIn(0.01f, 0.94f)
        val topNorm = (1f - (maxY / pageH)).coerceIn(0.01f, 0.94f)
        val widthNorm = (rectW / pageW).coerceIn(0.04f, 0.98f)
        val heightNorm = (rectH / pageH).coerceIn(0.04f, 0.98f)

        val dedupKey = "${imgObj.id}_${(leftNorm * 20).toInt()}_${(topNorm * 20).toInt()}"
        if (!seenKeys.add(dedupKey)) return null

        val meta = ImageMetaHelper.readMeta(bytes, "jpg")
        return ExtractedImageElement(
            bytes = bytes,
            extension = meta.extension,
            widthPx = meta.widthPx,
            heightPx = meta.heightPx,
            leftNorm = leftNorm,
            topNorm = topNorm,
            widthNorm = widthNorm,
            heightNorm = heightNorm
        )
    }

    private fun readLiteralString(s: String, startIdx: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = startIdx + 1
        var depth = 1
        while (i < s.length && depth > 0) {
            val ch = s[i]
            when (ch) {
                '\\' -> {
                    i++
                    if (i >= s.length) break
                    val esc = s[i]
                    when (esc) {
                        'n' -> { sb.append('\n'); i++ }
                        'r' -> { sb.append('\r'); i++ }
                        't' -> { sb.append('\t'); i++ }
                        'b' -> { sb.append('\b'); i++ }
                        'f' -> { sb.append('\u000C'); i++ }
                        '(', ')', '\\' -> { sb.append(esc); i++ }
                        '\r', '\n' -> {
                            i++
                            if (esc == '\r' && i < s.length && s[i] == '\n') i++
                        }
                        in '0'..'7' -> {
                            val oct = StringBuilder().append(esc)
                            i++
                            repeat(2) {
                                if (i < s.length && s[i] in '0'..'7') {
                                    oct.append(s[i])
                                    i++
                                }
                            }
                            sb.append((oct.toString().toInt(8) and 0xFF).toChar())
                        }
                        else -> { sb.append(esc); i++ }
                    }
                }
                '(' -> { depth++; sb.append(ch); i++ }
                ')' -> { depth--; if (depth > 0) sb.append(ch); i++ }
                else -> { sb.append(ch); i++ }
            }
        }
        return sb.toString() to i
    }

    private fun readArray(s: String, startIdx: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = startIdx + 1
        var inLit = false
        var litDepth = 0
        while (i < s.length) {
            val ch = s[i]
            if (inLit) {
                sb.append(ch)
                if (ch == '\\' && i + 1 < s.length) {
                    i++
                    sb.append(s[i])
                } else if (ch == '(') litDepth++
                else if (ch == ')') {
                    litDepth--
                    if (litDepth <= 0) inLit = false
                }
                i++
            } else {
                if (ch == '(') {
                    inLit = true
                    litDepth = 1
                    sb.append(ch)
                    i++
                } else if (ch == ']') return sb.toString() to (i + 1)
                else { sb.append(ch); i++ }
            }
        }
        return sb.toString() to i
    }

    private fun decodeOperand(op: String, cmap: Map<Int, String>): String {
        return when {
            op.startsWith("L:") -> decodeRawLiteral(op.removePrefix("L:"), cmap)
            op.startsWith("H:") -> decodeRawHex(op.removePrefix("H:"), cmap)
            else -> ""
        }
    }

    private fun decodeRawLiteral(raw: String, cmap: Map<Int, String>): String {
        if (raw.length >= 2 && raw[0].code == 0xFE && raw[1].code == 0xFF) {
            val bytes = ByteArray(raw.length - 2) { raw[it + 2].code.toByte() }
            return String(bytes, Charsets.UTF_16BE)
        }
        if (cmap.isEmpty()) {
            val bytes = ByteArray(raw.length) { raw[it].code.toByte() }
            return String(bytes, win1254)
        }
        val sb = StringBuilder()
        for (ch in raw) {
            val code = ch.code and 0xFF
            sb.append(cmap[code] ?: ch.toString())
        }
        return sb.toString()
    }

    private fun decodeRawHex(hex: String, cmap: Map<Int, String>): String {
        val clean = if (hex.length % 2 != 0) "${hex}0" else hex
        if (clean.startsWith("FEFF", ignoreCase = true) && clean.length >= 4) {
            return decodeHexToUtf16(clean.substring(4))
        }
        val sb = StringBuilder()
        val usesTwoByte = cmap.keys.any { it > 0xFF } || (clean.length % 4 == 0 && clean.length >= 4 && cmap.containsKey(clean.substring(0, 4).toInt(16)))
        if (usesTwoByte && clean.length % 4 == 0) {
            var i = 0
            while (i + 4 <= clean.length) {
                val cid = clean.substring(i, i + 4).toInt(16)
                val mapped = cmap[cid]
                if (mapped != null) sb.append(mapped)
                else if (cid in 32..126) sb.append(cid.toChar())
                i += 4
            }
            return sb.toString()
        }
        var i = 0
        while (i + 2 <= clean.length) {
            val code = clean.substring(i, i + 2).toInt(16)
            val mapped = cmap[code]
            if (mapped != null) sb.append(mapped)
            else sb.append(byteArrayOf(code.toByte()).toString(win1254))
            i += 2
        }
        return sb.toString()
    }

    private fun decodeTjArray(content: String, cmap: Map<Int, String>): String {
        val sb = StringBuilder()
        var i = 0
        while (i < content.length) {
            val ch = content[i]
            when {
                ch.isWhitespace() -> i++
                ch == '(' -> {
                    val (lit, nextIdx) = readLiteralString(content, i)
                    sb.append(decodeRawLiteral(lit, cmap))
                    i = nextIdx
                }
                ch == '<' -> {
                    val end = content.indexOf('>', i + 1)
                    if (end == -1) break
                    val hex = content.substring(i + 1, end).replace(Regex("\\s+"), "")
                    sb.append(decodeRawHex(hex, cmap))
                    i = end + 1
                }
                ch == '-' || ch.isDigit() || ch == '.' -> {
                    val start = i
                    if (ch == '-') i++
                    while (i < content.length && (content[i].isDigit() || content[i] == '.')) i++
                    val num = content.substring(start, i).toFloatOrNull() ?: 0f
                    if (num <= -160f && sb.isNotEmpty() && !sb.endsWith(" ")) sb.append(' ')
                }
                else -> i++
            }
        }
        return sb.toString()
    }

    private fun groupFragmentsIntoLines(
        fragments: List<TextFragment>,
        pageW: Float,
        pageH: Float
    ): List<ExtractedTextLine> {
        if (fragments.isEmpty()) return emptyList()

        val sorted = fragments.sortedWith(compareByDescending<TextFragment> { it.y }.thenBy { it.x })

        val lineBuckets = mutableListOf<MutableList<TextFragment>>()
        for (frag in sorted) {
            val cleanText = frag.text.replace('\u0000', ' ').trim()
            if (cleanText.isEmpty()) continue

            val bucket = lineBuckets.firstOrNull { list ->
                val refY = list.first().y
                abs(refY - frag.y) <= maxOf(4f, frag.fontSize * 0.45f)
            }
            if (bucket != null) bucket.add(frag.copy(text = cleanText))
            else lineBuckets.add(mutableListOf(frag.copy(text = cleanText)))
        }

        val medianFontSize = lineBuckets.flatten().map { it.fontSize }.sorted().let { list ->
            if (list.isEmpty()) 11f else list[list.size / 2]
        }

        val result = mutableListOf<ExtractedTextLine>()
        var prevTopNorm = 0f

        lineBuckets.forEachIndexed { idx, bucket ->
            val ordered = bucket.sortedBy { it.x }
            val cells = mutableListOf<String>()
            val lineBuilder = StringBuilder()
            val curCell = StringBuilder()
            var prevEndX = ordered.first().x

            ordered.forEachIndexed { fIdx, frag ->
                val gap = frag.x - prevEndX
                if (fIdx > 0) {
                    if (gap > maxOf(22f, frag.fontSize * 2.2f)) {
                        cells.add(curCell.toString().trim())
                        curCell.clear()
                        lineBuilder.append("   ")
                    } else if (gap > 2f && !curCell.endsWith(" ")) {
                        curCell.append(' ')
                        lineBuilder.append(' ')
                    }
                }
                curCell.append(frag.text)
                lineBuilder.append(frag.text)
                prevEndX = frag.x + frag.text.length * (frag.fontSize * 0.48f)
            }
            if (curCell.isNotEmpty()) cells.add(curCell.toString().trim())

            val fullText = lineBuilder.toString().replace(Regex("\\s{2,}"), "  ").trim()
            if (fullText.isEmpty()) return@forEachIndexed

            val maxFont = ordered.maxOf { it.fontSize }
            val isBold = ordered.any { it.isBold }
            val isItalic = ordered.any { it.isItalic }
            val colorHex = ordered.firstOrNull { it.colorHex != null }?.colorHex
            val fontFamily = ordered.firstOrNull { it.fontFamily != null }?.fontFamily

            val startX = ordered.first().x.coerceIn(0f, pageW)
            val endX = prevEndX.coerceIn(startX + 10f, pageW)
            val leftNorm = (startX / pageW).coerceIn(0.02f, 0.92f)
            val widthNorm = ((endX - startX) / pageW).coerceIn(0.06f, 0.96f)
            val topNorm = (1f - (ordered.first().y / pageH)).coerceIn(0.02f, 0.96f)
            val heightNorm = ((maxFont * 1.3f) / pageH).coerceIn(0.015f, 0.2f)

            val centerNorm = leftNorm + widthNorm / 2f
            val alignment = when {
                cells.size > 1 -> TextAlignment.LEFT
                widthNorm < 0.72f && abs(centerNorm - 0.5f) < 0.07f && leftNorm > 0.14f -> TextAlignment.CENTER
                widthNorm < 0.65f && leftNorm > 0.32f && (leftNorm + widthNorm) > 0.85f -> TextAlignment.RIGHT
                else -> TextAlignment.LEFT
            }

            val spaceBeforeNorm = if (idx == 0) 0f else (topNorm - prevTopNorm - heightNorm).coerceAtLeast(0f)
            prevTopNorm = topNorm

            val finalCells = if (cells.size > 1) {
                cells
            } else {
                fullText.split(Regex("\\t+|\\s{2,}|\\s*\\|\\s*")).map { it.trim() }.filter { it.isNotEmpty() }
            }

            result.add(
                ExtractedTextLine(
                    text = fullText,
                    cells = finalCells.ifEmpty { listOf(fullText) },
                    fontSize = maxFont,
                    isHeading = maxFont >= medianFontSize * 1.25f && fullText.length <= 120,
                    isBold = isBold || (maxFont >= medianFontSize * 1.25f),
                    isItalic = isItalic,
                    colorHex = colorHex,
                    fontFamily = fontFamily,
                    alignment = alignment,
                    leftNorm = leftNorm,
                    topNorm = topNorm,
                    widthNorm = widthNorm,
                    heightNorm = heightNorm,
                    spaceBeforeNorm = spaceBeforeNorm
                )
            )
        }
        return result
    }
}
