/**
 * AppWallpaperStorage — Internal storage persistence and bounded decoding for custom app wallpapers.
 *
 * @remarks
 * Copies user-picked images into app-private `filesDir` as downsampled WebP files so wallpaper
 * loading remains fast, survives external gallery/SAF permission revocation, and avoids OOM on
 * high-megapixel photos. Hardware bitmaps are disabled during `ImageDecoder` decoding so
 * `Bitmap.compress` can serialize safely.
 *
 * @see SettingsPreferencesRepository
 */
@file:Suppress("ExifInterface")

package com.quandot.musicplayer.core.common

// External SDK / Jetpack / third-party libraries
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import androidx.core.graphics.scale
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

// Internal modules

import com.quandot.musicplayer.core.database.SettingsPreferencesRepository

// ═══ Constants ═══
private const val WALLPAPER_DIR_NAME = "app_wallpaper"
private const val WALLPAPER_FILE_PREFIX = "wallpaper_"
private const val WALLPAPER_FILE_EXT = ".webp"
private const val WALLPAPER_TMP_NAME = "wallpaper_tmp.webp"
private const val MAX_WALLPAPER_DIMENSION_PX = 1920
private const val MAX_BACKUP_WALLPAPER_BYTES = 8 * 1024 * 1024
private const val WEBP_QUALITY = 90

// ═══ Public API ═══
object AppWallpaperStorage {

    /**
     * Decodes, downsamples, and atomically persists an image from [sourceUri] into internal storage.
     * Must be called on a background/IO thread.
     */
    fun saveFromUri(context: Context, sourceUri: Uri): Pair<String, Bitmap>? {
        return runCatching {
            val decoded = decodeBoundedBitmap(context, sourceUri) ?: return null
            persistDecodedWallpaperBitmap(context, decoded)
        }.onFailure { err ->
            PDLog.e(PDLog.UI, "WALLPAPER_SAVE_ERR", "err=${err.message}", err)
        }.getOrNull()
    }

    /**
     * Reads the persisted WebP wallpaper bytes for backup export if within size bounds.
     * Must be called on a background/IO thread.
     */
    fun readSavedBytes(filePath: String?): ByteArray? {
        if (filePath.isNullOrBlank()) return null
        return runCatching {
            val file = File(filePath)
            if (!file.exists() || !file.isFile) return null
            val len = file.length()
            if (len <= 0L || len > MAX_BACKUP_WALLPAPER_BYTES) return null
            file.readBytes()
        }.onFailure { err ->
            PDLog.e(PDLog.UI, "WALLPAPER_EXPORT_ERR", "err=${err.message}", err)
        }.getOrNull()
    }

