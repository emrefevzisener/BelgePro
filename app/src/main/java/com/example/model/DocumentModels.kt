package com.example.model

import android.net.Uri
import java.io.File

enum class AppDestination {
    CONVERT,
    MERGE,
    SPLIT,
    FILES
}

enum class TargetFormat(
    val extension: String,
    val mimeType: String,
    val badgeLabel: String
) {
    PDF("pdf", "application/pdf", "PDF"),
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "DOCX"),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "XLSX"),
    PPTX("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", "PPTX"),
    JPG("jpg", "image/jpeg", "JPG"),
    PNG("png", "image/png", "PNG"),
    WEBP("webp", "image/webp", "WEBP"),
    TXT("txt", "text/plain", "TXT"),
    CSV("csv", "text/csv", "CSV")
}

enum class SourceKind {
    PDF,
    IMAGE,
    OFFICE_WORD,
    OFFICE_EXCEL,
    OFFICE_PPT,
    TEXT_DATA,
    OTHER;

    companion object {
        fun fromExtension(ext: String): SourceKind {
            return when (ext.lowercase().trimStart('.')) {
                "pdf" -> PDF
                "jpg", "jpeg", "png", "webp", "bmp", "heic", "heif", "gif" -> IMAGE
                "docx", "doc", "odt", "rtf" -> OFFICE_WORD
                "xlsx", "xls", "ods" -> OFFICE_EXCEL
                "pptx", "ppt", "odp" -> OFFICE_PPT
                "csv", "tsv", "txt", "md", "html", "htm", "xml" -> TEXT_DATA
                else -> OTHER
            }
        }
    }
}

enum class TextAlignment {
    LEFT,
    CENTER,
    RIGHT,
    JUSTIFY
}

enum class PageSizeOption(val label: String, val widthPt: Int, val heightPt: Int) {
    A4("A4", 595, 842),
    LETTER("Letter", 612, 792),
    ORIGINAL("Orijinal", 0, 0)
}

enum class ImageQualityOption(val label: String, val renderScale: Float, val jpegQuality: Int) {
    STANDARD("Standart (150 DPI)", 1.5f, 84),
    HIGH("Yüksek (220 DPI)", 2.2f, 92),
    PRINT("Baskı (300 DPI)", 3.0f, 96)
}

enum class JpgExtensionOption(val ext: String, val label: String) {
    JPG("jpg", ".jpg"),
    JPEG("jpeg", ".jpeg")
}

enum class SplitMode {
    SELECTED_PAGES,
    PAGE_RANGE,
    EVERY_PAGE,
    FIXED_CHUNK
}

enum class FileCategory(val label: String) {
    ALL("Tümü"),
    PDF("PDF"),
    WORD("Word"),
    EXCEL("Excel"),
    POWERPOINT("PowerPoint"),
    IMAGE("Görsel"),
    TEXT("Metin / CSV"),
    ARCHIVE("ZIP")
}

data class SelectedSourceFile(
    val id: String,
    val uri: Uri,
    val displayName: String,
    val extension: String,
    val sizeBytes: Long,
    val pageCount: Int? = null
) {
    val kind: SourceKind get() = SourceKind.fromExtension(extension)
}

data class ConvertedFileItem(
    val id: String,
    val file: File,
    val displayName: String,
    val extension: String,
    val mimeType: String,
    val sizeBytes: Long,
    val createdAtMillis: Long,
    val category: FileCategory
)

// Rich inline text run preserving exact font family, style, size, and color
data class TextSpan(
    val text: String,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val fontSizePt: Float? = null,
    val colorHex: String? = null,
    val fontFamily: String? = null
)

// Unified structured document model preserving visual formatting across Office <-> PDF <-> Office
data class ParsedDocument(
    val title: String,
    val sections: List<DocumentSection>
)

data class DocumentSection(
    val title: String? = null,
    val isLandscapeSlide: Boolean = false,
    val pageWidthPt: Float = 595f,
    val pageHeightPt: Float = 842f,
    val blocks: List<DocumentBlock>
)

