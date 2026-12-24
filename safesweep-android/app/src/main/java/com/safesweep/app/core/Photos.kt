package com.safesweep.app.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.os.Build
import android.util.Size
import java.io.File

/** Small, memory-safe picture loading. Never opens a photo at full size. */
object Photos {
    val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "heic", "heif")
    val VIDEO_EXT = setOf("mp4", "mkv", "mov", "3gp", "webm", "avi")

    fun isPicture(f: File) = f.name.substringAfterLast('.', "").lowercase().let { it in IMAGE_EXT || it in VIDEO_EXT }

    fun load(f: File, maxSide: Int): Bitmap? = runCatching {
        val ext = f.name.substringAfterLast('.', "").lowercase()
        when {
            ext in VIDEO_EXT -> if (Build.VERSION.SDK_INT >= 29)
                ThumbnailUtils.createVideoThumbnail(f, Size(maxSide, maxSide), null) else null
            ext in IMAGE_EXT -> {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, o)
                if (o.outWidth <= 0 || o.outHeight <= 0) return null
                var s = 1
                while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= maxSide) s *= 2
                BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
            }
            else -> null
        }
    }.getOrNull()

    fun check(f: File): PhotoInfo? {
        val bmp = load(f, 256) ?: return null
        val w = 128; val h = 128
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== bmp) small.recycle()
        bmp.recycle()
        for (i in px.indices) {
            val p = px[i]
            px[i] = ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000
        }
        return PhotoCheck.analyse(px, w, h)
    }
}
