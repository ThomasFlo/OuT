package com.homestock.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Upper bound (longest side, px) for the bitmap we actually decode in memory.
 * A 50 MP Pixel shot decoded at full size is ~200 MB of ARGB pixels and can
 * OOM; decoding with a power-of-two inSampleSize first keeps it near 2048 px
 * before the final downscale to [maxDim].
 */
private const val DECODE_MAX_DIM = 2048

/**
 * Decode (subsampled), downscale to <= [maxDim], fix EXIF orientation and
 * JPEG-compress for upload. Returns null when the file cannot be decoded or
 * memory runs out, so callers can tell the user instead of crashing.
 */
fun compressImageFile(file: File, maxDim: Int = 800, quality: Int = 80): ByteArray? {
    return try {
        val decoded = decodeSampled(file, DECODE_MAX_DIM) ?: return null
        val scaled = downscale(decoded, maxDim)
        if (scaled !== decoded) decoded.recycle()
        val rotated = applyExifRotation(file, scaled)
        if (rotated !== scaled) scaled.recycle()
        val out = ByteArrayOutputStream()
        rotated.compress(Bitmap.CompressFormat.JPEG, quality, out)
        rotated.recycle()
        out.toByteArray()
    } catch (oom: OutOfMemoryError) {
        null
    } catch (e: Exception) {
        null
    }
}

/**
 * Pull a picked-from-gallery image through the same compression pipeline as
 * a camera shot. Modern phone photos can be 5–10 MB which would waste NAS
 * disk and Android upload time; we copy the URI bytes to a temp file in the
 * app cache, run [compressImageFile], then delete the temp.
 */
fun compressImageUri(
    context: Context,
    uri: Uri,
    maxDim: Int = 800,
    quality: Int = 80,
): ByteArray? {
    val tmp = runCatching { File.createTempFile("gallery", ".img", context.cacheDir) }
        .getOrNull() ?: return null
    return try {
        val copied = context.contentResolver.openInputStream(uri)?.use { input ->
            tmp.outputStream().use { out -> input.copyTo(out) }
        }
        if (copied == null) null else compressImageFile(tmp, maxDim, quality)
    } catch (e: Exception) {
        null
    } catch (oom: OutOfMemoryError) {
        null
    } finally {
        tmp.delete()
    }
}

/** Two-pass decode: read the bounds only, then decode with a power-of-two sample size. */
private fun decodeSampled(file: File, maxDecodeDim: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width <= 0 || height <= 0) return null

    var sample = 1
    val largest = maxOf(width, height)
    while (largest / sample > maxDecodeDim) sample *= 2

    return try {
        BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
    } catch (oom: OutOfMemoryError) {
        // One retry at half the resolution before giving up.
        BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample * 2 },
        )
    }
}

private fun downscale(bitmap: Bitmap, maxDim: Int): Bitmap {
    val w = bitmap.width
    val h = bitmap.height
    val largest = maxOf(w, h)
    if (largest <= maxDim) return bitmap
    val ratio = maxDim.toFloat() / largest
    return Bitmap.createScaledBitmap(
        bitmap,
        (w * ratio).toInt().coerceAtLeast(1),
        (h * ratio).toInt().coerceAtLeast(1),
        true,
    )
}

private fun applyExifRotation(file: File, bitmap: Bitmap): Bitmap {
    val exif = runCatching { ExifInterface(file.absolutePath) }.getOrNull() ?: return bitmap
    val orientation = exif.getAttributeInt(
        ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL,
    )
    val degrees = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> return bitmap
    }
    val matrix = Matrix().apply { postRotate(degrees) }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

/**
 * Store photo paths relative ("/photos/x.jpg", as returned by the upload
 * endpoint once prefixed with the NAS base URL) so a NAS address change
 * keeps them valid.
 */
fun relativePhotoPath(url: String): String =
    if (url.contains("/photos/")) "/photos/" + url.substringAfter("/photos/") else url
