package org.paperlight.ereader.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream

/**
 * Tiny RAM-aware bitmap cache with RGB_565 support (halves memory footprint on 2 GB RAM devices).
 * Replaces heavy image-loading libraries for ultra-low memory overhead.
 */
class CoverCache(context: Context, private val prefs: PrefsManager) {

    private val maxKb: Int
        get() = if (prefs.lowRamMode) 6 * 1024 else 16 * 1024

    private val cache = object : LruCache<String, Bitmap>(maxKb) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.byteCount / 1024).coerceAtLeast(1)
    }

    val coversDir: File = File(context.filesDir, "covers").apply { mkdirs() }

    /** Fast UI-thread-safe RAM-only lookup (zero disk I/O, prevents flicker & thread hops). */
    fun getFromMemory(path: String?): Bitmap? {
        if (path.isNullOrEmpty()) return null
        return synchronized(cache) {
            cache.get(path)?.takeIf { !it.isRecycled }
        }
    }

    fun get(path: String?): Bitmap? {
        if (path.isNullOrEmpty()) return null
        synchronized(cache) {
            cache.get(path)?.let { if (!it.isRecycled) return it }
        }
        val file = File(path)
        if (!file.exists()) return null
        val bmp = decodeDownsampled(file.absolutePath, reqWidth = 320, reqHeight = 480, lowRam = prefs.lowRamMode)
        if (bmp != null) {
            synchronized(cache) { cache.put(path, bmp) }
        }
        return bmp
    }

    fun currentSizeKb(): Int = synchronized(cache) { cache.size() }

    fun syncMaxSize() {
        synchronized(cache) {
            cache.resize(maxKb)
        }
    }

    fun evictAll() {
        synchronized(cache) { cache.evictAll() }
    }

    fun saveCoverBytes(bookKey: String, bytes: ByteArray): String? {
        return try {
            // Decode as RGB_565 because we immediately encode to opaque JPEG (halves peak RAM, zero visual loss)
            val raw = decodeDownsampledBytes(bytes, reqWidth = 360, reqHeight = 540, lowRam = true) ?: return null
            val outFile = File(coversDir, "${bookKey}.jpg")
            FileOutputStream(outFile).use { fos ->
                raw.compress(Bitmap.CompressFormat.JPEG, 82, fos)
            }
            raw.recycle()
            outFile.absolutePath
        } catch (_: Throwable) {
            null
        }
    }

    fun saveCoverBitmap(bookKey: String, bmp: Bitmap): String? {
        return try {
            val outFile = File(coversDir, "${bookKey}.jpg")
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 82, fos)
            }
            outFile.absolutePath
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        fun decodeDownsampled(path: String, reqWidth: Int, reqHeight: Int, lowRam: Boolean): Bitmap? {
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = computeInSampleSize(bounds, reqWidth, reqHeight)
                    inPreferredConfig = if (lowRam) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeFile(path, opts)
            } catch (_: Throwable) {
                null
            }
        }

        fun decodeDownsampledBytes(bytes: ByteArray, reqWidth: Int, reqHeight: Int, lowRam: Boolean): Bitmap? {
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = computeInSampleSize(bounds, reqWidth, reqHeight)
                    inPreferredConfig = if (lowRam) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            } catch (_: Throwable) {
                null
            }
        }

        private fun computeInSampleSize(opts: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
            val height = opts.outHeight
            val width = opts.outWidth
            var inSampleSize = 1
            if (height > reqHeight || width > reqWidth) {
                val halfHeight = height / 2
                val halfWidth = width / 2
                while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                    inSampleSize *= 2
                }
            }
            return inSampleSize.coerceAtLeast(1)
        }
    }
}
