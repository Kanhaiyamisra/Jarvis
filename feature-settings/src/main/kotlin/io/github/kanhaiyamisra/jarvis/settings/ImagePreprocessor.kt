package io.github.kanhaiyamisra.jarvis.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import io.github.kanhaiyamisra.jarvis.common.model.ImageMaxResolution
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Output of [ImagePreprocessor] containing resized JPEG bytes, final dimensions,
 * base64 data URI ready for OpenAI-compatible vision payloads, and estimated token cost.
 */
data class PreprocessedImage(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int,
    val originalWidth: Int,
    val originalHeight: Int,
    val base64DataUri: String,
    val estimatedTokens: Int
)

/**
 * Real Android `BitmapFactory` image downscaling and JPEG compression utility,
 * paired with pure-JVM token cost estimation for instant Settings previews.
 */
object ImagePreprocessor {

    /** Allowed compression presets surfaced in Settings. */
    val JPEG_QUALITY_PRESETS: List<Int> = listOf(60, 75, 85, 95)

    // Standard ViT spatial-merge patch stride (e.g., 14px patch x 2 merge = 28px/token for Qwen/LFM VL).
    private const val VISION_PATCH_STRIDE_PX = 28.0
    private const val MIN_VISION_TOKENS = 16

    /**
     * Computes target width/height preserving aspect ratio without upscaling.
     * Pure JVM — directly unit-testable.
     */
    fun computeScaledDimensions(
        srcWidth: Int,
        srcHeight: Int,
        maxResolution: ImageMaxResolution
    ): Pair<Int, Int> {
        val safeW = srcWidth.coerceAtLeast(1)
        val safeH = srcHeight.coerceAtLeast(1)
        val maxPx = maxResolution.maxPixels
        if (maxResolution == ImageMaxResolution.ORIGINAL || maxPx <= 0) {
            return safeW to safeH
        }
        val longest = maxOf(safeW, safeH)
        if (longest <= maxPx) {
            return safeW to safeH
        }
        val scale = maxPx.toDouble() / longest.toDouble()
        val outW = (safeW * scale).roundToInt().coerceAtLeast(1)
        val outH = (safeH * scale).roundToInt().coerceAtLeast(1)
        return outW to outH
    }

    /**
     * Estimates visual token cost per image after applying [maxRes] downscaling.
     * Pure JVM — used for instant live preview in Settings.
     */
    fun estimateVisionTokens(
        width: Int,
        height: Int,
        maxRes: ImageMaxResolution
    ): Int {
        val (scaledW, scaledH) = computeScaledDimensions(width, height, maxRes)
        val patchesX = ceil(scaledW / VISION_PATCH_STRIDE_PX).toInt().coerceAtLeast(1)
        val patchesY = ceil(scaledH / VISION_PATCH_STRIDE_PX).toInt().coerceAtLeast(1)
        return (patchesX * patchesY).coerceAtLeast(MIN_VISION_TOKENS)
    }

    /**
     * Overload accepting a raw max pixel edge (`512`, `768`, `1024`, or `0` for Original).
     */
    fun estimateVisionTokens(
        width: Int,
        height: Int,
        maxResPx: Int
    ): Int {
        val maxRes = ImageMaxResolution.entries.firstOrNull { it.maxPixels == maxResPx }
            ?: if (maxResPx <= 0) ImageMaxResolution.ORIGINAL else ImageMaxResolution.PX_768
        return if (maxRes.maxPixels == maxResPx) {
            estimateVisionTokens(width, height, maxRes)
        } else {
            val safeW = width.coerceAtLeast(1)
            val safeH = height.coerceAtLeast(1)
            val longest = maxOf(safeW, safeH)
            val scale = if (maxResPx > 0 && longest > maxResPx) maxResPx.toDouble() / longest else 1.0
            val outW = (safeW * scale).roundToInt().coerceAtLeast(1)
            val outH = (safeH * scale).roundToInt().coerceAtLeast(1)
            val patchesX = ceil(outW / VISION_PATCH_STRIDE_PX).toInt().coerceAtLeast(1)
            val patchesY = ceil(outH / VISION_PATCH_STRIDE_PX).toInt().coerceAtLeast(1)
            (patchesX * patchesY).coerceAtLeast(MIN_VISION_TOKENS)
        }
    }

    /**
     * Computes power-of-two `BitmapFactory.Options.inSampleSize` to keep heap usage low on mobile RAM.
     */
    fun computeInSampleSize(srcWidth: Int, srcHeight: Int, maxPixels: Int): Int {
        if (maxPixels <= 0) return 1
        var inSampleSize = 1
        val longest = maxOf(srcWidth, srcHeight)
        while ((longest / (inSampleSize * 2)) >= maxPixels) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    /**
     * Downscales and JPEG-compresses raw image bytes, returning JPEG bytes + base64 data URI.
     */
    fun preprocess(
        bytes: ByteArray,
        maxResolution: ImageMaxResolution = ImageMaxResolution.PX_768,
        jpegQuality: Int = 75
    ): Result<PreprocessedImage> = runCatching {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        val origW = boundsOpts.outWidth
        val origH = boundsOpts.outHeight
        if (origW <= 0 || origH <= 0) {
            throw IOException("Unsupported or corrupt image data.")
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(origW, origH, maxResolution.maxPixels)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            ?: throw IOException("Failed to decode image bitmap.")

        encodeResizedBitmap(
            decoded = decoded,
            origWidth = origW,
            origHeight = origH,
            maxResolution = maxResolution,
            jpegQuality = jpegQuality
        )
    }

    /**
     * Reads, downscales, and JPEG-compresses a content [Uri] (gallery photo or screenshot).
     */
    fun preprocess(
        context: Context,
        uri: Uri,
        maxResolution: ImageMaxResolution = ImageMaxResolution.PX_768,
        jpegQuality: Int = 75
    ): Result<PreprocessedImage> = runCatching {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("Unable to open image URI: $uri")
        preprocess(rawBytes, maxResolution, jpegQuality).getOrThrow()
    }

    private fun encodeResizedBitmap(
        decoded: Bitmap,
        origWidth: Int,
        origHeight: Int,
        maxResolution: ImageMaxResolution,
        jpegQuality: Int
    ): PreprocessedImage {
        val (targetW, targetH) = computeScaledDimensions(decoded.width, decoded.height, maxResolution)
        val scaled = if (decoded.width != targetW || decoded.height != targetH) {
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }

        val quality = jpegQuality.coerceIn(40, 100)
        val jpegBytes = try {
            ByteArrayOutputStream().use { out ->
                val ok = scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                if (!ok) throw IOException("JPEG compression failed.")
                out.toByteArray()
            }
        } finally {
            scaled.recycle()
        }

        val base64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val tokens = estimateVisionTokens(targetW, targetH, ImageMaxResolution.ORIGINAL)

        return PreprocessedImage(
            jpegBytes = jpegBytes,
            width = targetW,
            height = targetH,
            originalWidth = origWidth,
            originalHeight = origHeight,
            base64DataUri = "data:image/jpeg;base64,$base64",
            estimatedTokens = tokens
        )
    }
}
