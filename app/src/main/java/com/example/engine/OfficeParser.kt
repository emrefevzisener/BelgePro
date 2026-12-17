package com.example.engine

import com.example.model.DocumentBlock
import com.example.model.DocumentSection
import com.example.model.ExtractedImageElement
import com.example.model.ExtractedPdfPage
import com.example.model.ExtractedTextLine
import com.example.model.ParsedDocument
import com.example.model.TextAlignment
import com.example.model.TextSpan
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure-Kotlin universal Office & Document parser with rich formatting preservation
 * (bold, italic, underline, font sizes, text colors, alignments, indentations, tables, and media).
 */
object OfficeParser {

    private val win1254: Charset = runCatching { Charset.forName("windows-1254") }.getOrDefault(Charsets.ISO_8859_1)

    fun parse(inputStream: InputStream, fileName: String, extension: String): ParsedDocument {
        val rawBytes = inputStream.readBytes()
        val ext = extension.lowercase().trimStart('.')
        val baseTitle = fileName.substringBeforeLast('.').ifBlank { "Belge" }

        return when {
            ext == "docx" || (ext == "doc" && isZipArchive(rawBytes)) -> parseDocx(rawBytes, baseTitle)
            ext == "xlsx" || (ext == "xls" && isZipArchive(rawBytes)) -> parseXlsx(rawBytes, baseTitle)
            ext == "pptx" || (ext == "ppt" && isZipArchive(rawBytes)) -> parsePptx(rawBytes, baseTitle)
            ext == "odt" || ext == "ods" || ext == "odp" -> parseOpenDocument(rawBytes, baseTitle, ext)
            ext == "doc" || ext == "xls" || ext == "ppt" -> parseLegacyOleOffice(rawBytes, baseTitle, ext)
            ext == "rtf" -> parseRtf(rawBytes, baseTitle)
            ext == "csv" || ext == "tsv" -> parseDelimited(rawBytes, baseTitle, ext == "tsv")
            ext == "html" || ext == "htm" -> parseHtml(rawBytes, baseTitle)
            else -> parsePlainText(rawBytes, baseTitle)
        }
    }

