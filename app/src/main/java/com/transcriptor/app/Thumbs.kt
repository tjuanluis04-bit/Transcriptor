package com.transcriptor.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File
import java.io.FileDescriptor

/** Imagen grande de cada video (o la carátula del audio), guardada junto a su transcripción. */
object Thumbs {
    private const val MAX_SIDE = 960

    private fun dir(ctx: Context): File = File(ctx.filesDir, "thumbs").also { it.mkdirs() }

    fun file(ctx: Context, id: String): File = File(dir(ctx), "$id.jpg")

    fun exists(ctx: Context, id: String): Boolean = file(ctx, id).exists()

    fun delete(ctx: Context, id: String) {
        file(ctx, id).delete()
    }

    fun create(ctx: Context, fd: FileDescriptor, id: String): Boolean {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(fd)
            val bitmap = frame(r) ?: cover(r)
            if (bitmap == null) {
                false
            } else {
                file(ctx, id).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                bitmap.recycle()
                true
            }
        } catch (e: Throwable) {
            false
        } finally {
            try {
                r.release()
            } catch (e: Exception) {
                // nada
            }
        }
    }

    private fun frame(r: MediaMetadataRetriever): Bitmap? {
        if (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") return null
        val durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        // Un instante algo avanzado evita los fotogramas negros del principio.
        val timeUs = minOf(durationMs / 10, 15_000L) * 1000L
        return grab(r, timeUs) ?: grab(r, 0L)
    }

    private fun grab(r: MediaMetadataRetriever, timeUs: Long): Bitmap? {
        if (Build.VERSION.SDK_INT >= 27) {
            return r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, MAX_SIDE, MAX_SIDE)
        }
        val full = r.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
        return scale(full)
    }

    private fun cover(r: MediaMetadataRetriever): Bitmap? {
        val bytes = r.embeddedPicture ?: return null
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        return scale(bitmap)
    }

    private fun scale(b: Bitmap): Bitmap {
        val side = maxOf(b.width, b.height)
        if (side <= MAX_SIDE) return b
        val f = MAX_SIDE.toFloat() / side
        return Bitmap.createScaledBitmap(b, (b.width * f).toInt().coerceAtLeast(1), (b.height * f).toInt().coerceAtLeast(1), true)
    }
}
