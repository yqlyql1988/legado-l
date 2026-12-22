package io.legado.app.help.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import io.legado.app.data.entities.BookMemoCardImage
import io.legado.app.utils.externalFiles
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

data class StoredBookMemoImage(
    val fileName: String,
    val thumbnailFileName: String,
    val width: Int,
    val height: Int,
)

object BookMemoImageStore {
    private const val DIRECTORY = "memo-images"
    private const val MAX_SIDE = 4096
    private const val THUMB_SIDE = 480

    fun root(context: Context): File = File(context.externalFiles, DIRECTORY)

    fun file(context: Context, fileName: String): File = File(root(context), fileName)

    fun copyFromUri(context: Context, uri: Uri, imageId: String, directory: File): StoredBookMemoImage? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = calculateSample(bounds.outWidth, bounds.outHeight)
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: return null
        val extension = if (resolver.getType(uri).equals("image/png", true)) "png" else "jpg"
        directory.mkdirs()
        val fileName = "$imageId.$extension"
        val thumbnailFileName = "$imageId.thumb.jpg"
        val target = File(directory, fileName)
        val thumbnail = File(directory, thumbnailFileName)
        return runCatching {
            FileOutputStream(target).use { output ->
                check(bitmap.compress(
                    if (extension == "png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
                    90,
                    output,
                ))
            }
            val thumbBitmap = scale(bitmap, THUMB_SIDE)
            FileOutputStream(thumbnail).use { output ->
                check(thumbBitmap.compress(Bitmap.CompressFormat.JPEG, 82, output))
            }
            if (thumbBitmap !== bitmap) thumbBitmap.recycle()
            StoredBookMemoImage(fileName, thumbnailFileName, bitmap.width, bitmap.height)
        }.onFailure {
            target.delete()
            thumbnail.delete()
        }.getOrNull().also {
            bitmap.recycle()
        }
    }

    fun delete(context: Context, image: BookMemoCardImage) {
        file(context, image.fileName).delete()
        file(context, image.thumbnailFileName).delete()
    }

    private fun calculateSample(width: Int, height: Int): Int {
        var sample = 1
        while (max(width / sample, height / sample) > MAX_SIDE) sample *= 2
        return sample
    }

    private fun scale(bitmap: Bitmap, maxSide: Int): Bitmap {
        val side = max(bitmap.width, bitmap.height)
        if (side <= maxSide) return bitmap
        val ratio = maxSide.toFloat() / side
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }
}
