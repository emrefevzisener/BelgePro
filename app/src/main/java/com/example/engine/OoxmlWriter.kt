package com.example.engine

import com.example.model.DocumentBlock
import com.example.model.ExtractedImageElement
import com.example.model.ExtractedPdfPage
import com.example.model.ExtractedTextLine
import com.example.model.ParsedDocument
import com.example.model.TextAlignment
import com.example.model.TextSpan
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.ceil

/**
 * Pure-Kotlin high-fidelity Microsoft OOXML & Data Generator.
 * Produces 100% schema-compliant, immediately editable Word (.docx), Excel (.xlsx),
 * and PowerPoint (.pptx) packages (zero repair dialogs in Microsoft Office on Windows,
 * macOS, and Android) while preserving source font families, typography, alignments,
 * tables, exact aspect-ratio images, and spatial coordinates.
 */
object OoxmlWriter {

    private const val EMU_PER_POINT = 12700L

    private fun isoNow(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date())
    }

    private fun escapeXml(input: String): String {
        val sb = StringBuilder(input.length + 16)
        for (ch in input) {
            val code = ch.code
            if (code < 0x20 && code != 0x09 && code != 0x0A && code != 0x0D) continue
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun ZipOutputStream.writeTextEntry(path: String, content: String) {
        putNextEntry(ZipEntry(path))
        write(content.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun ZipOutputStream.writeBinaryEntry(path: String, bytes: ByteArray) {
        putNextEntry(ZipEntry(path))
        write(bytes)
        closeEntry()
    }

    private fun wordAlignXml(alignment: TextAlignment): String {
        return when (alignment) {
            TextAlignment.CENTER -> "<w:jc w:val=\"center\"/>"
            TextAlignment.RIGHT -> "<w:jc w:val=\"right\"/>"
            TextAlignment.JUSTIFY -> "<w:jc w:val=\"both\"/>"
            TextAlignment.LEFT -> "<w:jc w:val=\"left\"/>"
        }
    }

    private fun pptAlignAttr(alignment: TextAlignment): String {
        return when (alignment) {
            TextAlignment.CENTER -> "ctr"
            TextAlignment.RIGHT -> "r"
            TextAlignment.JUSTIFY -> "just"
            TextAlignment.LEFT -> "l"
        }
    }

    private fun sanitizeFontFamily(font: String?): String {
        val cleaned = font?.trim().orEmpty()
        return if (cleaned.isNotEmpty() && cleaned.length <= 40) cleaned else "Calibri"
    }

    private fun sanitizeHexColor(hex: String?, fallback: String? = null): String? {
        val raw = hex?.trim()?.removePrefix("#")?.uppercase(Locale.US)
        if (raw != null && raw.length == 6 && raw.all { it in '0'..'9' || it in 'A'..'F' }) {
            return raw
        }
        return fallback
    }

    private sealed interface DocxFlowItem {
        val sortY: Float

        data class LineItem(override val sortY: Float, val line: ExtractedTextLine) : DocxFlowItem
        data class TableItem(override val sortY: Float, val rows: List<List<String>>) : DocxFlowItem
        data class ImageItem(override val sortY: Float, val image: ExtractedImageElement) : DocxFlowItem
    }

    private data class MediaPart(
        val fileName: String,
        val rId: String,
        val bytes: ByteArray
    )

    // =========================================================================
    // 1A. EDITABLE WORD (.docx) FROM PDF / OCR / CROSS-FORMAT PAGES
    // =========================================================================
    fun writeEditableDocx(
        title: String,
        pages: List<ExtractedPdfPage>,
        pageImages: Map<Int, ByteArray>,
        includeVisuals: Boolean,
        outputFile: File
    ) {
        val safePages = pages.ifEmpty { listOf(ExtractedPdfPage(1, emptyList(), true)) }
        val mediaParts = mutableListOf<MediaPart>()
        var relCounter = 4 // rId1=styles, rId2=settings, rId3=fontTable
        var drawingId = 1

        val firstPage = safePages.first()
        val pgW = (firstPage.pageWidthPt * 20f).toInt().coerceIn(7200, 24000)
        val pgH = (firstPage.pageHeightPt * 20f).toInt().coerceIn(7200, 30000)
        val marginTwips = 1080 // 0.75 inch
        val usableWidthPt = ((pgW - marginTwips * 2) / 20f).coerceAtLeast(300f)
        val usableHeightPt = ((pgH - marginTwips * 2) / 20f).coerceAtLeast(400f)
        val usableWidthEmu = (usableWidthPt * EMU_PER_POINT).toLong()
        val usableHeightEmu = (usableHeightPt * EMU_PER_POINT).toLong()

        val body = StringBuilder()

        safePages.forEachIndexed { pageIdx, page ->
            if (pageIdx > 0) {
                body.append("    <w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>\n")
            }

            // Build reading-order flow interleaving text, tables, AND extracted source images!
            val flowItems = mutableListOf<DocxFlowItem>()
            var i = 0
            while (i < page.lines.size) {
                val line = page.lines[i]
                if (line.cells.size >= 2 && i + 1 < page.lines.size && page.lines[i + 1].cells.size >= 2) {
                    val startY = line.topNorm
                    val tableRows = mutableListOf<List<String>>()
                    while (i < page.lines.size && page.lines[i].cells.size >= 2) {
                        tableRows.add(page.lines[i].cells)
                        i++
                    }
                    flowItems.add(DocxFlowItem.TableItem(startY, tableRows))
                } else {
                    flowItems.add(DocxFlowItem.LineItem(line.topNorm, line))
                    i++
                }
            }
            page.images.forEach { img ->
                flowItems.add(DocxFlowItem.ImageItem(img.topNorm, img))
            }
            flowItems.sortBy { it.sortY }

            val baseLeftNorm = page.lines.minOfOrNull { it.leftNorm }?.coerceIn(0.03f, 0.25f) ?: 0.08f

            if (flowItems.isNotEmpty()) {
                for (item in flowItems) {
                    when (item) {
                        is DocxFlowItem.TableItem -> {
                            body.append(buildWordTableXml(item.rows, hasHeader = true))
                        }

                        is DocxFlowItem.LineItem -> {
                            val line = item.line
                            val halfPoints = (line.fontSize * 2f).toInt().coerceIn(16, 72)
                            val fontName = sanitizeFontFamily(line.fontFamily)
                            val extraIndentTwips = if (line.alignment == TextAlignment.LEFT) {
                                (((line.leftNorm - baseLeftNorm).coerceAtLeast(0f)) * page.pageWidthPt * 20f).toInt().coerceIn(0, 4200)
                            } else 0
                            val spaceBeforeTwips = (line.spaceBeforeNorm * page.pageHeightPt * 20f).toInt().coerceIn(40, 560)

                            body.append("    <w:p>\n      <w:pPr>\n")
                            if (line.isHeading) {
                                body.append("        <w:pStyle w:val=\"Heading1\"/>\n")
                            }
                            body.append("        ${wordAlignXml(line.alignment)}\n")
                            body.append("        <w:spacing w:before=\"$spaceBeforeTwips\" w:after=\"80\"/>\n")
                            if (extraIndentTwips > 120) {
                                body.append("        <w:ind w:left=\"$extraIndentTwips\"/>\n")
                            }
                            body.append("      </w:pPr>\n")

                            body.append("      <w:r>\n        <w:rPr>\n")
                            body.append("          <w:rFonts w:ascii=\"${escapeXml(fontName)}\" w:hAnsi=\"${escapeXml(fontName)}\" w:cs=\"${escapeXml(fontName)}\"/>\n")
                            if (line.isBold || line.isHeading) body.append("          <w:b/>\n")
                            if (line.isItalic) body.append("          <w:i/>\n")
                            if (line.isUnderline) body.append("          <w:u w:val=\"single\"/>\n")
                            body.append("          <w:sz w:val=\"$halfPoints\"/><w:szCs w:val=\"$halfPoints\"/>\n")
                            sanitizeHexColor(line.colorHex)?.let { hex ->
                                body.append("          <w:color w:val=\"$hex\"/>\n")
                            }
                            body.append("        </w:rPr>\n")
                            body.append("        <w:t xml:space=\"preserve\">${escapeXml(line.text)}</w:t>\n")
                            body.append("      </w:r>\n    </w:p>\n")
                        }

                        is DocxFlowItem.ImageItem -> {
                            val img = item.image
                            val meta = ImageMetaHelper.readMeta(img.bytes, img.extension)
                            val wPx = if (img.widthPx > 0) img.widthPx else meta.widthPx
                            val hPx = if (img.heightPx > 0) img.heightPx else meta.heightPx
                            val rId = "rId${relCounter++}"
                            val fileName = "fig_${page.pageNumber}_$drawingId.${meta.extension}"
                            mediaParts.add(MediaPart(fileName, rId, img.bytes))

                            // Preserve proportional source width and exact aspect ratio
                            val targetW = (img.widthNorm.coerceIn(0.15f, 1.0f) * usableWidthEmu).toLong()
                            val maxH = (usableHeightEmu * 0.72).toLong()
                            val (cx, cy) = ImageMetaHelper.fitAspectEmu(wPx, hPx, targetW, maxH)

                            val centerNorm = img.leftNorm + img.widthNorm / 2f
                            val imgAlign = when {
                                img.widthNorm > 0.70f -> TextAlignment.CENTER
                                centerNorm < 0.38f -> TextAlignment.LEFT
                                centerNorm > 0.62f -> TextAlignment.RIGHT
                                else -> TextAlignment.CENTER
                            }
                            body.append(buildDocxImageParagraph(drawingId++, rId, fileName, cx, cy, imgAlign))
                        }
                    }
                }
            }

            // Optional full-page reference image (or fallback if page has neither text nor extracted figures)
            val fullPageBytes = pageImages[page.pageNumber]
            if (fullPageBytes != null && (includeVisuals || (page.lines.isEmpty() && page.images.isEmpty()))) {
                val meta = ImageMetaHelper.readMeta(fullPageBytes, "jpg")
                val rId = "rId${relCounter++}"
                val fileName = "page_${page.pageNumber}.${meta.extension}"
                mediaParts.add(MediaPart(fileName, rId, fullPageBytes))
                val (cx, cy) = ImageMetaHelper.fitAspectEmu(
                    meta.widthPx,
                    meta.heightPx,
                    usableWidthEmu,
                    (usableHeightEmu * 0.85).toLong()
                )
                body.append(buildDocxImageParagraph(drawingId++, rId, fileName, cx, cy, TextAlignment.CENTER))
            } else if (flowItems.isEmpty()) {
                body.append("    <w:p><w:pPr><w:pStyle w:val=\"Heading2\"/></w:pPr>")
                body.append("<w:r><w:t xml:space=\"preserve\">Sayfa ${page.pageNumber}</w:t></w:r></w:p>\n")
            }
        }

        writeDocxPackage(title, body.toString(), pgW, pgH, marginTwips, mediaParts, outputFile)
    }

    // =========================================================================
    // 1B. EDITABLE WORD (.docx) DIRECTLY FROM PARSED OFFICE DOCUMENT
    // =========================================================================
    fun writeEditableDocxFromParsedDocument(
        doc: ParsedDocument,
        outputFile: File
    ) {
        val mediaParts = mutableListOf<MediaPart>()
        var relCounter = 4 // rId1=styles, rId2=settings, rId3=fontTable
        var drawingId = 1
        val body = StringBuilder()

        val firstSec = doc.sections.firstOrNull()
        val pgW = ((firstSec?.pageWidthPt ?: 595f) * 20f).toInt().coerceIn(7200, 24000)
        val pgH = ((firstSec?.pageHeightPt ?: 842f) * 20f).toInt().coerceIn(7200, 30000)
        val marginTwips = 1080
        val usableWidthEmu = (((pgW - marginTwips * 2) / 20f).coerceAtLeast(300f) * EMU_PER_POINT).toLong()
        val usableHeightEmu = (((pgH - marginTwips * 2) / 20f).coerceAtLeast(400f) * EMU_PER_POINT).toLong()

        doc.sections.forEachIndexed { secIdx, section ->
            if (secIdx > 0) {
                body.append("    <w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>\n")
            }
            for (block in section.blocks) {
                when (block) {
                    is DocumentBlock.Heading -> {
                        val styleId = if (block.level <= 1) "Heading1" else "Heading2"
                        body.append("    <w:p><w:pPr><w:pStyle w:val=\"$styleId\"/>${wordAlignXml(block.alignment)}</w:pPr>")
                        if (block.spans.isNotEmpty()) {
                            body.append(buildSpansXml(block.spans, defaultBold = true, defaultFont = block.fontFamily))
                        } else {
                            val fontName = sanitizeFontFamily(block.fontFamily)
                            body.append("<w:r><w:rPr><w:rFonts w:ascii=\"${escapeXml(fontName)}\" w:hAnsi=\"${escapeXml(fontName)}\" w:cs=\"${escapeXml(fontName)}\"/><w:b/>")
                            sanitizeHexColor(block.colorHex)?.let { body.append("<w:color w:val=\"$it\"/>") }
                            body.append("</w:rPr><w:t xml:space=\"preserve\">${escapeXml(block.text)}</w:t></w:r>")
                        }
                        body.append("</w:p>\n")
                    }

                    is DocumentBlock.Paragraph -> {
                        val indentTwips = (block.leftIndentPt * 20f).toInt()
                        val spaceBeforeTwips = (block.spaceBeforePt * 20f).toInt().coerceAtLeast(40)
                        body.append("    <w:p><w:pPr>${wordAlignXml(block.alignment)}")
                        body.append("<w:spacing w:before=\"$spaceBeforeTwips\" w:after=\"100\"/>")
                        if (indentTwips > 0) body.append("<w:ind w:left=\"$indentTwips\"/>")
                        body.append("</w:pPr>")
                        if (block.spans.isNotEmpty()) {
                            body.append(buildSpansXml(block.spans, defaultBold = false, defaultFont = block.fontFamily))
                        } else {
                            val hp = (block.fontSizePt * 2f).toInt().coerceIn(16, 72)
                            val fontName = sanitizeFontFamily(block.fontFamily)
                            body.append("<w:r><w:rPr>")
                            body.append("<w:rFonts w:ascii=\"${escapeXml(fontName)}\" w:hAnsi=\"${escapeXml(fontName)}\" w:cs=\"${escapeXml(fontName)}\"/>")
                            if (block.isBold) body.append("<w:b/>")
                            if (block.isItalic) body.append("<w:i/>")
                            if (block.isUnderline) body.append("<w:u w:val=\"single\"/>")
                            body.append("<w:sz w:val=\"$hp\"/><w:szCs w:val=\"$hp\"/>")
                            sanitizeHexColor(block.colorHex)?.let { body.append("<w:color w:val=\"$it\"/>") }
                            body.append("</w:rPr><w:t xml:space=\"preserve\">${escapeXml(block.text)}</w:t></w:r>")
                        }
                        body.append("</w:p>\n")
                    }

                    is DocumentBlock.BulletItem -> {
                        val indent = 360 + block.level * 280
                        body.append("    <w:p><w:pPr><w:ind w:left=\"$indent\"/></w:pPr>")
                        if (block.spans.isNotEmpty()) {
                            body.append("<w:r><w:t xml:space=\"preserve\">•  </w:t></w:r>")
                            body.append(buildSpansXml(block.spans, defaultBold = false, defaultFont = null))
                        } else {
                            body.append("<w:r><w:t xml:space=\"preserve\">•  ${escapeXml(block.text)}</w:t></w:r>")
                        }
                        body.append("</w:p>\n")
                    }

                    is DocumentBlock.TableBlock -> {
                        body.append(buildWordTableXml(block.rows, block.hasHeaderRow))
                    }

                    is DocumentBlock.ImageBlock -> {
                        val meta = ImageMetaHelper.readMeta(block.bytes, block.extension)
                        val wPx = if (block.widthPx > 0) block.widthPx else meta.widthPx
                        val hPx = if (block.heightPx > 0) block.heightPx else meta.heightPx
                        val rId = "rId${relCounter++}"
                        val fileName = "img_$drawingId.${meta.extension}"
                        mediaParts.add(MediaPart(fileName, rId, block.bytes))
                        val (cx, cy) = ImageMetaHelper.fitAspectEmu(
                            wPx,
                            hPx,
                            (usableWidthEmu * 0.92).toLong(),
                            (usableHeightEmu * 0.65).toLong()
                        )
                        body.append(buildDocxImageParagraph(drawingId++, rId, fileName, cx, cy, TextAlignment.CENTER))
                    }
                }
            }
        }

        writeDocxPackage(doc.title, body.toString(), pgW, pgH, marginTwips, mediaParts, outputFile)
    }

    private fun buildSpansXml(spans: List<TextSpan>, defaultBold: Boolean, defaultFont: String?): String {
        val sb = StringBuilder()
        for (span in spans) {
            val fontName = sanitizeFontFamily(span.fontFamily ?: defaultFont)
            sb.append("<w:r><w:rPr>")
            sb.append("<w:rFonts w:ascii=\"${escapeXml(fontName)}\" w:hAnsi=\"${escapeXml(fontName)}\" w:cs=\"${escapeXml(fontName)}\"/>")
            if (span.isBold || defaultBold) sb.append("<w:b/>")
            if (span.isItalic) sb.append("<w:i/>")
            if (span.isUnderline) sb.append("<w:u w:val=\"single\"/>")
            span.fontSizePt?.let { pt ->
                val hp = (pt * 2f).toInt().coerceIn(14, 72)
                sb.append("<w:sz w:val=\"$hp\"/><w:szCs w:val=\"$hp\"/>")
            }
            sanitizeHexColor(span.colorHex)?.let { hex -> sb.append("<w:color w:val=\"$hex\"/>") }
            sb.append("</w:rPr><w:t xml:space=\"preserve\">${escapeXml(span.text)}</w:t></w:r>")
        }
        return sb.toString()
    }

    private fun buildWordTableXml(rows: List<List<String>>, hasHeader: Boolean): String {
        if (rows.isEmpty()) return ""
        val maxCols = (rows.maxOfOrNull { it.size } ?: 1).coerceAtLeast(1)
        val colWidth = (9600 / maxCols).coerceAtLeast(900)
        val sb = StringBuilder()
        sb.append(
            """    <w:tbl>
      <w:tblPr>
        <w:tblW w:w="9600" w:type="dxa"/>
        <w:tblBorders>
          <w:top w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
          <w:left w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
          <w:bottom w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
          <w:right w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
          <w:insideH w:val="single" w:sz="4" w:space="0" w:color="E2E8F0"/>
          <w:insideV w:val="single" w:sz="4" w:space="0" w:color="E2E8F0"/>
        </w:tblBorders>
        <w:tblCellMar>
          <w:top w:w="80" w:type="dxa"/>
          <w:left w:w="110" w:type="dxa"/>
          <w:bottom w:w="80" w:type="dxa"/>
          <w:right w:w="110" w:type="dxa"/>
        </w:tblCellMar>
      </w:tblPr>
      <w:tblGrid>
"""
        )
        repeat(maxCols) {
            sb.append("        <w:gridCol w:w=\"$colWidth\"/>\n")
        }
        sb.append("      </w:tblGrid>\n")
        rows.forEachIndexed { rIdx, row ->
            val isHdr = rIdx == 0 && hasHeader
            sb.append("      <w:tr>\n")
            for (c in 0 until maxCols) {
                val cellText = row.getOrNull(c) ?: ""
                sb.append("        <w:tc><w:tcPr><w:tcW w:w=\"$colWidth\" w:type=\"dxa\"/>")
                if (isHdr) sb.append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"EAEFF5\"/>")
                sb.append("</w:tcPr><w:p><w:r>")
                if (isHdr) sb.append("<w:rPr><w:b/></w:rPr>")
                sb.append("<w:t xml:space=\"preserve\">${escapeXml(cellText)}</w:t></w:r></w:p></w:tc>\n")
            }
            sb.append("      </w:tr>\n")
        }
        sb.append("    </w:tbl>\n    <w:p/>\n")
        return sb.toString()
    }

    private fun writeDocxPackage(
        title: String,
        bodyContent: String,
        pgW: Int,
        pgH: Int,
        marginTwips: Int,
        media: List<MediaPart>,
        outputFile: File
    ) {
        ZipOutputStream(FileOutputStream(outputFile)).use { zip ->
            zip.writeTextEntry(
                "[Content_Types].xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Default Extension="jpeg" ContentType="image/jpeg"/>
  <Default Extension="jpg" ContentType="image/jpeg"/>
  <Default Extension="png" ContentType="image/png"/>
  <Default Extension="webp" ContentType="image/webp"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
  <Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/>
  <Override PartName="/word/fontTable.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.fontTable+xml"/>
  <Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>
  <Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/>
</Types>"""
            )
            zip.writeTextEntry(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/>
</Relationships>"""
            )
            zip.writeTextEntry(
                "docProps/core.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
  xmlns:dc="http://purl.org/dc/elements/1.1/"
  xmlns:dcterms="http://purl.org/dc/terms/"
  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <dc:title>${escapeXml(title)}</dc:title>
  <dc:creator>BelgePro</dc:creator>
  <dcterms:created xsi:type="dcterms:W3CDTF">${isoNow()}</dcterms:created>
  <dcterms:modified xsi:type="dcterms:W3CDTF">${isoNow()}</dcterms:modified>
</cp:coreProperties>"""
            )
            zip.writeTextEntry(
                "docProps/app.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties">
  <Application>BelgePro</Application>
  <DocSecurity>0</DocSecurity>
</Properties>"""
            )

            val docRels = StringBuilder()
            docRels.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            docRels.append("\n<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">\n")
            docRels.append("  <Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>\n")
            docRels.append("  <Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings\" Target=\"settings.xml\"/>\n")
            docRels.append("  <Relationship Id=\"rId3\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/fontTable\" Target=\"fontTable.xml\"/>\n")
            media.forEach { part ->
                docRels.append("  <Relationship Id=\"${part.rId}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/${part.fileName}\"/>\n")
            }
            docRels.append("</Relationships>")
            zip.writeTextEntry("word/_rels/document.xml.rels", docRels.toString())

            zip.writeTextEntry(
                "word/settings.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:settings xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:zoom w:percent="100"/>
  <w:defaultTabStop w:val="720"/>
  <w:compat>
    <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>
  </w:compat>
</w:settings>"""
            )

            zip.writeTextEntry(
                "word/fontTable.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:fonts xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:font w:name="Calibri"><w:family w:val="swiss"/><w:pitch w:val="variable"/></w:font>
  <w:font w:name="Arial"><w:family w:val="swiss"/><w:pitch w:val="variable"/></w:font>
  <w:font w:name="Times New Roman"><w:family w:val="roman"/><w:pitch w:val="variable"/></w:font>
  <w:font w:name="Georgia"><w:family w:val="roman"/><w:pitch w:val="variable"/></w:font>
  <w:font w:name="Cambria"><w:family w:val="roman"/><w:pitch w:val="variable"/></w:font>
  <w:font w:name="Courier New"><w:family w:val="modern"/><w:pitch w:val="fixed"/></w:font>
  <w:font w:name="Verdana"><w:family w:val="swiss"/><w:pitch w:val="variable"/></w:font>
</w:fonts>"""
            )

            zip.writeTextEntry(
                "word/styles.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:docDefaults>
    <w:rPrDefault>
      <w:rPr>
        <w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:cs="Calibri"/>
        <w:sz w:val="22"/>
        <w:szCs w:val="22"/>
      </w:rPr>
    </w:rPrDefault>
  </w:docDefaults>
  <w:style w:type="paragraph" w:default="1" w:styleId="Normal">
    <w:name w:val="Normal"/>
    <w:pPr><w:spacing w:after="100" w:line="276" w:lineRule="auto"/></w:pPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Heading1">
    <w:name w:val="heading 1"/>
    <w:basedOn w:val="Normal"/>
    <w:pPr><w:spacing w:before="200" w:after="100"/></w:pPr>
    <w:rPr><w:b/><w:color w:val="1A233A"/><w:sz w:val="32"/></w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Heading2">
    <w:name w:val="heading 2"/>
    <w:basedOn w:val="Normal"/>
    <w:pPr><w:spacing w:before="160" w:after="80"/></w:pPr>
    <w:rPr><w:b/><w:color w:val="235AD1"/><w:sz w:val="26"/></w:rPr>
  </w:style>
</w:styles>"""
            )

            val orientAttr = if (pgW > pgH) " w:orient=\"landscape\"" else ""
            val fullDocXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
  xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
  xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
  xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
  xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
  <w:body>
$bodyContent    <w:sectPr>
      <w:pgSz w:w="$pgW" w:h="$pgH"$orientAttr/>
      <w:pgMar w:top="$marginTwips" w:right="$marginTwips" w:bottom="$marginTwips" w:left="$marginTwips"/>
    </w:sectPr>
  </w:body>
</w:document>"""
            zip.writeTextEntry("word/document.xml", fullDocXml)

            media.forEach { part ->
                zip.writeBinaryEntry("word/media/${part.fileName}", part.bytes)
            }
        }
    }

    private fun buildDocxImageParagraph(
        id: Int,
        rId: String,
        name: String,
        cx: Long,
        cy: Long,
        alignment: TextAlignment
    ): String {
        return """    <w:p>
      <w:pPr>${wordAlignXml(alignment)}<w:spacing w:before="120" w:after="120"/></w:pPr>
      <w:r>
        <w:drawing>
          <wp:inline distT="0" distB="0" distL="0" distR="0">
            <wp:extent cx="$cx" cy="$cy"/>
            <wp:effectExtent l="0" t="0" r="0" b="0"/>
            <wp:docPr id="$id" name="${escapeXml(name)}"/>
            <wp:cNvGraphicFramePr>
              <a:graphicFrameLocks xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" noChangeAspect="1"/>
            </wp:cNvGraphicFramePr>
            <a:graphic>
              <a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">
                <pic:pic>
                  <pic:nvPicPr>
                    <pic:cNvPr id="$id" name="${escapeXml(name)}"/>
                    <pic:cNvPicPr/>
                  </pic:nvPicPr>
                  <pic:blipFill>
                    <a:blip r:embed="$rId"/>
                    <a:stretch><a:fillRect/></a:stretch>
                  </pic:blipFill>
                  <pic:spPr>
                    <a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm>
                    <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
                  </pic:spPr>
                </pic:pic>
              </a:graphicData>
            </a:graphic>
          </wp:inline>
        </w:drawing>
      </w:r>
    </w:p>
"""
    }

    // =========================================================================
    // 2. EDITABLE EXCEL (.xlsx) WITH STYLED CELLS & EMBEDDED SOURCE IMAGES
    // =========================================================================
    fun writeEditableXlsx(
        title: String,
        pages: List<ExtractedPdfPage>,
        outputFile: File
    ) {
        val safePages = pages.ifEmpty { listOf(ExtractedPdfPage(1, emptyList(), true)) }
        val sharedStrings = LinkedHashMap<String, Int>()
        fun internString(s: String): Int = sharedStrings.getOrPut(s) { sharedStrings.size }

        data class SheetDrawingBundle(
            val sheetIndex1Based: Int,
            val drawingXml: String,
            val drawingRelsXml: String,
            val media: List<MediaPart>
        )

        val drawingBundles = mutableListOf<SheetDrawingBundle>()
        val sheetXmlList = mutableListOf<String>()
        var globalImgId = 1

        safePages.forEachIndexed { pageIdx, page ->
            val sheetNum = pageIdx + 1
            val sb = StringBuilder()
            sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            sb.append("\n<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"")
            sb.append(" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">\n")
            sb.append("  <sheetViews><sheetView tabSelected=\"${if (pageIdx == 0) 1 else 0}\" workbookViewId=\"0\"/></sheetViews>\n")
            sb.append("  <sheetFormatPr defaultRowHeight=\"19\"/>\n")

            val sourceLines = page.lines
            val rows: List<List<String>> = if (sourceLines.isNotEmpty()) {
                sourceLines.map { it.cells }
            } else {
                listOf(
                    listOf("Sayfa ${page.pageNumber}", "Bilgi"),
                    listOf("Görsel / Boş sayfa", "Bu sayfaya doğrudan veri girebilirsiniz")
                )
            }

            val maxCols = (rows.maxOfOrNull { it.size } ?: 1).coerceIn(1, 30)
            sb.append("  <cols>\n")
            for (c in 1..maxCols) {
                val maxLen = rows.maxOfOrNull { it.getOrNull(c - 1)?.length ?: 0 } ?: 12
                val width = (maxLen + 5).coerceIn(14, 54)
                sb.append("    <col min=\"$c\" max=\"$c\" width=\"$width\" customWidth=\"1\"/>\n")
            }
            sb.append("  </cols>\n  <sheetData>\n")

            rows.forEachIndexed { rowIdx, cells ->
                val rNum = rowIdx + 1
                val lineMeta = sourceLines.getOrNull(rowIdx)
                val maxCellLines = cells.maxOfOrNull { cell ->
                    val explicitLines = cell.count { it == '\n' } + 1
                    val wrappedLines = ceil(cell.length / 48.0).toInt().coerceAtLeast(1)
                    maxOf(explicitLines, wrappedLines)
                } ?: 1
                val rowHeight = when {
                    lineMeta?.isHeading == true -> (24f * maxCellLines).coerceAtMost(96f)
                    rowIdx == 0 -> (22f * maxCellLines).coerceAtMost(96f)
                    else -> (19f * maxCellLines).coerceAtMost(120f)
                }
                sb.append("    <row r=\"$rNum\" ht=\"${String.format(Locale.US, "%.1f", rowHeight)}\" customHeight=\"1\">\n")
                cells.forEachIndexed { colIdx, rawVal ->
                    val cellRef = "${colIndexToLetters(colIdx)}$rNum"
                    val trimmed = rawVal.trim()
                    val numeric = parseNumericCell(trimmed)
                    val styleIdx = when {
                        lineMeta?.isHeading == true -> 2
                        rowIdx == 0 -> 1
                        lineMeta?.isBold == true -> 1
                        lineMeta?.alignment == TextAlignment.CENTER -> 3
                        lineMeta?.alignment == TextAlignment.RIGHT || numeric != null -> 4
                        lineMeta?.isItalic == true -> 5
                        else -> 0
                    }
                    if (numeric != null && rowIdx > 0 && lineMeta?.isHeading != true) {
                        val numStr = if (numeric % 1.0 == 0.0 && numeric in Long.MIN_VALUE.toDouble()..Long.MAX_VALUE.toDouble()) {
                            numeric.toLong().toString()
                        } else {
                            numeric.toString()
                        }
                        sb.append("      <c r=\"$cellRef\" s=\"$styleIdx\"><v>$numStr</v></c>\n")
                    } else {
                        val sIdx = internString(trimmed)
                        sb.append("      <c r=\"$cellRef\" t=\"s\" s=\"$styleIdx\"><v>$sIdx</v></c>\n")
                    }
                }
                sb.append("    </row>\n")
            }

            sb.append("  </sheetData>\n")

            // Embed extracted source images directly into the Excel worksheet below the table rows!
            if (page.images.isNotEmpty()) {
                val mediaList = mutableListOf<MediaPart>()
                val drawingRels = StringBuilder()
                drawingRels.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                drawingRels.append("\n<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">\n")

                val wsDr = StringBuilder()
                wsDr.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
                wsDr.append("\n<xdr:wsDr xmlns:xdr=\"http://schemas.openxmlformats.org/drawingml/2006/spreadsheetDrawing\"")
                wsDr.append(" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\"")
                wsDr.append(" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">\n")

                var anchorRow = rows.size + 2
                page.images.take(6).forEachIndexed { imgIdx, img ->
                    val meta = ImageMetaHelper.readMeta(img.bytes, img.extension)
                    val wPx = if (img.widthPx > 0) img.widthPx else meta.widthPx
                    val hPx = if (img.heightPx > 0) img.heightPx else meta.heightPx
                    val rId = "rId${imgIdx + 1}"
                    val fileName = "xl_img_${sheetNum}_${globalImgId}.${meta.extension}"
                    mediaList.add(MediaPart(fileName, rId, img.bytes))
                    drawingRels.append("  <Relationship Id=\"$rId\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"../media/$fileName\"/>\n")

                    val (cx, cy) = ImageMetaHelper.fitAspectEmu(wPx, hPx, 4800000L, 3400000L)
                    wsDr.append(
                        """  <xdr:oneCellAnchor>
    <xdr:from><xdr:col>0</xdr:col><xdr:colOff>0</xdr:colOff><xdr:row>$anchorRow</xdr:row><xdr:rowOff>0</xdr:rowOff></xdr:from>
    <xdr:ext cx="$cx" cy="$cy"/>
    <xdr:pic>
      <xdr:nvPicPr>
        <xdr:cNvPr id="${globalImgId++}" name="Görsel ${imgIdx + 1}"/>
        <xdr:cNvPicPr><a:picLocks noChangeAspect="1"/></xdr:cNvPicPr>
      </xdr:nvPicPr>
      <xdr:blipFill>
        <a:blip r:embed="$rId"/>
        <a:stretch><a:fillRect/></a:stretch>
      </xdr:blipFill>
      <xdr:spPr>
        <a:xfrm><a:off x="0" y="0"/><a:ext cx="$cx" cy="$cy"/></a:xfrm>
        <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
      </xdr:spPr>
    </xdr:pic>
    <xdr:clientData/>
  </xdr:oneCellAnchor>
"""
                    )
                    // Advance anchor row past the placed image height (~240000 EMU per Excel row)
                    anchorRow += (cy / 240000L).toInt().coerceAtLeast(8) + 2
                }
                drawingRels.append("</Relationships>")
                wsDr.append("</xdr:wsDr>")
                drawingBundles.add(SheetDrawingBundle(sheetNum, wsDr.toString(), drawingRels.toString(), mediaList))
                sb.append("  <drawing r:id=\"rId1\"/>\n")
            }

            sb.append("</worksheet>")
            sheetXmlList.add(sb.toString())
        }

        val drawingBySheet = drawingBundles.associateBy { it.sheetIndex1Based }

        ZipOutputStream(FileOutputStream(outputFile)).use { zip ->
            val contentTypes = StringBuilder()
            contentTypes.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Default Extension="jpg" ContentType="image/jpeg"/>
  <Default Extension="jpeg" ContentType="image/jpeg"/>
  <Default Extension="png" ContentType="image/png"/>
  <Default Extension="webp" ContentType="image/webp"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
  <Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>
  <Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>
  <Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/>
""")
            safePages.forEachIndexed { idx, _ ->
                contentTypes.append("  <Override PartName=\"/xl/worksheets/sheet${idx + 1}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>\n")
            }
            drawingBundles.forEach { bundle ->
                contentTypes.append("  <Override PartName=\"/xl/drawings/drawing${bundle.sheetIndex1Based}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.drawing+xml\"/>\n")
            }
            contentTypes.append("</Types>")
            zip.writeTextEntry("[Content_Types].xml", contentTypes.toString())

            zip.writeTextEntry(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/>
</Relationships>"""
            )

            zip.writeTextEntry(
                "docProps/core.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
  xmlns:dc="http://purl.org/dc/elements/1.1/"
  xmlns:dcterms="http://purl.org/dc/terms/"
  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <dc:title>${escapeXml(title)}</dc:title>
  <dc:creator>BelgePro</dc:creator>
  <dcterms:created xsi:type="dcterms:W3CDTF">${isoNow()}</dcterms:created>
  <dcterms:modified xsi:type="dcterms:W3CDTF">${isoNow()}</dcterms:modified>
</cp:coreProperties>"""
            )

            zip.writeTextEntry(
                "docProps/app.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties">
  <Application>BelgePro</Application>
  <DocSecurity>0</DocSecurity>
</Properties>"""
            )

            val wbRels = StringBuilder()
            wbRels.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
""")
            safePages.forEachIndexed { idx, _ ->
                wbRels.append("  <Relationship Id=\"rId${idx + 1}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet${idx + 1}.xml\"/>\n")
            }
            wbRels.append("  <Relationship Id=\"rId${safePages.size + 1}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>\n")
            wbRels.append("  <Relationship Id=\"rId${safePages.size + 2}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings\" Target=\"sharedStrings.xml\"/>\n")
            wbRels.append("</Relationships>")
            zip.writeTextEntry("xl/_rels/workbook.xml.rels", wbRels.toString())

            val wbXml = StringBuilder()
            wbXml.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
  xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets>
""")
            safePages.forEachIndexed { idx, page ->
                wbXml.append("    <sheet name=\"Sayfa ${page.pageNumber}\" sheetId=\"${idx + 1}\" r:id=\"rId${idx + 1}\"/>\n")
            }
            wbXml.append("  </sheets>\n</workbook>")
            zip.writeTextEntry("xl/workbook.xml", wbXml.toString())

            zip.writeTextEntry(
                "xl/styles.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <fonts count="4">
    <font><sz val="11"/><color rgb="FF1F2937"/><name val="Calibri"/></font>
    <font><b/><sz val="11"/><color rgb="FF1A233A"/><name val="Calibri"/></font>
    <font><b/><sz val="13"/><color rgb="FF1A233A"/><name val="Calibri"/></font>
    <font><i/><sz val="11"/><color rgb="FF374151"/><name val="Calibri"/></font>
  </fonts>
  <fills count="3">
    <fill><patternFill patternType="none"/></fill>
    <fill><patternFill patternType="gray125"/></fill>
    <fill><patternFill patternType="solid"><fgColor rgb="FFEAF2EE"/></patternFill></fill>
  </fills>
  <borders count="3">
    <border><left/><right/><top/><bottom/><diagonal/></border>
    <border>
      <left style="thin"><color rgb="FFE2E8F0"/></left>
      <right style="thin"><color rgb="FFE2E8F0"/></right>
      <top style="thin"><color rgb="FFE2E8F0"/></top>
      <bottom style="thin"><color rgb="FFE2E8F0"/></bottom>
      <diagonal/>
    </border>
    <border>
      <left style="thin"><color rgb="FFD0D7DE"/></left>
      <right style="thin"><color rgb="FFD0D7DE"/></right>
      <top style="thin"><color rgb="FFD0D7DE"/></top>
      <bottom style="medium"><color rgb="FF16804D"/></bottom>
      <diagonal/>
    </border>
  </borders>
  <cellStyleXfs count="1">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
  </cellStyleXfs>
  <cellXfs count="6">
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyFont="1" applyBorder="1" applyAlignment="1"><alignment vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="1" fillId="2" borderId="2" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1"><alignment vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="2" fillId="0" borderId="0" xfId="0" applyFont="1" applyAlignment="1"><alignment vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyFont="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyFont="1" applyBorder="1" applyAlignment="1"><alignment horizontal="right" vertical="center" wrapText="1"/></xf>
    <xf numFmtId="0" fontId="3" fillId="0" borderId="1" xfId="0" applyFont="1" applyBorder="1" applyAlignment="1"><alignment vertical="center" wrapText="1"/></xf>
  </cellXfs>
</styleSheet>"""
            )

            val sst = StringBuilder()
            sst.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            sst.append("\n<sst xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" count=\"${sharedStrings.size}\" uniqueCount=\"${sharedStrings.size}\">\n")
            sharedStrings.keys.forEach { str ->
                sst.append("  <si><t xml:space=\"preserve\">${escapeXml(str)}</t></si>\n")
            }
            sst.append("</sst>")
            zip.writeTextEntry("xl/sharedStrings.xml", sst.toString())

            sheetXmlList.forEachIndexed { idx, xml ->
                val sheetNum = idx + 1
                zip.writeTextEntry("xl/worksheets/sheet$sheetNum.xml", xml)
                drawingBySheet[sheetNum]?.let { bundle ->
                    zip.writeTextEntry(
                        "xl/worksheets/_rels/sheet$sheetNum.xml.rels",
                        """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/drawing" Target="../drawings/drawing$sheetNum.xml"/>
</Relationships>"""
                    )
                    zip.writeTextEntry("xl/drawings/drawing$sheetNum.xml", bundle.drawingXml)
                    zip.writeTextEntry("xl/drawings/_rels/drawing$sheetNum.xml.rels", bundle.drawingRelsXml)
                    bundle.media.forEach { part ->
                        zip.writeBinaryEntry("xl/media/${part.fileName}", part.bytes)
                    }
                }
            }
        }
    }

    private fun colIndexToLetters(index: Int): String {
        var n = index + 1
        val sb = StringBuilder()
        while (n > 0) {
            val rem = (n - 1) % 26
            sb.insert(0, ('A'.code + rem).toChar())
            n = (n - 1) / 26
        }
        return sb.toString()
    }

    private fun parseNumericCell(value: String): Double? {
        if (value.isEmpty() || value.length > 18) return null
        val normalized = value.replace(" ", "")
        normalized.toDoubleOrNull()?.let { return it }
        if (Regex("""^-?\d{1,3}(\.\d{3})*,\d+$""").matches(normalized)) {
            return normalized.replace(".", "").replace(",", ".").toDoubleOrNull()
        }
        if (Regex("""^-?\d+,\d+$""").matches(normalized)) {
            return normalized.replace(",", ".").toDoubleOrNull()
        }
        return null
    }

    // =========================================================================
    // 3. EDITABLE POWERPOINT (.pptx) WITH EXACT SOURCE LAYOUT, IMAGES & TABLES
    // =========================================================================
    fun writeEditablePptx(
        title: String,
        pages: List<ExtractedPdfPage>,
        pageImages: Map<Int, ByteArray>,
        includeVisuals: Boolean,
        outputFile: File
    ) {
        val safePages = pages.ifEmpty { listOf(ExtractedPdfPage(1, emptyList(), true)) }
        val firstPage = safePages.first()
        val isPortrait = firstPage.pageHeightPt > firstPage.pageWidthPt * 1.05f
        val slideCx = if (isPortrait) 6858000L else 12192000L
        val slideCy = if (isPortrait) 9702800L else 6858000L

        ZipOutputStream(FileOutputStream(outputFile)).use { zip ->
            val ct = StringBuilder()
            ct.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Default Extension="jpg" ContentType="image/jpeg"/>
  <Default Extension="jpeg" ContentType="image/jpeg"/>
  <Default Extension="png" ContentType="image/png"/>
  <Default Extension="webp" ContentType="image/webp"/>
  <Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>
  <Override PartName="/ppt/presProps.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presProps+xml"/>
  <Override PartName="/ppt/viewProps.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.viewProps+xml"/>
  <Override PartName="/ppt/tableStyles.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.tableStyles+xml"/>
  <Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>
  <Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>
  <Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>
  <Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>
  <Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/>
""")
            safePages.forEachIndexed { idx, _ ->
                ct.append("  <Override PartName=\"/ppt/slides/slide${idx + 1}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.presentationml.slide+xml\"/>\n")
            }
            ct.append("</Types>")
            zip.writeTextEntry("[Content_Types].xml", ct.toString())

            zip.writeTextEntry(
                "_rels/.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/>
</Relationships>"""
            )

            zip.writeTextEntry(
                "docProps/core.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
  xmlns:dc="http://purl.org/dc/elements/1.1/"
  xmlns:dcterms="http://purl.org/dc/terms/"
  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <dc:title>${escapeXml(title)}</dc:title>
  <dc:creator>BelgePro</dc:creator>
  <dcterms:created xsi:type="dcterms:W3CDTF">${isoNow()}</dcterms:created>
  <dcterms:modified xsi:type="dcterms:W3CDTF">${isoNow()}</dcterms:modified>
</cp:coreProperties>"""
            )

            zip.writeTextEntry(
                "docProps/app.xml",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties">
  <Application>BelgePro</Application>
  <Slides>${safePages.size}</Slides>
</Properties>"""
            )

            val presRels = StringBuilder()
            presRels.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/presProps" Target="presProps.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/viewProps" Target="viewProps.xml"/>
  <Relationship Id="rId4" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/tableStyles" Target="tableStyles.xml"/>
""")
            safePages.forEachIndexed { idx, _ ->
                presRels.append("  <Relationship Id=\"rId${idx + 5}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide\" Target=\"slides/slide${idx + 1}.xml\"/>\n")
            }
            presRels.append("</Relationships>")
            zip.writeTextEntry("ppt/_rels/presentation.xml.rels", presRels.toString())

            val presXml = StringBuilder()
            presXml.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
  xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
  xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst>
  <p:sldIdLst>
""")
            safePages.forEachIndexed { idx, _ ->
                presXml.append("    <p:sldId id=\"${256 + idx}\" r:id=\"rId${idx + 5}\"/>\n")
            }
            presXml.append("""  </p:sldIdLst>
  <p:sldSz cx="$slideCx" cy="$slideCy"/>
  <p:notesSz cx="6858000" cy="9144000"/>
</p:presentation>""")
            zip.writeTextEntry("ppt/presentation.xml", presXml.toString())

            zip.writeTextEntry("ppt/presProps.xml", PPTX_PRES_PROPS_XML)
            zip.writeTextEntry("ppt/viewProps.xml", PPTX_VIEW_PROPS_XML)
            zip.writeTextEntry("ppt/tableStyles.xml", PPTX_TABLE_STYLES_XML)
            zip.writeTextEntry("ppt/theme/theme1.xml", PPTX_THEME_XML)
            zip.writeTextEntry(
                "ppt/slideMasters/_rels/slideMaster1.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="../theme/theme1.xml"/>
</Relationships>"""
            )
            zip.writeTextEntry("ppt/slideMasters/slideMaster1.xml", PPTX_SLIDE_MASTER_XML)
            zip.writeTextEntry(
                "ppt/slideLayouts/_rels/slideLayout1.xml.rels",
                """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
</Relationships>"""
            )
            zip.writeTextEntry("ppt/slideLayouts/slideLayout1.xml", PPTX_SLIDE_LAYOUT_XML)

            safePages.forEachIndexed { idx, page ->
                val slideNum = idx + 1
                val slideRels = StringBuilder()
                slideRels.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
""")
                var relIdx = 2
                val slideMedia = mutableListOf<Pair<ExtractedImageElement, MediaPart>>()
                page.images.take(10).forEachIndexed { imgIdx, img ->
                    val meta = ImageMetaHelper.readMeta(img.bytes, img.extension)
                    val rId = "rId${relIdx++}"
                    val fileName = "slide_${slideNum}_fig_${imgIdx + 1}.${meta.extension}"
                    val part = MediaPart(fileName, rId, img.bytes)
                    slideMedia.add(img to part)
                    slideRels.append("  <Relationship Id=\"$rId\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"../media/$fileName\"/>\n")
                }

                val fullPageBytes = pageImages[page.pageNumber]
                val embedFullPage = fullPageBytes != null && (includeVisuals || (page.lines.isEmpty() && page.images.isEmpty()))
                var fullPagePart: MediaPart? = null
                if (embedFullPage && fullPageBytes != null) {
                    val meta = ImageMetaHelper.readMeta(fullPageBytes, "jpg")
                    val rId = "rId${relIdx++}"
                    val fileName = "slide_${slideNum}_full.${meta.extension}"
                    fullPagePart = MediaPart(fileName, rId, fullPageBytes)
                    slideRels.append("  <Relationship Id=\"$rId\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"../media/$fileName\"/>\n")
                }

                slideRels.append("</Relationships>")
                zip.writeTextEntry("ppt/slides/_rels/slide$slideNum.xml.rels", slideRels.toString())

                val slideXml = buildPositionedSlideXml(
                    title = title,
                    page = page,
                    slideMedia = slideMedia,
                    fullPageMedia = fullPagePart,
                    slideNum = slideNum,
                    slideCx = slideCx,
                    slideCy = slideCy
                )
                zip.writeTextEntry("ppt/slides/slide$slideNum.xml", slideXml)

                slideMedia.forEach { (_, part) ->
                    zip.writeBinaryEntry("ppt/media/${part.fileName}", part.bytes)
                }
                fullPagePart?.let { part ->
                    zip.writeBinaryEntry("ppt/media/${part.fileName}", part.bytes)
                }
            }
        }
    }

    private fun buildPositionedSlideXml(
        title: String,
        page: ExtractedPdfPage,
        slideMedia: List<Pair<ExtractedImageElement, MediaPart>>,
        fullPageMedia: MediaPart?,
        slideNum: Int,
        slideCx: Long,
        slideCy: Long
    ): String {
        val shapesXml = StringBuilder()
        var shapeId = 2

        val hasFullPreviewSidebar = fullPageMedia != null && page.lines.isNotEmpty()
        val contentW = if (hasFullPreviewSidebar) (slideCx * 0.60).toLong() else slideCx

        // 1. Place extracted/cropped source images at their exact proportional coordinates (behind text)
        slideMedia.forEachIndexed { idx, (img, part) ->
            val meta = ImageMetaHelper.readMeta(img.bytes, img.extension)
            val wPx = if (img.widthPx > 0) img.widthPx else meta.widthPx
            val hPx = if (img.heightPx > 0) img.heightPx else meta.heightPx

            val boxX = (img.leftNorm * contentW).toLong().coerceIn(80000L, (contentW - 400000L).coerceAtLeast(80000L))
            val boxY = (img.topNorm * slideCy).toLong().coerceIn(80000L, (slideCy - 400000L).coerceAtLeast(80000L))
            val boxW = (img.widthNorm * contentW).toLong().coerceIn(320000L, (contentW - boxX - 60000L).coerceAtLeast(320000L))
            val boxH = (img.heightNorm * slideCy).toLong().coerceIn(320000L, (slideCy - boxY - 60000L).coerceAtLeast(320000L))

            val (cx, cy) = ImageMetaHelper.fitAspectEmu(wPx, hPx, boxW, boxH)
            val x = boxX + (boxW - cx) / 2L
            val y = boxY + (boxH - cy) / 2L

            shapesXml.append(
                buildSlidePicXml(
                    id = shapeId++,
                    name = "Görsel ${idx + 1}",
                    rId = part.rId,
                    x = x,
                    y = y,
                    cx = cx,
                    cy = cy
                )
            )
        }

        // 2. Place editable text boxes AND native editable PowerPoint tables at exact source positions
        if (page.lines.isEmpty() && slideMedia.isEmpty() && fullPageMedia == null) {
            shapesXml.append(
                buildTextShapeXml(
                    id = shapeId++,
                    name = "Başlık",
                    x = 450000L,
                    y = 420000L,
                    cx = contentW - 900000L,
                    cy = 820000L,
                    text = "$title - Sayfa $slideNum",
                    fontSizeHundredthsPt = 2400,
                    isBold = true,
                    isItalic = false,
                    isUnderline = false,
                    colorHex = "1A233A",
                    fontFamily = "Calibri",
                    alignment = TextAlignment.LEFT
                )
            )
        } else {
            var i = 0
            val maxLines = page.lines.size.coerceAtMost(48)
            while (i < maxLines) {
                val line = page.lines[i]
                if (line.cells.size >= 2 && i + 1 < maxLines && page.lines[i + 1].cells.size >= 2) {
                    val startLine = line
                    val tblRows = mutableListOf<List<String>>()
                    var lastLine = line
                    while (i < maxLines && page.lines[i].cells.size >= 2) {
                        tblRows.add(page.lines[i].cells)
                        lastLine = page.lines[i]
                        i++
                    }
                    val tx = (startLine.leftNorm * contentW).toLong().coerceIn(180000L, contentW - 1400000L)
                    val ty = (startLine.topNorm * slideCy).toLong().coerceIn(140000L, slideCy - 900000L)
                    val tcx = (contentW - tx - 180000L).coerceAtLeast(1800000L)
                    val estH = maxOf(
                        ((lastLine.topNorm - startLine.topNorm + lastLine.heightNorm) * slideCy).toLong(),
                        tblRows.size * 340000L
                    ).coerceIn(520000L, (slideCy - ty - 140000L).coerceAtLeast(520000L))

                    shapesXml.append(buildPptxTableXml(shapeId++, tblRows, tx, ty, tcx, estH))
                    continue
                }

                val x = (line.leftNorm * contentW).toLong().coerceIn(140000L, (contentW - 1000000L).coerceAtLeast(140000L))
                val y = (line.topNorm * slideCy).toLong().coerceIn(100000L, (slideCy - 420000L).coerceAtLeast(100000L))
                val cx = ((line.widthNorm * contentW).toLong() + 280000L)
                    .coerceIn(1200000L, (contentW - x - 120000L).coerceAtLeast(1200000L))
                val cy = ((line.heightNorm * slideCy).toLong() + 140000L).coerceIn(280000L, 1400000L)
                val sz = (line.fontSize * 100f).toInt().coerceIn(850, 3800)

                shapesXml.append(
                    buildTextShapeXml(
                        id = shapeId++,
                        name = "Metin ${i + 1}",
                        x = x,
                        y = y,
                        cx = cx,
                        cy = cy,
                        text = line.text,
                        fontSizeHundredthsPt = sz,
                        isBold = line.isBold || line.isHeading,
                        isItalic = line.isItalic,
                        isUnderline = line.isUnderline,
                        colorHex = sanitizeHexColor(line.colorHex) ?: if (line.isHeading) "1A233A" else "24292F",
                        fontFamily = sanitizeFontFamily(line.fontFamily),
                        alignment = line.alignment
                    )
                )
                i++
            }
        }

        // 3. Optional full-page reference image (or full-slide image if page had no text/sub-figures)
        if (fullPageMedia != null) {
            val meta = ImageMetaHelper.readMeta(fullPageMedia.bytes, "jpg")
            if (hasFullPreviewSidebar) {
                val sideX = contentW + 180000L
                val sideW = (slideCx - sideX - 180000L).coerceAtLeast(1200000L)
                val sideH = slideCy - 520000L
                val (cx, cy) = ImageMetaHelper.fitAspectEmu(meta.widthPx, meta.heightPx, sideW, sideH)
                shapesXml.append(
                    buildSlidePicXml(
                        id = shapeId++,
                        name = "Sayfa Önizleme $slideNum",
                        rId = fullPageMedia.rId,
                        x = sideX + (sideW - cx) / 2L,
                        y = (slideCy - cy) / 2L,
                        cx = cx,
                        cy = cy
                    )
                )
            } else {
                val (cx, cy) = ImageMetaHelper.fitAspectEmu(meta.widthPx, meta.heightPx, slideCx - 320000L, slideCy - 320000L)
                shapesXml.append(
                    buildSlidePicXml(
                        id = shapeId++,
                        name = "Sayfa Görüntüsü $slideNum",
                        rId = fullPageMedia.rId,
                        x = (slideCx - cx) / 2L,
                        y = (slideCy - cy) / 2L,
                        cx = cx,
                        cy = cy
                    )
                )
            }
        }

        return """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
  xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
  xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:cSld>
    <p:bg><p:bgPr><a:solidFill><a:srgbClr val="FFFFFF"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>
    <p:spTree>
      <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
      <p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>
$shapesXml    </p:spTree>
  </p:cSld>
  <p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>
</p:sld>"""
    }

    private fun buildSlidePicXml(
        id: Int,
        name: String,
        rId: String,
        x: Long,
        y: Long,
        cx: Long,
        cy: Long
    ): String {
        return """      <p:pic>
        <p:nvPicPr>
          <p:cNvPr id="$id" name="${escapeXml(name)}"/>
          <p:cNvPicPr><a:picLocks noChangeAspect="1"/></p:cNvPicPr>
          <p:nvPr/>
        </p:nvPicPr>
        <p:blipFill>
          <a:blip r:embed="$rId"/>
          <a:stretch><a:fillRect/></a:stretch>
        </p:blipFill>
        <p:spPr>
          <a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="$cy"/></a:xfrm>
          <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
        </p:spPr>
      </p:pic>
"""
    }

    private fun buildPptxTableXml(
        id: Int,
        rows: List<List<String>>,
        x: Long,
        y: Long,
        cx: Long,
        cy: Long
    ): String {
        val maxCols = (rows.maxOfOrNull { it.size } ?: 1).coerceIn(1, 12)
        val colW = cx / maxCols
        val rowH = (cy / rows.size.coerceAtLeast(1)).coerceIn(280000L, 620000L)

        val sb = StringBuilder()
        sb.append(
            """      <p:graphicFrame>
        <p:nvGraphicFramePr>
          <p:cNvPr id="$id" name="Tablo $id"/>
          <p:cNvGraphicFramePr><a:graphicFrameLocks noGrp="1"/></p:cNvGraphicFramePr>
          <p:nvPr/>
        </p:nvGraphicFramePr>
        <p:xfrm><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="${rowH * rows.size}"/></p:xfrm>
        <a:graphic>
          <a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/table">
            <a:tbl>
              <a:tblPr firstRow="1" bandRow="1"/>
              <a:tblGrid>
"""
        )
        repeat(maxCols) { sb.append("                <a:gridCol w=\"$colW\"/>\n") }
        sb.append("              </a:tblGrid>\n")

        rows.forEachIndexed { rIdx, row ->
            val isHdr = rIdx == 0
            val fillHex = if (isHdr) "EAEFF5" else if (rIdx % 2 == 1) "FFFFFF" else "F8FAFC"
            sb.append("              <a:tr h=\"$rowH\">\n")
            for (c in 0 until maxCols) {
                val cellText = row.getOrNull(c) ?: ""
                val boldAttr = if (isHdr) " b=\"1\"" else ""
                sb.append(
                    """                <a:tc>
                  <a:txBody>
                    <a:bodyPr/>
                    <a:lstStyle/>
                    <a:p><a:r><a:rPr lang="tr-TR" sz="1050"$boldAttr dirty="0"><a:solidFill><a:srgbClr val="1F2937"/></a:solidFill><a:latin typeface="Calibri"/></a:rPr><a:t>${escapeXml(cellText)}</a:t></a:r></a:p>
                  </a:txBody>
                  <a:tcPr marL="60000" marR="60000" marT="40000" marB="40000">
                    <a:lnL w="6350"><a:solidFill><a:srgbClr val="CBD5E1"/></a:solidFill></a:lnL>
                    <a:lnR w="6350"><a:solidFill><a:srgbClr val="CBD5E1"/></a:solidFill></a:lnR>
                    <a:lnT w="6350"><a:solidFill><a:srgbClr val="CBD5E1"/></a:solidFill></a:lnT>
                    <a:lnB w="6350"><a:solidFill><a:srgbClr val="CBD5E1"/></a:solidFill></a:lnB>
                    <a:solidFill><a:srgbClr val="$fillHex"/></a:solidFill>
                  </a:tcPr>
                </a:tc>
"""
                )
            }
            sb.append("              </a:tr>\n")
        }

        sb.append(
            """            </a:tbl>
          </a:graphicData>
        </a:graphic>
      </p:graphicFrame>
"""
        )
        return sb.toString()
    }

    private fun buildTextShapeXml(
        id: Int,
        name: String,
        x: Long,
        y: Long,
        cx: Long,
        cy: Long,
        text: String,
        fontSizeHundredthsPt: Int,
        isBold: Boolean,
        isItalic: Boolean,
        isUnderline: Boolean,
        colorHex: String,
        fontFamily: String,
        alignment: TextAlignment
    ): String {
        val boldAttr = if (isBold) " b=\"1\"" else ""
        val italicAttr = if (isItalic) " i=\"1\"" else ""
        val underlineAttr = if (isUnderline) " u=\"sng\"" else ""
        return """      <p:sp>
        <p:nvSpPr><p:cNvPr id="$id" name="${escapeXml(name)}"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr>
        <p:spPr>
          <a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$cx" cy="$cy"/></a:xfrm>
          <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
        </p:spPr>
        <p:txBody>
          <a:bodyPr wrap="square" lIns="36000" tIns="18000" rIns="36000" bIns="18000"/>
          <a:lstStyle/>
          <a:p>
            <a:pPr algn="${pptAlignAttr(alignment)}"/>
            <a:r><a:rPr lang="tr-TR" sz="$fontSizeHundredthsPt"$boldAttr$italicAttr$underlineAttr dirty="0"><a:solidFill><a:srgbClr val="$colorHex"/></a:solidFill><a:latin typeface="${escapeXml(fontFamily)}"/></a:rPr><a:t>${escapeXml(text)}</a:t></a:r>
          </a:p>
        </p:txBody>
      </p:sp>
"""
    }

    // =========================================================================
    // 4. PLAIN TEXT (.txt) & EXCEL-COMPATIBLE CSV (.csv) EXPORTERS
    // =========================================================================
    fun writePlainText(pages: List<ExtractedPdfPage>, outputFile: File) {
        val sb = StringBuilder()
        pages.forEachIndexed { idx, page ->
            if (idx > 0) sb.append("\n\n--- Sayfa ${page.pageNumber} ---\n\n")
            page.lines.forEach { line ->
                if (line.spaceBeforeNorm > 0.025f) sb.append('\n')
                sb.append(line.text).append('\n')
            }
        }
        outputFile.writeText(sb.toString().trim(), Charsets.UTF_8)
    }

    fun writeCsv(pages: List<ExtractedPdfPage>, outputFile: File) {
        val sb = StringBuilder()
        pages.forEach { page ->
            page.lines.forEach { line ->
                val escapedRow = line.cells.joinToString(";") { cell ->
                    val needsQuote = cell.contains(';') || cell.contains('"') || cell.contains('\n')
                    if (needsQuote) "\"${cell.replace("\"", "\"\"")}\"" else cell
                }
                sb.append(escapedRow).append("\r\n")
            }
        }
        // Write UTF-8 BOM so Microsoft Excel on Windows/Mac displays Turkish characters cleanly
        FileOutputStream(outputFile).use { fos ->
            fos.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
            fos.write(sb.toString().toByteArray(Charsets.UTF_8))
        }
    }

    private const val PPTX_PRES_PROPS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:presentationPr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
  xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
  xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"/>"""

    private const val PPTX_VIEW_PROPS_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:viewPr xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
  xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
  xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:normalViewPr><p:restoredLeft sz="15620"/><p:restoredTop sz="94660"/></p:normalViewPr>
  <p:slideViewPr><p:cSldViewPr><p:cViewPr><p:scale><a:sx n="100" d="100"/><a:sy n="100" d="100"/></p:scale><p:origin x="0" y="0"/></p:cViewPr></p:cSldViewPr></p:slideViewPr>
</p:viewPr>"""

    private const val PPTX_TABLE_STYLES_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<a:tblStyleLst xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" def="{5C22544A-7EE6-4342-B048-85BDC9FD1C3A}"/>"""

    private const val PPTX_SLIDE_MASTER_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
  xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
  xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:cSld>
    <p:spTree>
      <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
      <p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>
    </p:spTree>
  </p:cSld>
  <p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>
  <p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst>
</p:sldMaster>"""

    private const val PPTX_SLIDE_LAYOUT_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
  xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
  xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" type="blank" preserve="1">
  <p:cSld name="Blank">
    <p:spTree>
      <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
      <p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>
    </p:spTree>
  </p:cSld>
  <p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>
</p:sldLayout>"""

    private const val PPTX_THEME_XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="BelgePro Theme">
  <a:themeElements>
    <a:clrScheme name="BelgePro">
      <a:dk1><a:sysClr val="windowText" lastClr="000000"/></a:dk1>
      <a:lt1><a:sysClr val="window" lastClr="FFFFFF"/></a:lt1>
      <a:dk2><a:srgbClr val="1A233A"/></a:dk2>
      <a:lt2><a:srgbClr val="F7F5F0"/></a:lt2>
      <a:accent1><a:srgbClr val="D94330"/></a:accent1>
      <a:accent2><a:srgbClr val="235AD1"/></a:accent2>
      <a:accent3><a:srgbClr val="16804D"/></a:accent3>
      <a:accent4><a:srgbClr val="D96B1B"/></a:accent4>
      <a:accent5><a:srgbClr val="0D7A7E"/></a:accent5>
      <a:accent6><a:srgbClr val="6D44D9"/></a:accent6>
      <a:hlink><a:srgbClr val="235AD1"/></a:hlink>
      <a:folHlink><a:srgbClr val="6D44D9"/></a:folHlink>
    </a:clrScheme>
    <a:fontScheme name="BelgePro">
      <a:majorFont><a:latin typeface="Calibri"/><a:ea typeface=""/><a:cs typeface=""/></a:majorFont>
      <a:minorFont><a:latin typeface="Calibri"/><a:ea typeface=""/><a:cs typeface=""/></a:minorFont>
    </a:fontScheme>
    <a:fmtScheme name="BelgePro">
      <a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst>
      <a:lnStyleLst><a:ln w="6350"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="12700"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="19050"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst>
      <a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst>
      <a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst>
    </a:fmtScheme>
  </a:themeElements>
</a:theme>"""
}