sealed interface DocumentBlock {
    data class Heading(
        val text: String,
        val level: Int = 1,
        val alignment: TextAlignment = TextAlignment.LEFT,
        val colorHex: String? = null,
        val spans: List<TextSpan> = emptyList(),
        val fontFamily: String? = null
    ) : DocumentBlock

    data class Paragraph(
        val text: String,
        val isBold: Boolean = false,
        val isItalic: Boolean = false,
        val isUnderline: Boolean = false,
        val fontSizePt: Float = 11f,
        val colorHex: String? = null,
        val alignment: TextAlignment = TextAlignment.LEFT,
        val leftIndentPt: Float = 0f,
        val spaceBeforePt: Float = 0f,
        val spans: List<TextSpan> = emptyList(),
        val fontFamily: String? = null
    ) : DocumentBlock

    data class BulletItem(
        val text: String,
        val level: Int = 0,
        val spans: List<TextSpan> = emptyList()
    ) : DocumentBlock

    data class TableBlock(
        val rows: List<List<String>>,
        val hasHeaderRow: Boolean = true
    ) : DocumentBlock

    data class ImageBlock(
        val bytes: ByteArray,
        val caption: String? = null,
        val widthPx: Int = 0,
        val heightPx: Int = 0,
        val extension: String = "jpg"
    ) : DocumentBlock {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ImageBlock) return false
            return bytes.contentEquals(other.bytes) &&
                caption == other.caption &&
                widthPx == other.widthPx &&
                heightPx == other.heightPx &&
                extension == other.extension
        }

        override fun hashCode(): Int {
            var result = bytes.contentHashCode()
            result = 31 * result + (caption?.hashCode() ?: 0)
            result = 31 * result + widthPx
            result = 31 * result + heightPx
            result = 31 * result + extension.hashCode()
            return result
        }
    }
}

// Embedded or extracted visual figure (photo, logo, chart, diagram) with exact page position
data class ExtractedImageElement(
    val bytes: ByteArray,
    val extension: String = "jpg",
    val widthPx: Int = 800,
    val heightPx: Int = 600,
    val leftNorm: Float = 0.08f,
    val topNorm: Float = 0.10f,
    val widthNorm: Float = 0.84f,
    val heightNorm: Float = 0.30f
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ExtractedImageElement) return false
        return bytes.contentEquals(other.bytes) &&
            extension == other.extension &&
            widthPx == other.widthPx &&
            heightPx == other.heightPx &&
            leftNorm == other.leftNorm &&
            topNorm == other.topNorm &&
            widthNorm == other.widthNorm &&
            heightNorm == other.heightNorm
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + extension.hashCode()
        result = 31 * result + widthPx
        result = 31 * result + heightPx
        result = 31 * result + leftNorm.hashCode()
        result = 31 * result + topNorm.hashCode()
        result = 31 * result + widthNorm.hashCode()
        result = 31 * result + heightNorm.hashCode()
        return result
    }
}

// Spatial + typographic extracted page model used by PDF extractor, OCR engine, and OOXML writers
data class ExtractedTextLine(
    val text: String,
    val cells: List<String>,
    val fontSize: Float = 11f,
    val isHeading: Boolean = false,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val colorHex: String? = null,
    val fontFamily: String? = null,
    val alignment: TextAlignment = TextAlignment.LEFT,
    val leftNorm: Float = 0.08f,
    val topNorm: Float = 0.08f,
    val widthNorm: Float = 0.84f,
    val heightNorm: Float = 0.022f,
    val spaceBeforeNorm: Float = 0f
)

data class ExtractedPdfPage(
    val pageNumber: Int,
    val lines: List<ExtractedTextLine>,
    val isScannedOrEmpty: Boolean,
    val pageWidthPt: Float = 595f,
    val pageHeightPt: Float = 842f,
    val ocrApplied: Boolean = false,
    val images: List<ExtractedImageElement> = emptyList()
)