    /**
     * Converts any ParsedDocument into spatial ExtractedPdfPages for cross-format export
     * (e.g., Word -> Excel, Excel -> PowerPoint, PowerPoint -> Word, RTF -> Excel, CSV -> PPTX).
     */
    fun toExtractedPages(doc: ParsedDocument): List<ExtractedPdfPage> {
        return doc.sections.mapIndexed { idx, section ->
            val lines = mutableListOf<ExtractedTextLine>()
            val images = mutableListOf<ExtractedImageElement>()
            var cursorNormY = 0.06f

            for (block in section.blocks) {
                when (block) {
                    is DocumentBlock.Heading -> {
                        val size = when (block.level) {
                            1 -> 18f
                            2 -> 14.5f
                            else -> 12.5f
                        }
                        lines.add(
                            ExtractedTextLine(
                                text = block.text,
                                cells = listOf(block.text),
                                fontSize = size,
                                isHeading = true,
                                isBold = true,
                                colorHex = block.colorHex,
                                fontFamily = block.fontFamily,
                                alignment = block.alignment,
                                leftNorm = 0.06f,
                                topNorm = cursorNormY.coerceAtMost(0.90f),
                                widthNorm = 0.88f,
                                heightNorm = 0.045f,
                                spaceBeforeNorm = 0.015f
                            )
                        )
                        cursorNormY += 0.065f
                    }

                    is DocumentBlock.Paragraph -> {
                        val indentNorm = (block.leftIndentPt / section.pageWidthPt).coerceIn(0f, 0.35f)
                        lines.add(
                            ExtractedTextLine(
                                text = block.text,
                                cells = block.text.split(Regex("\\t+|\\s{2,}")).map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf(block.text) },
                                fontSize = block.fontSizePt,
                                isHeading = false,
                                isBold = block.isBold,
                                isItalic = block.isItalic,
                                isUnderline = block.isUnderline,
                                colorHex = block.colorHex,
                                fontFamily = block.fontFamily,
                                alignment = block.alignment,
                                leftNorm = (0.06f + indentNorm).coerceAtMost(0.6f),
                                topNorm = cursorNormY.coerceAtMost(0.90f),
                                widthNorm = (0.88f - indentNorm).coerceAtLeast(0.25f),
                                heightNorm = 0.032f,
                                spaceBeforeNorm = (block.spaceBeforePt / section.pageHeightPt).coerceIn(0f, 0.08f)
                            )
                        )
                        cursorNormY += 0.042f
                    }

                    is DocumentBlock.BulletItem -> {
                        val indentNorm = 0.08f + (block.level * 0.03f)
                        lines.add(
                            ExtractedTextLine(
                                text = "• ${block.text}",
                                cells = listOf(block.text),
                                fontSize = 11f,
                                fontFamily = block.spans.firstOrNull { it.fontFamily != null }?.fontFamily,
                                leftNorm = indentNorm.coerceAtMost(0.4f),
                                topNorm = cursorNormY.coerceAtMost(0.90f),
                                widthNorm = (0.88f - indentNorm).coerceAtLeast(0.3f),
                                heightNorm = 0.03f
                            )
                        )
                        cursorNormY += 0.038f
                    }

                    is DocumentBlock.TableBlock -> {
                        block.rows.forEachIndexed { rIdx, row ->
                            val cleanRow = row.map { it.replace("\n", " ").trim() }
                            lines.add(
                                ExtractedTextLine(
                                    text = cleanRow.joinToString("   "),
                                    cells = cleanRow,
                                    fontSize = 10f,
                                    isBold = rIdx == 0 && block.hasHeaderRow,
                                    leftNorm = 0.06f,
                                    topNorm = cursorNormY.coerceAtMost(0.90f),
                                    widthNorm = 0.88f,
                                    heightNorm = 0.028f
                                )
                            )
                            cursorNormY += 0.032f
                        }
                    }

                    is DocumentBlock.ImageBlock -> {
                        val meta = ImageMetaHelper.readMeta(block.bytes, block.extension)
                        val wPx = if (block.widthPx > 0) block.widthPx else meta.widthPx
                        val hPx = if (block.heightPx > 0) block.heightPx else meta.heightPx
                        val imgW = 0.62f
                        val pageAspect = (if (section.isLandscapeSlide) 842f / 595f else section.pageWidthPt / section.pageHeightPt)
                        val imgH = ((imgW * pageAspect) / meta.aspectRatio).coerceIn(0.12f, 0.42f)
                        images.add(
                            ExtractedImageElement(
                                bytes = block.bytes,
                                extension = meta.extension,
                                widthPx = wPx,
                                heightPx = hPx,
                                leftNorm = (1f - imgW) / 2f,
                                topNorm = cursorNormY.coerceAtMost(0.60f),
                                widthNorm = imgW,
                                heightNorm = imgH
                            )
                        )
                        cursorNormY = (cursorNormY + imgH + 0.03f).coerceAtMost(0.92f)
                    }
                }
            }

            ExtractedPdfPage(
                pageNumber = idx + 1,
                lines = lines,
                isScannedOrEmpty = lines.isEmpty() && images.isEmpty(),
                pageWidthPt = if (section.isLandscapeSlide) 842f else section.pageWidthPt,
                pageHeightPt = if (section.isLandscapeSlide) 595f else section.pageHeightPt,
                images = images
            )
        }
    }

    private fun parseXml(bytes: ByteArray): Document? {
        return runCatching {
            val dbf = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            }
            dbf.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
        }.getOrNull()
    }

    private fun isZipArchive(bytes: ByteArray): Boolean {
        return bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() &&
            bytes[1] == 0x4B.toByte() &&
            (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte())
    }

    private fun unzipAll(bytes: ByteArray): Map<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var read = zis.read(buf)
                    while (read != -1) {
                        out.write(buf, 0, read)
                        read = zis.read(buf)
                    }
                    entries[entry.name] = out.toByteArray()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return entries
    }

    // -------------------------------------------------------------------------
    // DOCX (Word OOXML) with Full Formatting Preservation
    // -------------------------------------------------------------------------
    private fun parseDocx(bytes: ByteArray, title: String): ParsedDocument {
        val entries = unzipAll(bytes)
        val docXml = entries["word/document.xml"] ?: return parsePlainText(bytes, title)
        val dom = parseXml(docXml) ?: return parsePlainText(bytes, title)

        val relsMap = mutableMapOf<String, String>()
        entries["word/_rels/document.xml.rels"]?.let { parseRels(it, relsMap) }

        val blocks = mutableListOf<DocumentBlock>()
        val bodyElem = findFirstByLocalName(dom.documentElement, "body") ?: dom.documentElement

        for (child in childElements(bodyElem)) {
            when (localName(child)) {
                "p" -> parseDocxParagraph(child, relsMap, entries, blocks)
                "tbl" -> {
                    val rows = parseDocxTable(child)
                    if (rows.isNotEmpty()) {
                        blocks.add(DocumentBlock.TableBlock(rows, hasHeaderRow = true))
                    }
                }
            }
        }

        if (blocks.isEmpty()) {
            blocks.add(DocumentBlock.Paragraph("(Boş Word belgesi)"))
        }

        return ParsedDocument(
            title = title,
            sections = listOf(DocumentSection(title = title, blocks = blocks))
        )
    }

    private fun parseDocxParagraph(
        pElem: Element,
        relsMap: Map<String, String>,
        entries: Map<String, ByteArray>,
        blocks: MutableList<DocumentBlock>
    ) {
        val pPr = childElements(pElem).firstOrNull { localName(it) == "pPr" }
        val styleVal = pPr?.let { findFirstByLocalName(it, "pStyle") }?.let { getAttrLocal(it, "val") } ?: ""
        val numPr = pPr?.let { findFirstByLocalName(it, "numPr") }
        val listLevel = numPr?.let { findFirstByLocalName(it, "ilvl") }?.let { getAttrLocal(it, "val")?.toIntOrNull() } ?: 0

        val jcVal = pPr?.let { findFirstByLocalName(it, "jc") }?.let { getAttrLocal(it, "val") }?.lowercase()
        val alignment = when (jcVal) {
            "center" -> TextAlignment.CENTER
            "right", "end" -> TextAlignment.RIGHT
            "both", "distribute" -> TextAlignment.JUSTIFY
            else -> TextAlignment.LEFT
        }

        val leftIndentTwips = pPr?.let { findFirstByLocalName(it, "ind") }
            ?.let { getAttrLocal(it, "left") ?: getAttrLocal(it, "start") }
            ?.toFloatOrNull() ?: 0f
        val leftIndentPt = (leftIndentTwips / 20f).coerceIn(0f, 180f)

        val spaceBeforeTwips = pPr?.let { findFirstByLocalName(it, "spacing") }
            ?.let { getAttrLocal(it, "before") }
            ?.toFloatOrNull() ?: 0f
        val spaceBeforePt = (spaceBeforeTwips / 20f).coerceIn(0f, 48f)

        for (blip in findAllByLocalName(pElem, "blip")) {
            val embedId = getAttrLocal(blip, "embed")
            val target = embedId?.let { relsMap[it] }
            if (target != null) {
                val mediaKey = if (target.startsWith("word/")) target else "word/${target.trimStart('/')}"
                val imgBytes = entries[mediaKey]
                if (imgBytes != null && imgBytes.size in 100..15_000_000) {
                    val meta = ImageMetaHelper.readMeta(imgBytes, target.substringAfterLast('.', "jpg"))
                    blocks.add(
                        DocumentBlock.ImageBlock(
                            bytes = imgBytes,
                            widthPx = meta.widthPx,
                            heightPx = meta.heightPx,
                            extension = meta.extension
                        )
                    )
                }
            }
        }

        val spans = mutableListOf<TextSpan>()
        val textBuf = StringBuilder()

        for (run in childElements(pElem).filter { localName(it) == "r" || localName(it) == "hyperlink" }) {
            val rPr = findFirstByLocalName(run, "rPr")
            val isBold = rPr?.let { findFirstByLocalName(it, "b") }?.let { b ->
                val v = getAttrLocal(b, "val")
                v == null || (v != "0" && v != "false")
            } ?: false
            val isItalic = rPr?.let { findFirstByLocalName(it, "i") }?.let { itEl ->
                val v = getAttrLocal(itEl, "val")
                v == null || (v != "0" && v != "false")
            } ?: false
            val isUnderline = rPr?.let { findFirstByLocalName(it, "u") }?.let { uEl ->
                val v = getAttrLocal(uEl, "val")
                v == null || v.lowercase() != "none"
            } ?: false
            val fontSizePt = rPr?.let { findFirstByLocalName(it, "sz") }
                ?.let { getAttrLocal(it, "val")?.toFloatOrNull() }
                ?.let { (it / 2f).coerceIn(7f, 48f) }
            val colorHex = rPr?.let { findFirstByLocalName(it, "color") }
                ?.let { getAttrLocal(it, "val") }
                ?.takeIf { it.length == 6 && it.lowercase() != "auto" }
            val fontFamily = rPr?.let { findFirstByLocalName(it, "rFonts") }
                ?.let { getAttrLocal(it, "ascii") ?: getAttrLocal(it, "hAnsi") }
                ?.takeIf { it.isNotBlank() }

            val runText = StringBuilder()
            appendWordRunText(run, runText)
            val txt = runText.toString()
            if (txt.isNotEmpty()) {
                textBuf.append(txt)
                spans.add(
                    TextSpan(
                        text = txt,
                        isBold = isBold,
                        isItalic = isItalic,
                        isUnderline = isUnderline,
                        fontSizePt = fontSizePt,
                        colorHex = colorHex,
                        fontFamily = fontFamily
                    )
                )
            }
        }

        val content = textBuf.toString().trim()
        if (content.isNotEmpty()) {
            val styleLower = styleVal.lowercase()
            val primaryColor = spans.firstOrNull { it.colorHex != null }?.colorHex
            val primarySize = spans.firstOrNull { it.fontSizePt != null }?.fontSizePt ?: 11f
            val primaryFont = spans.firstOrNull { it.fontFamily != null }?.fontFamily
            val allBold = spans.isNotEmpty() && spans.all { it.isBold || it.text.isBlank() }
            val allItalic = spans.isNotEmpty() && spans.all { it.isItalic || it.text.isBlank() }
            val allUnderline = spans.isNotEmpty() && spans.all { it.isUnderline || it.text.isBlank() }

            when {
                styleLower.contains("title") || styleLower == "heading1" || styleLower == "1" ->
                    blocks.add(DocumentBlock.Heading(content, 1, alignment, primaryColor, spans, primaryFont))
                styleLower == "heading2" || styleLower == "2" ->
                    blocks.add(DocumentBlock.Heading(content, 2, alignment, primaryColor, spans, primaryFont))
                styleLower.startsWith("heading") || styleLower == "3" ->
                    blocks.add(DocumentBlock.Heading(content, 3, alignment, primaryColor, spans, primaryFont))
                numPr != null || styleLower.contains("list") ->
                    blocks.add(DocumentBlock.BulletItem(content, listLevel, spans))
                else ->
                    blocks.add(
                        DocumentBlock.Paragraph(
                            text = content,
                            isBold = allBold,
                            isItalic = allItalic,
                            isUnderline = allUnderline,
                            fontSizePt = primarySize,
                            colorHex = primaryColor,
                            alignment = alignment,
                            leftIndentPt = leftIndentPt,
                            spaceBeforePt = spaceBeforePt,
                            spans = spans,
                            fontFamily = primaryFont
                        )
                    )
            }
        }
    }

    private fun appendWordRunText(elem: Element, sb: StringBuilder) {
        val children = elem.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node.nodeType == Node.ELEMENT_NODE) {
                val el = node as Element
                when (localName(el)) {
                    "t" -> sb.append(el.textContent ?: "")
                    "tab" -> sb.append("    ")
                    "br", "cr" -> sb.append("\n")
                    else -> appendWordRunText(el, sb)
                }
            }
        }
    }

    private fun parseDocxTable(tblElem: Element): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        for (tr in childElements(tblElem).filter { localName(it) == "tr" }) {
            val cells = mutableListOf<String>()
            for (tc in childElements(tr).filter { localName(it) == "tc" }) {
                val cellText = findAllByLocalName(tc, "p")
                    .map { p ->
                        val sb = StringBuilder()
                        appendWordRunText(p, sb)
                        sb.toString().trim()
                    }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                cells.add(cellText)
            }
            if (cells.isNotEmpty()) rows.add(cells)
        }
        return rows
    }

    // -------------------------------------------------------------------------
    // XLSX (Excel OOXML)
    // -------------------------------------------------------------------------
    private fun parseXlsx(bytes: ByteArray, title: String): ParsedDocument {
        val entries = unzipAll(bytes)
        val sharedStrings = entries["xl/sharedStrings.xml"]?.let { parseSharedStrings(it) } ?: emptyList()

        val sheetNames = mutableListOf<String>()
        entries["xl/workbook.xml"]?.let { wbBytes ->
            parseXml(wbBytes)?.let { dom ->
                for (sheet in findAllByLocalName(dom.documentElement, "sheet")) {
                    getAttrLocal(sheet, "name")?.let { sheetNames.add(it) }
                }
            }
        }

        val sheetEntries = entries.entries
            .filter { it.key.startsWith("xl/worksheets/sheet") && it.key.endsWith(".xml") }
            .sortedBy { extractTrailingNumber(it.key) }

        val sections = mutableListOf<DocumentSection>()
        sheetEntries.forEachIndexed { idx, (_, sheetXml) ->
            val sheetTitle = sheetNames.getOrNull(idx) ?: "Sayfa ${idx + 1}"
            val rows = parseWorksheetXml(sheetXml, sharedStrings)
            val blocks = mutableListOf<DocumentBlock>()
            blocks.add(DocumentBlock.Heading(sheetTitle, 2))
            if (rows.isNotEmpty()) {
                blocks.add(DocumentBlock.TableBlock(rows, hasHeaderRow = true))
            } else {
                blocks.add(DocumentBlock.Paragraph("(Boş çalışma sayfası)"))
            }
            sections.add(
                DocumentSection(
                    title = sheetTitle,
                    isLandscapeSlide = (rows.maxOfOrNull { it.size } ?: 0) > 6,
                    blocks = blocks
                )
            )
        }

        if (sections.isEmpty()) {
            sections.add(DocumentSection(title = title, blocks = listOf(DocumentBlock.Paragraph("(Boş Excel çalışma kitabı)"))))
        }

        return ParsedDocument(title = title, sections = sections)
    }

    private fun parseSharedStrings(xmlBytes: ByteArray): List<String> {
        val dom = parseXml(xmlBytes) ?: return emptyList()
        return findAllByLocalName(dom.documentElement, "si").map { si ->
            findAllByLocalName(si, "t").joinToString("") { it.textContent ?: "" }
        }
    }

    private fun parseWorksheetXml(xmlBytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val dom = parseXml(xmlBytes) ?: return emptyList()
        val rowList = mutableListOf<Map<Int, String>>()

        for (rowElem in findAllByLocalName(dom.documentElement, "row")) {
            val rowMap = LinkedHashMap<Int, String>()
            var fallbackCol = 0
            for (cell in childElements(rowElem).filter { localName(it) == "c" }) {
                val cellRef = getAttrLocal(cell, "r")
                val colIdx = if (cellRef != null) columnRefToIndex(cellRef) else fallbackCol
                val cellType = getAttrLocal(cell, "t") ?: ""

                val rawVal = when (cellType) {
                    "inlineStr" -> findAllByLocalName(cell, "t").joinToString("") { it.textContent ?: "" }
                    else -> findFirstByLocalName(cell, "v")?.textContent ?: ""
                }.trim()

                val resolved = when (cellType) {
                    "s" -> rawVal.toIntOrNull()?.let { sharedStrings.getOrNull(it) } ?: rawVal
                    "b" -> if (rawVal == "1") "DOĞRU" else "YANLIŞ"
                    else -> rawVal
                }
                if (resolved.isNotEmpty()) rowMap[colIdx] = resolved
                fallbackCol = colIdx + 1
            }
            if (rowMap.isNotEmpty()) rowList.add(rowMap)
        }

        if (rowList.isEmpty()) return emptyList()
        val maxCol = (rowList.maxOfOrNull { it.keys.maxOrNull() ?: 0 } ?: 0).coerceAtMost(24)
        return rowList.map { rowMap ->
            (0..maxCol).map { col -> rowMap[col] ?: "" }
        }
    }

    private fun columnRefToIndex(cellRef: String): Int {
        var col = 0
        for (ch in cellRef) {
            if (ch in 'A'..'Z') col = col * 26 + (ch - 'A' + 1)
            else if (ch in 'a'..'z') col = col * 26 + (ch - 'a' + 1)
            else break
        }
        return (col - 1).coerceAtLeast(0)
    }

    // -------------------------------------------------------------------------
    // PPTX (PowerPoint OOXML)
    // -------------------------------------------------------------------------
    private fun parsePptx(bytes: ByteArray, title: String): ParsedDocument {
        val entries = unzipAll(bytes)
        val slideEntries = entries.entries
            .filter { it.key.startsWith("ppt/slides/slide") && it.key.endsWith(".xml") }
            .sortedBy { extractTrailingNumber(it.key) }

        val sections = mutableListOf<DocumentSection>()
        slideEntries.forEachIndexed { idx, (slidePath, slideXml) ->
            val slideNum = idx + 1
            val relPath = slidePath.replace("ppt/slides/", "ppt/slides/_rels/") + ".rels"
            val relsMap = mutableMapOf<String, String>()
            entries[relPath]?.let { parseRels(it, relsMap) }

            val blocks = mutableListOf<DocumentBlock>()
            val dom = parseXml(slideXml)
            if (dom != null) {
                var isFirstText = true
                for (sp in findAllByLocalName(dom.documentElement, "sp")) {
                    for (p in findAllByLocalName(sp, "p")) {
                        val txt = findAllByLocalName(p, "t").joinToString("") { it.textContent ?: "" }.trim()
                        if (txt.isNotEmpty()) {
                            val algn = findFirstByLocalName(p, "pPr")?.let { getAttrLocal(it, "algn") }
                            val alignment = when (algn) {
                                "ctr" -> TextAlignment.CENTER
                                "r" -> TextAlignment.RIGHT
                                else -> TextAlignment.LEFT
                            }
                            val firstRPr = findFirstByLocalName(p, "rPr")
                            val bold = firstRPr?.let { getAttrLocal(it, "b") } == "1"
                            val italic = firstRPr?.let { getAttrLocal(it, "i") } == "1"
                            val fontPt = firstRPr?.let { getAttrLocal(it, "sz")?.toFloatOrNull() }?.let { (it / 100f).coerceIn(8f, 48f) } ?: 12f
                            val colorHex = firstRPr?.let { findFirstByLocalName(it, "srgbClr") }?.let { getAttrLocal(it, "val") }
                            val fontFamily = firstRPr?.let { findFirstByLocalName(it, "latin") }?.let { getAttrLocal(it, "typeface") }
                            if (isFirstText && txt.length <= 120) {
                                blocks.add(DocumentBlock.Heading(txt, 1, alignment, colorHex, fontFamily = fontFamily))
                                isFirstText = false
                            } else {
                                blocks.add(
                                    DocumentBlock.Paragraph(
                                        text = txt,
                                        isBold = bold,
                                        isItalic = italic,
                                        fontSizePt = fontPt,
                                        colorHex = colorHex,
                                        alignment = alignment,
                                        fontFamily = fontFamily
                                    )
                                )
                            }
                        }
                    }
                }
                for (tbl in findAllByLocalName(dom.documentElement, "tbl")) {
                    val rows = findAllByLocalName(tbl, "tr").map { tr ->
                        findAllByLocalName(tr, "tc").map { tc ->
                            findAllByLocalName(tc, "t").joinToString(" ") { it.textContent ?: "" }.trim()
                        }
                    }.filter { it.any { cell -> cell.isNotEmpty() } }
                    if (rows.isNotEmpty()) blocks.add(DocumentBlock.TableBlock(rows, true))
                }
                for (blip in findAllByLocalName(dom.documentElement, "blip")) {
                    val embedId = getAttrLocal(blip, "embed")
                    val target = embedId?.let { relsMap[it] }
                    if (target != null) {
                        val resolved = target.replace("../", "ppt/")
                        val mediaBytes = entries[resolved] ?: entries["ppt/media/${target.substringAfterLast('/')}"]
                        if (mediaBytes != null && mediaBytes.size in 100..15_000_000) {
                            val meta = ImageMetaHelper.readMeta(mediaBytes, target.substringAfterLast('.', "jpg"))
                            blocks.add(
                                DocumentBlock.ImageBlock(
                                    bytes = mediaBytes,
                                    widthPx = meta.widthPx,
                                    heightPx = meta.heightPx,
                                    extension = meta.extension
                                )
                            )
                        }
                    }
                }
            }

            if (blocks.isEmpty()) blocks.add(DocumentBlock.Heading("Slayt $slideNum", 2))
            sections.add(DocumentSection(title = "Slayt $slideNum", isLandscapeSlide = true, blocks = blocks))
        }

        if (sections.isEmpty()) {
            sections.add(DocumentSection(title = title, isLandscapeSlide = true, blocks = listOf(DocumentBlock.Paragraph("(Boş sunum)"))))
        }
        return ParsedDocument(title = title, sections = sections)
    }

    // -------------------------------------------------------------------------
    // OpenDocument (.odt, .ods, .odp)
    // -------------------------------------------------------------------------
    private fun parseOpenDocument(bytes: ByteArray, title: String, ext: String): ParsedDocument {
        val entries = unzipAll(bytes)
        val contentXml = entries["content.xml"] ?: return parsePlainText(bytes, title)
        val dom = parseXml(contentXml) ?: return parsePlainText(bytes, title)

        val blocks = mutableListOf<DocumentBlock>()
        fun walk(elem: Element) {
            for (child in childElements(elem)) {
                when (localName(child)) {
                    "h" -> {
                        val txt = child.textContent?.trim() ?: ""
                        val lvl = getAttrLocal(child, "outline-level")?.toIntOrNull()?.coerceIn(1, 3) ?: 1
                        if (txt.isNotEmpty()) blocks.add(DocumentBlock.Heading(txt, lvl))
                    }
                    "p" -> {
                        val txt = child.textContent?.trim() ?: ""
                        if (txt.isNotEmpty()) blocks.add(DocumentBlock.Paragraph(txt))
                    }
                    "table" -> {
                        val rows = findAllByLocalName(child, "table-row").map { row ->
                            findAllByLocalName(row, "table-cell").map { it.textContent?.trim() ?: "" }
                        }.filter { it.any { c -> c.isNotEmpty() } }
                        if (rows.isNotEmpty()) blocks.add(DocumentBlock.TableBlock(rows, true))
                    }
                    else -> walk(child)
                }
            }
        }
        walk(dom.documentElement)

        if (blocks.isEmpty()) blocks.add(DocumentBlock.Paragraph("(Boş OpenDocument dosyası)"))
        return ParsedDocument(
            title = title,
            sections = listOf(DocumentSection(title = title, isLandscapeSlide = ext == "odp", blocks = blocks))
        )
    }

    // -------------------------------------------------------------------------
    // Legacy Binary Office (.doc, .xls, .ppt)
    // -------------------------------------------------------------------------
    private fun parseLegacyOleOffice(bytes: ByteArray, title: String, ext: String): ParsedDocument {
        val head = bytes.take(64).toByteArray().toString(Charsets.ISO_8859_1)
        if (head.trimStart().startsWith("{\\rtf")) return parseRtf(bytes, title)
        if (head.trimStart().startsWith("<html", ignoreCase = true) || head.contains("<body", ignoreCase = true)) {
            return parseHtml(bytes, title)
        }

        val extractedLines = mutableListOf<String>()
        extractedLines.addAll(extractUtf16LeRuns(bytes))
        if (extractedLines.sumOf { it.length } < 40) {
            extractedLines.addAll(extractAsciiRuns(bytes))
        }

        val cleaned = extractedLines
            .map { it.trim() }
            .filter { line -> line.length >= 2 && !isOleInternalNoise(line) }
            .distinct()

        val blocks = mutableListOf<DocumentBlock>()
        blocks.add(DocumentBlock.Heading(title, 1))
        if (ext == "xls") {
            val tableRows = cleaned.map { line ->
                line.split(Regex("\\t+|\\s{2,}")).map { it.trim() }.filter { it.isNotEmpty() }
            }.filter { it.isNotEmpty() }
            if (tableRows.isNotEmpty()) blocks.add(DocumentBlock.TableBlock(tableRows, true))
        } else {
            cleaned.forEach { blocks.add(DocumentBlock.Paragraph(it)) }
        }

        if (blocks.size == 1) {
            blocks.add(DocumentBlock.Paragraph("Bu eski ikili Office dosyasından okunabilir metin çıkarılamadı."))
        }
        return ParsedDocument(
            title = title,
            sections = listOf(DocumentSection(title = title, isLandscapeSlide = ext == "ppt", blocks = blocks))
        )
    }

    private fun extractUtf16LeRuns(bytes: ByteArray): List<String> {
        val runs = mutableListOf<String>()
        val buf = StringBuilder()
        var i = 0
        while (i + 1 < bytes.size) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt() and 0xFF
            val code = lo or (hi shl 8)
            val ch = code.toChar()
            if (isReadableOfficeChar(ch)) {
                buf.append(ch)
                i += 2
            } else if (code == 0x000D || code == 0x000A) {
                if (buf.length >= 3) runs.add(buf.toString())
                buf.clear()
                i += 2
            } else {
                if (buf.length >= 5) runs.add(buf.toString())
                buf.clear()
                i += 1
            }
        }
        if (buf.length >= 5) runs.add(buf.toString())
        return runs
    }

    private fun extractAsciiRuns(bytes: ByteArray): List<String> {
        val runs = mutableListOf<String>()
        val raw = bytes.toString(win1254)
        val buf = StringBuilder()
        for (ch in raw) {
            if (isReadableOfficeChar(ch)) {
                buf.append(ch)
            } else if (ch == '\n' || ch == '\r') {
                if (buf.length >= 4) runs.add(buf.toString())
                buf.clear()
            } else {
                if (buf.length >= 6) runs.add(buf.toString())
                buf.clear()
            }
        }
        if (buf.length >= 6) runs.add(buf.toString())
        return runs
    }

    private fun isReadableOfficeChar(ch: Char): Boolean {
        if (ch == ' ' || ch == '\t') return true
        val code = ch.code
        return (code in 0x0021..0x007E) ||
            (code in 0x00A0..0x024F) ||
            (code in 0x2010..0x2027) ||
            code == 0x20AC || code == 0x20BA
    }

    private fun isOleInternalNoise(line: String): Boolean {
        val lower = line.lowercase()
        val noisePrefixes = listOf(
            "root entry", "worddocument", "1table", "0table", "summaryinformation",
            "documentsummaryinformation", "compobj", "microsoft word", "normal.dot",
            "times new roman", "calibri", "cambria", "arial", "wingdings", "symbol",
            "ole10native", "powerpoint document", "current user", "workbook", "bjbj"
        )
        if (noisePrefixes.any { lower == it || (lower.startsWith(it) && line.length < 36) }) return true
        val alphaCount = line.count { it.isLetterOrDigit() }
        return alphaCount < line.length * 0.45
    }

    // -------------------------------------------------------------------------
    // RTF, CSV/TSV, HTML, Plain Text
    // -------------------------------------------------------------------------
    private fun parseRtf(bytes: ByteArray, title: String): ParsedDocument {
        val text = bytes.toString(Charsets.ISO_8859_1)
        val out = StringBuilder()
        var i = 0
        var skipGroupDepth = 0
        var depth = 0
        val skipDestinations = setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "header", "footer")

        while (i < text.length) {
            val ch = text[i]
            when (ch) {
                '{' -> {
                    depth++
                    i++
                    if (skipGroupDepth == 0 && i < text.length && text[i] == '\\') {
                        val peek = text.substring(i + 1, (i + 20).coerceAtMost(text.length))
                        if (peek.startsWith("*") || skipDestinations.any { peek.startsWith(it) }) {
                            skipGroupDepth = depth
                        }
                    }
                }
                '}' -> {
                    if (skipGroupDepth == depth) skipGroupDepth = 0
                    depth = (depth - 1).coerceAtLeast(0)
                    i++
                }
                '\\' -> {
                    i++
                    if (i >= text.length) break
                    val next = text[i]
                    if (skipGroupDepth > 0) {
                        i++
                        continue
                    }
                    when (next) {
                        '\\', '{', '}' -> {
                            out.append(next)
                            i++
                        }
                        '\'' -> {
                            if (i + 2 < text.length) {
                                val b = text.substring(i + 1, i + 3).toIntOrNull(16)
                                if (b != null) out.append(byteArrayOf(b.toByte()).toString(win1254))
                                i += 3
                            } else i++
                        }
                        '\n', '\r' -> {
                            out.append('\n')
                            i++
                        }
                        else -> {
                            val wordStart = i
                            while (i < text.length && text[i].isLetter()) i++
                            val word = text.substring(wordStart, i)
                            val paramStart = i
                            if (i < text.length && (text[i] == '-' || text[i].isDigit())) {
                                if (text[i] == '-') i++
                                while (i < text.length && text[i].isDigit()) i++
                            }
                            val param = text.substring(paramStart, i)
                            if (i < text.length && text[i] == ' ') i++

                            when (word) {
                                "par", "line" -> out.append('\n')
                                "tab" -> out.append("    ")
                                "u" -> {
                                    val code = param.toIntOrNull()
                                    if (code != null) {
                                        val unsigned = if (code < 0) code + 65536 else code
                                        out.append(unsigned.toChar())
                                        if (i < text.length && text[i] == '?') i++
                                    }
                                }
                            }
                        }
                    }
                }
                '\r', '\n' -> i++
                else -> {
                    if (skipGroupDepth == 0) out.append(ch)
                    i++
                }
            }
        }

        val blocks = out.toString()
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { DocumentBlock.Paragraph(it) }
            .ifEmpty { listOf(DocumentBlock.Paragraph("(Boş RTF belgesi)")) }

        return ParsedDocument(title = title, sections = listOf(DocumentSection(title = title, blocks = blocks)))
    }

    private fun parseDelimited(bytes: ByteArray, title: String, isTsv: Boolean): ParsedDocument {
        val content = decodeSmartText(bytes)
        val nonEmptyLines = content.lines().filter { it.isNotBlank() }
        if (nonEmptyLines.isEmpty()) {
            return ParsedDocument(title, listOf(DocumentSection(title, blocks = listOf(DocumentBlock.Paragraph("(Boş tablo)")))))
        }

        val delimiter = if (isTsv) {
            '\t'
        } else {
            val firstLine = nonEmptyLines.first()
            if (firstLine.count { it == ';' } > firstLine.count { it == ',' }) ';' else ','
        }

        val rows = nonEmptyLines.map { parseCsvLine(it, delimiter) }
        val blocks = listOf(
            DocumentBlock.Heading(title, 1),
            DocumentBlock.TableBlock(rows, hasHeaderRow = true)
        )
        return ParsedDocument(
            title = title,
            sections = listOf(
                DocumentSection(
                    title = title,
                    isLandscapeSlide = (rows.maxOfOrNull { it.size } ?: 0) > 6,
                    blocks = blocks
                )
            )
        )
    }

    private fun parseCsvLine(line: String, delimiter: Char): List<String> {
        val result = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < line.length && line[i + 1] == '"') {
                        cur.append('"')
                        i++
                    } else inQuotes = false
                } else cur.append(ch)
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    delimiter -> {
                        result.add(cur.toString().trim())
                        cur.clear()
                    }
                    else -> cur.append(ch)
                }
            }
            i++
        }
        result.add(cur.toString().trim())
        return result
    }

    private fun parseHtml(bytes: ByteArray, title: String): ParsedDocument {
        val html = decodeSmartText(bytes)
            .replace(Regex("(?is)<script.*?</script>"), "")
            .replace(Regex("(?is)<style.*?</style>"), "")
            .replace(Regex("(?i)<(br|p|div|li|tr|h[1-6])[^>]*>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")

        val blocks = html.lines()
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .map { DocumentBlock.Paragraph(it) }
            .ifEmpty { listOf(DocumentBlock.Paragraph("(Boş HTML belgesi)")) }

        return ParsedDocument(title, listOf(DocumentSection(title, blocks = blocks)))
    }

    private fun parsePlainText(bytes: ByteArray, title: String): ParsedDocument {
        val text = decodeSmartText(bytes)
        val blocks = text.lines().mapNotNull { rawLine ->
            val line = rawLine.trimEnd()
            if (line.isBlank()) null
            else if (line.startsWith("# ")) DocumentBlock.Heading(line.removePrefix("# ").trim(), 1)
            else if (line.startsWith("## ")) DocumentBlock.Heading(line.removePrefix("## ").trim(), 2)
            else if (line.startsWith("- ") || line.startsWith("* ")) DocumentBlock.BulletItem(line.drop(2).trim())
            else DocumentBlock.Paragraph(line)
        }.ifEmpty { listOf(DocumentBlock.Paragraph("(Boş metin dosyası)")) }

        return ParsedDocument(title, listOf(DocumentSection(title, blocks = blocks)))
    }

    private fun decodeSmartText(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        val utf8 = String(bytes, Charsets.UTF_8)
        return if (utf8.contains('\uFFFD')) String(bytes, win1254) else utf8
    }

    private fun parseRels(xmlBytes: ByteArray, targetMap: MutableMap<String, String>) {
        val dom = parseXml(xmlBytes) ?: return
        for (rel in findAllByLocalName(dom.documentElement, "Relationship")) {
            val id = getAttrLocal(rel, "Id")
            val target = getAttrLocal(rel, "Target")
            if (id != null && target != null) targetMap[id] = target
        }
    }

    private fun localName(el: Element): String = el.localName ?: el.tagName.substringAfter(':')

    private fun childElements(parent: Element): List<Element> {
        val out = mutableListOf<Element>()
        val list = parent.childNodes
        for (i in 0 until list.length) {
            val n = list.item(i)
            if (n.nodeType == Node.ELEMENT_NODE) out.add(n as Element)
        }
        return out
    }

    private fun findAllByLocalName(root: Element, name: String): List<Element> {
        val out = mutableListOf<Element>()
        val list = root.getElementsByTagName("*")
        for (i in 0 until list.length) {
            val el = list.item(i) as? Element ?: continue
            if (localName(el) == name) out.add(el)
        }
        return out
    }

    private fun findFirstByLocalName(root: Element, name: String): Element? {
        val list = root.getElementsByTagName("*")
        for (i in 0 until list.length) {
            val el = list.item(i) as? Element ?: continue
            if (localName(el) == name) return el
        }
        return null
    }

    private fun getAttrLocal(el: Element, localAttrName: String): String? {
        val attrs = el.attributes
        for (i in 0 until attrs.length) {
            val a = attrs.item(i)
            val name = a.localName ?: a.nodeName.substringAfter(':')
            if (name == localAttrName) return a.nodeValue
        }
        return null
    }

    private fun extractTrailingNumber(name: String): Int {
        val digits = Regex("(\\d+)\\.xml$").find(name)?.groupValues?.getOrNull(1)
        return digits?.toIntOrNull() ?: Int.MAX_VALUE
    }
}