    /**
     * Validates, downsamples if needed, and atomically writes backed-up wallpaper [imageBytes]
     * into internal storage. Must be called on a background/IO thread.
     */
    fun saveFromBytes(context: Context, imageBytes: ByteArray): Pair<String, Bitmap>? {
        if (imageBytes.isEmpty() || imageBytes.size > MAX_BACKUP_WALLPAPER_BYTES) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, MAX_WALLPAPER_DIMENSION_PX)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val sampled = BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, decodeOpts)
                ?: return null
            val bounded = scaleDownIfNeeded(sampled)
            persistDecodedWallpaperBitmap(context, bounded)
        }.onFailure { err ->
            PDLog.e(PDLog.UI, "WALLPAPER_RESTORE_ERR", "err=${err.message}", err)
        }.getOrNull()
    }

    /**
     * Loads a previously saved wallpaper bitmap from [filePath]. Must be called on a background/IO thread.
     */
    fun loadBitmap(filePath: String?): Bitmap? {
        if (filePath.isNullOrBlank()) return null
        return runCatching {
            val file = File(filePath)
            if (!file.exists() || !file.isFile || file.length() <= 0L) return null
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        }.onFailure { err ->
            PDLog.e(PDLog.UI, "WALLPAPER_LOAD_ERR", "err=${err.message}", err)
        }.getOrNull()
    }

    /**
     * Deletes all persisted wallpaper files from internal storage. Must be called on a background/IO thread.
     */
    fun clearSavedFiles(context: Context) {
        runCatching {
            val dir = File(context.filesDir, WALLPAPER_DIR_NAME)
            if (dir.exists()) {
                dir.listFiles()?.forEach { it.delete() }
            }
        }.onFailure { err ->
            PDLog.e(PDLog.UI, "WALLPAPER_CLEAR_ERR", "err=${err.message}", err)
        }
    }

    // ═══ Private Helpers ═══
    private fun persistDecodedWallpaperBitmap(context: Context, decoded: Bitmap): Pair<String, Bitmap> {
        val dir = File(context.filesDir, WALLPAPER_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }
        val tmpFile = File(dir, WALLPAPER_TMP_NAME)
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        FileOutputStream(tmpFile).use { out ->
            if (!decoded.compress(format, WEBP_QUALITY, out)) {
                error("Failed to compress wallpaper bitmap")
            }
            out.flush()
        }

        val finalFile = File(dir, "$WALLPAPER_FILE_PREFIX${System.currentTimeMillis()}$WALLPAPER_FILE_EXT")
        if (!tmpFile.renameTo(finalFile)) {
            tmpFile.copyTo(finalFile, overwrite = true)
            tmpFile.delete()
        }

        dir.listFiles()?.forEach { file ->
            if (file.name != finalFile.name) {
                file.delete()
            }
        }

        return finalFile.absolutePath to decoded
    }

    private fun scaleDownIfNeeded(sampled: Bitmap): Bitmap {
        val maxDim = max(sampled.width, sampled.height)
        if (maxDim <= MAX_WALLPAPER_DIMENSION_PX) return sampled
        val scale = MAX_WALLPAPER_DIMENSION_PX.toFloat() / maxDim.toFloat()
        val targetW = (sampled.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (sampled.height * scale).roundToInt().coerceAtLeast(1)
        val resized = sampled.scale(targetW, targetH)
        if (resized !== sampled) {
            sampled.recycle()
        }
        return resized
    }
    private fun decodeBoundedBitmap(context: Context, sourceUri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, sourceUri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                // Software allocator is required because hardware bitmaps cannot be compressed to disk.
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val width = info.size.width
                val height = info.size.height
                val maxDim = max(width, height)
                if (maxDim > MAX_WALLPAPER_DIMENSION_PX && maxDim > 0) {
                    val scale = MAX_WALLPAPER_DIMENSION_PX.toFloat() / maxDim.toFloat()
                    val targetW = (width * scale).roundToInt().coerceAtLeast(1)
                    val targetH = (height * scale).roundToInt().coerceAtLeast(1)
                    decoder.setTargetSize(targetW, targetH)
                }
            }
        }
        return decodeBoundedBitmapLegacy(context, sourceUri)
    }

    private fun decodeBoundedBitmapLegacy(context: Context, sourceUri: Uri): Bitmap? {
        val resolver = context.contentResolver
        val orientation = resolver.openInputStream(sourceUri)?.use { stream ->
            runCatching {
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(sourceUri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, MAX_WALLPAPER_DIMENSION_PX)
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val sampled = resolver.openInputStream(sourceUri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        val maxDim = max(sampled.width, sampled.height)
        val scaled = if (maxDim > MAX_WALLPAPER_DIMENSION_PX && maxDim > 0) {
            val scale = MAX_WALLPAPER_DIMENSION_PX.toFloat() / maxDim.toFloat()
            val targetW = (sampled.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (sampled.height * scale).roundToInt().coerceAtLeast(1)
            val resized = sampled.scale(targetW, targetH)
            if (resized !== sampled) {
                sampled.recycle()
            }
            resized
        } else {
            sampled
        }

        val matrix = exifMatrix(orientation) ?: return scaled
        val oriented = Bitmap.createBitmap(scaled, 0, 0, scaled.width, scaled.height, matrix, true)
        if (oriented !== scaled) {
            scaled.recycle()
        }
        return oriented
    }

    private fun calculateInSampleSize(width: Int, height: Int, maxDimension: Int): Int {
        var inSampleSize = 1
        var currentMax = max(width, height)
        while (currentMax / 2 >= maxDimension) {
            currentMax /= 2
            inSampleSize *= 2
        }
        return inSampleSize
    }

    private fun exifMatrix(orientation: Int): Matrix? {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return null
        }
        return matrix
    }
}
