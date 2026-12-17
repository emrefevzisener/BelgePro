package com.example

import com.example.engine.ImageMetaHelper
import com.example.engine.OfficeParser
import com.example.engine.OoxmlWriter
import com.example.engine.PdfOperationsEngine
import com.example.engine.PdfTextExtractor
import com.example.model.DocumentBlock
import com.example.model.ExtractedImageElement
import com.example.model.ExtractedPdfPage
import com.example.model.ExtractedTextLine
import com.example.model.TextAlignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipFile

class ConversionEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /** Builds a valid minimal JPEG header with explicit width/height and >220 bytes payload. */
    private fun fakeJpegBytes(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte())) // SOI
        // SOF0 marker with 8-bit precision, height, width, 3 components
        out.write(byteArrayOf(0xFF.toByte(), 0xC0.toByte(), 0x00, 0x11, 0x08))
        out.write((height shr 8) and 0xFF)
        out.write(height and 0xFF)
        out.write((width shr 8) and 0xFF)
        out.write(width and 0xFF)
        out.write(byteArrayOf(0x03, 0x01, 0x11, 0x00, 0x02, 0x11, 0x01, 0x03, 0x11, 0x01))
        // Padding comment segment so size > 220 bytes
        out.write(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0xF0.toByte()))
        repeat(238) { out.write(0x41) }
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte())) // EOI
        return out.toByteArray()
    }

    /** Builds a minimal PNG header with IHDR width & height. */
    private fun fakePngBytes(width: Int, height: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        out.write(byteArrayOf(0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52)) // IHDR
        out.write((width shr 24) and 0xFF)
        out.write((width shr 16) and 0xFF)
        out.write((width shr 8) and 0xFF)
        out.write(width and 0xFF)
        out.write((height shr 24) and 0xFF)
        out.write((height shr 16) and 0xFF)
        out.write((height shr 8) and 0xFF)
        out.write(height and 0xFF)
        repeat(200) { out.write(0x00) }
        return out.toByteArray()
    }

    @Test
    fun imageMetaHelperReadsJpegAndPngDimensionsAndPreservesAspectRatio() {
        val jpegMeta = ImageMetaHelper.readMeta(fakeJpegBytes(1200, 600))
        assertEquals(1200, jpegMeta.widthPx)
        assertEquals(600, jpegMeta.heightPx)
        assertEquals("jpg", jpegMeta.extension)

        val pngMeta = ImageMetaHelper.readMeta(fakePngBytes(640, 960))
        assertEquals(640, pngMeta.widthPx)
        assertEquals(960, pngMeta.heightPx)
        assertEquals("png", pngMeta.extension)

        val (cx, cy) = ImageMetaHelper.fitAspectEmu(1200, 600, 4000000L, 4000000L)
        assertEquals(4000000L, cx)
        assertEquals(2000000L, cy)
    }

    @Test
    fun docxGenerationPreservesFormattingFontImagesAndFullOoxmlCompliance() {
        val outFile = File(tempFolder.root, "bicimli.docx")
        val sampleImg = fakeJpegBytes(800, 400)
        val pages = listOf(
            ExtractedPdfPage(
                pageNumber = 1,
                lines = listOf(
                    ExtractedTextLine(
                        text = "Yıllık Finansal Özet",
                        cells = listOf("Yıllık Finansal Özet"),
                        fontSize = 18f,
                        isHeading = true,
                        isBold = true,
                        colorHex = "235AD1",
                        fontFamily = "Times New Roman",
                        alignment = TextAlignment.CENTER,
                        topNorm = 0.08f
                    ),
                    ExtractedTextLine(
                        text = "Kalın ve İtalik Paragraf",
                        cells = listOf("Kalın ve İtalik Paragraf"),
                        fontSize = 12f,
                        isBold = true,
                        isItalic = true,
                        isUnderline = true,
                        fontFamily = "Arial",
                        alignment = TextAlignment.RIGHT,
                        topNorm = 0.48f
                    ),
                    ExtractedTextLine(
                        text = "Ürün   Adet",
                        cells = listOf("Ürün", "Adet"),
                        fontSize = 11f,
                        topNorm = 0.62f
                    ),
                    ExtractedTextLine(
                        text = "Defter   25",
                        cells = listOf("Defter", "25"),
                        fontSize = 11f,
                        topNorm = 0.68f
                    )
                ),
                isScannedOrEmpty = false,
                images = listOf(
                    ExtractedImageElement(
                        bytes = sampleImg,
                        extension = "jpg",
                        widthPx = 800,
                        heightPx = 400,
                        leftNorm = 0.15f,
                        topNorm = 0.20f,
                        widthNorm = 0.70f,
                        heightNorm = 0.22f
                    )
                )
            )
        )

        OoxmlWriter.writeEditableDocx("Rapor", pages, emptyMap(), includeVisuals = false, outputFile = outFile)
        assertTrue(outFile.exists() && outFile.length() > 1000)

        // Verify full Microsoft Word OOXML parts exist (zero repair warning)
        ZipFile(outFile).use { zip ->
            assertNotNull(zip.getEntry("word/document.xml"))
            assertNotNull(zip.getEntry("word/styles.xml"))
            assertNotNull(zip.getEntry("word/settings.xml"))
            assertNotNull(zip.getEntry("word/fontTable.xml"))
            assertNotNull(zip.getEntry("docProps/core.xml"))
            assertNotNull(zip.getEntry("docProps/app.xml"))
            val docXml = zip.getInputStream(zip.getEntry("word/document.xml")).bufferedReader().readText()
            assertTrue(docXml.contains("Times New Roman"))
            assertTrue(docXml.contains("Arial"))
            // Image should be interleaved between heading (0.08) and styled paragraph (0.48)
            val headingPos = docXml.indexOf("Yıllık Finansal Özet")
            val drawingPos = docXml.indexOf("<w:drawing>")
            val paraPos = docXml.indexOf("Kalın ve İtalik Paragraf")
            assertTrue(headingPos in 0 until drawingPos && drawingPos < paraPos)
        }

        val parsed = FileInputStream(outFile).use { OfficeParser.parse(it, "bicimli.docx", "docx") }
        val blocks = parsed.sections.first().blocks
        val heading = blocks.filterIsInstance<DocumentBlock.Heading>().first()
        assertEquals(TextAlignment.CENTER, heading.alignment)
        assertEquals("235AD1", heading.colorHex)
        assertEquals("Times New Roman", heading.fontFamily)

        val imgBlock = blocks.filterIsInstance<DocumentBlock.ImageBlock>().first()
        assertEquals(800, imgBlock.widthPx)
        assertEquals(400, imgBlock.heightPx)

        val styledPara = blocks.filterIsInstance<DocumentBlock.Paragraph>().first()
        assertTrue(styledPara.isBold)
        assertTrue(styledPara.isItalic)
        assertTrue(styledPara.isUnderline)
        assertEquals(TextAlignment.RIGHT, styledPara.alignment)
        assertEquals("Arial", styledPara.fontFamily)

        val table = blocks.filterIsInstance<DocumentBlock.TableBlock>().first()
        assertEquals(2, table.rows.size)
        assertEquals("Defter", table.rows[1][0])
        assertEquals("25", table.rows[1][1])
    }

    @Test
    fun crossFormatOfficeConversionPreservesImagesTablesAndOoxmlParts() {
        val docxFile = File(tempFolder.root, "kaynak.docx")
        val xlsxFile = File(tempFolder.root, "cikti.xlsx")
        val pptxFile = File(tempFolder.root, "cikti.pptx")
        val csvFile = File(tempFolder.root, "cikti.csv")
        val txtFile = File(tempFolder.root, "cikti.txt")

        val logoBytes = fakePngBytes(400, 200)
        val sourcePages = listOf(
            ExtractedPdfPage(
                pageNumber = 1,
                lines = listOf(
                    ExtractedTextLine("Satış Raporu", listOf("Satış Raporu"), 18f, isHeading = true, isBold = true, fontFamily = "Georgia", topNorm = 0.08f),
                    ExtractedTextLine("Ay   Tutar", listOf("Ay", "Tutar"), 11f, topNorm = 0.25f),
                    ExtractedTextLine("Ocak   1250", listOf("Ocak", "1250"), 11f, topNorm = 0.32f)
                ),
                isScannedOrEmpty = false,
                images = listOf(
                    ExtractedImageElement(
                        bytes = logoBytes,
                        extension = "png",
                        widthPx = 400,
                        heightPx = 200,
                        leftNorm = 0.20f,
                        topNorm = 0.50f,
                        widthNorm = 0.60f,
                        heightNorm = 0.22f
                    )
                )
            )
        )
        OoxmlWriter.writeEditableDocx("Satış", sourcePages, emptyMap(), false, docxFile)

        // Parse DOCX -> Convert to XLSX, PPTX, CSV, TXT
        val parsedDocx = FileInputStream(docxFile).use { OfficeParser.parse(it, "kaynak.docx", "docx") }
        val extracted = OfficeParser.toExtractedPages(parsedDocx)
        assertEquals(1, extracted.first().images.size)

        OoxmlWriter.writeEditableXlsx("Satış", extracted, xlsxFile)
        OoxmlWriter.writeEditablePptx("Satış", extracted, emptyMap(), false, pptxFile)
        OoxmlWriter.writeCsv(extracted, csvFile)
        OoxmlWriter.writePlainText(extracted, txtFile)

        // Verify XLSX has editable cells + embedded drawing + docProps/app.xml
        ZipFile(xlsxFile).use { zip ->
            assertNotNull(zip.getEntry("docProps/app.xml"))
            assertNotNull(zip.getEntry("xl/drawings/drawing1.xml"))
        }
        val parsedXlsx = FileInputStream(xlsxFile).use { OfficeParser.parse(it, "cikti.xlsx", "xlsx") }
        val table = parsedXlsx.sections.first().blocks.filterIsInstance<DocumentBlock.TableBlock>().first()
        assertTrue(table.rows.flatten().any { it.contains("Ocak") })
        assertTrue(table.rows.flatten().any { it == "1250" })

        // Verify PPTX has presProps/viewProps/tableStyles, native editable table, AND embedded source image
        ZipFile(pptxFile).use { zip ->
            assertNotNull(zip.getEntry("ppt/presProps.xml"))
            assertNotNull(zip.getEntry("ppt/viewProps.xml"))
            assertNotNull(zip.getEntry("ppt/tableStyles.xml"))
            assertNotNull(zip.getEntry("docProps/app.xml"))
            val slideXml = zip.getInputStream(zip.getEntry("ppt/slides/slide1.xml")).bufferedReader().readText()
            assertTrue(slideXml.contains("Satış Raporu"))
            assertTrue(slideXml.contains("Georgia"))
            assertTrue(slideXml.contains("<a:tbl>"))
            assertTrue(slideXml.contains("<p:pic>"))
        }

        // Verify CSV & TXT
        assertTrue(csvFile.readText(Charsets.UTF_8).contains("Ocak;1250"))
        assertTrue(txtFile.readText(Charsets.UTF_8).contains("Satış Raporu"))
    }

    @Test
    fun pdfTextExtractorParsesStylesFontFamilyAndEmbeddedJpegWithCtm() {
        val jpegBytes = fakeJpegBytes(600, 300)
        val out = ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))

        val contentStream = """
            q
            240 0 0 120 100 500 cm
            /Im1 Do
            Q
            BT
            0.13 0.35 0.82 rg
            /F1 18 Tf
            120 750 Td
            (BelgePro Test Baslik) Tj
            0 -28 Td
            /F1 11 Tf
            (Satir iki) Tj
            ET
        """.trimIndent()

        w("%PDF-1.4\n")
        w("1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n")
        w("2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n")
        w("3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 5 0 R >> /XObject << /Im1 6 0 R >> >> /Contents 4 0 R >> endobj\n")
        w("5 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Times-Bold >> endobj\n")
        w("6 0 obj << /Type /XObject /Subtype /Image /Width 600 /Height 300 /Filter /DCTDecode /Length ${jpegBytes.size} >>\nstream\n")
        out.write(jpegBytes)
        w("\nendstream\nendobj\n")
        w("4 0 obj << /Length ${contentStream.length} >>\nstream\n")
        w(contentStream)
        w("\nendstream\nendobj\n%%EOF")

        val pdfFile = File(tempFolder.root, "sample_with_img.pdf")
        pdfFile.writeBytes(out.toByteArray())

        val pages = PdfTextExtractor.extractPages(pdfFile, expectedPageCount = 1)
        assertEquals(1, pages.size)

        val firstLine = pages[0].lines.first()
        assertTrue(firstLine.text.contains("BelgePro Test Baslik"))
        assertTrue(firstLine.isBold)
        assertEquals("Times New Roman", firstLine.fontFamily)
        assertNotNull(firstLine.colorHex)

        // Embedded JPEG should be extracted with exact CTM placement!
        assertEquals(1, pages[0].images.size)
        val img = pages[0].images.first()
        assertEquals(600, img.widthPx)
        assertEquals(300, img.heightPx)
        assertEquals("jpg", img.extension)
        assertTrue(img.leftNorm in 0.14f..0.20f)
        assertTrue(img.widthNorm in 0.36f..0.44f)
    }

    @Test
    fun pageRangeParserHandlesRangesAndDeduplicates() {
        val parsed = PdfOperationsEngine.parsePageRanges("1-3, 5, 2, 7-9, 99", totalPages = 10)
        assertEquals(listOf(1, 2, 3, 5, 7, 8, 9), parsed)
    }

    @Test
    fun officeParserHandlesTurkishCsvAndRtf() {
        val csv = "Ad;Soyad;Tutar\nAhmet;Yılmaz;1250,50\nAyşe;Öztürk;890,00"
        val csvDoc = OfficeParser.parse(ByteArrayInputStream(csv.toByteArray()), "liste.csv", "csv")
        val table = csvDoc.sections.first().blocks.filterIsInstance<DocumentBlock.TableBlock>().first()
        assertEquals(3, table.rows.size)
        assertEquals("Ahmet", table.rows[1][0])

        val rtf = "{\\rtf1\\ansi Merhaba D\\'fcnya\\par \\'c7ok g\\'fczel}"
        val rtfDoc = OfficeParser.parse(ByteArrayInputStream(rtf.toByteArray(Charsets.ISO_8859_1)), "not.rtf", "rtf")
        val paras = rtfDoc.sections.first().blocks.filterIsInstance<DocumentBlock.Paragraph>()
        assertTrue(paras.any { it.text.contains("Merhaba Dünya") })
    }
}
