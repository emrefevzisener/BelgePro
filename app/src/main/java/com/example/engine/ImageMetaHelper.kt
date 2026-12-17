package com.example.engine

/**
 * Pure-Kotlin binary image header inspector (JPEG, PNG, WebP).
 * Works identically on Android devices and pure JVM unit tests without needing Android BitmapFactory.
 */
object ImageMetaHelper {

    data class ImageMeta(
        val widthPx: Int,
        val heightPx: Int,
        val extension: String
    ) {
        val aspectRatio: Float
            get() = if (widthPx > 0 && heightPx > 0) widthPx.toFloat() / heightPx.toFloat() else 1.333f
    }

    fun readMeta(bytes: ByteArray, fallbackExtension: String = "jpg"): ImageMeta {
        if (bytes.size < 16) return ImageMeta(800, 600, normalizeExt(fallbackExtension))

        // PNG signature: 89 50 4E 47 0D 0A 1A 0A
        if (bytes.size >= 24 &&
            (bytes[0].toInt() and 0xFF) == 0x89 &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte()
        ) {
            val w = readIntBE(bytes, 16)
            val h = readIntBE(bytes, 20)
            if (w in 1..20000 && h in 1..20000) {
                return ImageMeta(w, h, "png")
            }
            return ImageMeta(800, 600, "png")
        }

        // JPEG signature: FF D8
        if ((bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xD8) {
            var i = 2
            while (i + 9 < bytes.size) {
                if ((bytes[i].toInt() and 0xFF) != 0xFF) {
                    i++
                    continue
                }
                while (i < bytes.size && (bytes[i].toInt() and 0xFF) == 0xFF) i++
                if (i >= bytes.size) break
                val marker = bytes[i].toInt() and 0xFF
                i++

                // Standalone markers without length
                if (marker == 0xD8 || marker == 0xD9 || marker == 0x01 || (marker in 0xD0..0xD7)) {
                    continue
                }
                if (i + 2 > bytes.size) break
                val segLen = readUShortBE(bytes, i)
                if (segLen < 2) break

                // SOF0..SOF3, SOF5..SOF7, SOF9..SOF11, SOF13..SOF15
                val isSof = marker in listOf(
                    0xC0, 0xC1, 0xC2, 0xC3,
                    0xC5, 0xC6, 0xC7,
                    0xC9, 0xCA, 0xCB,
                    0xCD, 0xCE, 0xCF
                )
                if (isSof && i + 7 < bytes.size) {
                    val h = readUShortBE(bytes, i + 3)
                    val w = readUShortBE(bytes, i + 5)
                    if (w in 1..20000 && h in 1..20000) {
                        return ImageMeta(w, h, "jpg")
                    }
                }
                i += segLen
            }
            return ImageMeta(800, 600, "jpg")
        }

        // WebP signature: RIFF....WEBP
        if (bytes.size >= 30 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) {
            val chunk = String(bytes, 12, 4, Charsets.US_ASCII)
            if (chunk == "VP8X" && bytes.size >= 30) {
                val w = 1 + ((bytes[24].toInt() and 0xFF) or ((bytes[25].toInt() and 0xFF) shl 8) or ((bytes[26].toInt() and 0xFF) shl 16))
                val h = 1 + ((bytes[27].toInt() and 0xFF) or ((bytes[28].toInt() and 0xFF) shl 8) or ((bytes[29].toInt() and 0xFF) shl 16))
                if (w in 1..20000 && h in 1..20000) return ImageMeta(w, h, "webp")
            }
            return ImageMeta(800, 600, "webp")
        }

        return ImageMeta(800, 600, normalizeExt(fallbackExtension))
    }

    /**
     * Fits an image inside (maxWidthEmu x maxHeightEmu) preserving exact pixel aspect ratio.
     */
    fun fitAspectEmu(
        widthPx: Int,
        heightPx: Int,
        maxWidthEmu: Long,
        maxHeightEmu: Long
    ): Pair<Long, Long> {
        val safeW = widthPx.coerceAtLeast(1).toDouble()
        val safeH = heightPx.coerceAtLeast(1).toDouble()
        val scale = minOf(maxWidthEmu.toDouble() / safeW, maxHeightEmu.toDouble() / safeH)
        val cx = (safeW * scale).toLong().coerceAtLeast(180000L)
        val cy = (safeH * scale).toLong().coerceAtLeast(180000L)
        return cx to cy
    }

    private fun normalizeExt(ext: String): String {
        return when (ext.lowercase().trimStart('.')) {
            "png" -> "png"
            "webp" -> "webp"
            else -> "jpg"
        }
    }

    private fun readIntBE(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() and 0xFF) shl 24) or
            ((b[off + 1].toInt() and 0xFF) shl 16) or
            ((b[off + 2].toInt() and 0xFF) shl 8) or
            (b[off + 3].toInt() and 0xFF)
    }

    private fun readUShortBE(b: ByteArray, off: Int): Int {
        return ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
    }
}
