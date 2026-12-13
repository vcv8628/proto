package com.example.aiassistant.core.utils

import android.graphics.Bitmap
import android.os.Build
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** Rule 2: longest edge max 1280 px, WebP/JPEG at 75% quality, free buffers immediately. */
object ImageOptimizer {
    const val MAX_EDGE = 1280
    const val QUALITY = 75

    class Optimized(val bytes: ByteArray, val mimeType: String)

    /** Consumes (recycles) [source]. */
    fun optimize(source: Bitmap): Optimized {
        val longest = max(source.width, source.height)
        val scaled = if (longest > MAX_EDGE) {
            val s = MAX_EDGE.toFloat() / longest
            Bitmap.createScaledBitmap(
                source,
                (source.width * s).roundToInt().coerceAtLeast(1),
                (source.height * s).roundToInt().coerceAtLeast(1),
                true
            )
        } else source
        try {
            val out = ByteArrayOutputStream(256 * 1024)
            val webp = Build.VERSION.SDK_INT >= 30
            val format = if (webp) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.JPEG
            scaled.compress(format, QUALITY, out)
            return Optimized(out.toByteArray(), if (webp) "image/webp" else "image/jpeg")
        } finally {
            if (scaled !== source && !scaled.isRecycled) scaled.recycle()
            if (!source.isRecycled) source.recycle()
        }
    }
}
