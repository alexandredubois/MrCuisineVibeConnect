package app.toque.recipes

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import app.toque.Logbook
import app.toque.core.recipes.GitHubRecipes
import java.io.File

/** The cache key is the Git blob id, independent of the recipe, repository and commit. */
internal object GitHubPhotos {
    private const val EDGE = 1024
    val cacheName = Regex("github-[0-9a-f]{40}\\.webp")

    /** A failed photo must not prevent a recipe from being used. Retry network failures next time. */
    fun sync(repo: RecipeRepo, photos: List<GitHubRecipes.Photo>, log: Logbook, read: (String, Int) -> ByteArray): Boolean {
        var budget = 32 * 1024 * 1024
        var complete = true
        for (photo in photos) {
            val dest = File(repo.imagesDir, photo.file)
            if (dest.length() > 0) continue
            if (photo.size > budget) {
                complete = false
                continue
            }
            budget -= photo.size
            try {
                val data = read(photo.url, photo.size)
                check(data.size == photo.size)
                if (save(data, dest)) repo.photoSaved(dest.name)
                else log.write("GitHub", "Photo illisible : " + photo.file)
            } catch (e: Exception) {
                complete = false
                log.write("GitHub", photo.file + " : " + e.message)
            }
        }
        return complete
    }

    private fun save(data: ByteArray, dest: File): Boolean {
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, info)
        if (info.outMimeType !in listOf("image/jpeg", "image/png", "image/webp") ||
            info.outWidth !in 1..16384 || info.outHeight !in 1..16384) return false
        // Bound both dimensions, including tall portraits, before allocating pixels on the Connect.
        var sample = 1
        while (maxOf(info.outWidth, info.outHeight) / sample >= 2 * EDGE) sample *= 2
        val tmp = File(dest.parentFile, dest.name + ".part")
        var bitmap = BitmapFactory.decodeByteArray(data, 0, data.size,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: return false
        try {
            val matrix = Matrix()
            val scale = minOf(1f, EDGE.toFloat() / maxOf(bitmap.width, bitmap.height))
            matrix.setScale(scale, scale)
            if (info.outMimeType == "image/jpeg") {
                // Android 6 only accepts a path for EXIF. The raw file is never published in the cache.
                tmp.writeBytes(data)
                val orientation = try {
                    ExifInterface(tmp.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
                } catch (_: java.io.IOException) { 1 }
                when (orientation) {
                    2 -> matrix.postScale(-1f, 1f)
                    3 -> matrix.postRotate(180f)
                    4 -> matrix.postScale(1f, -1f)
                    5 -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
                    6 -> matrix.postRotate(90f)
                    7 -> { matrix.postRotate(90f); matrix.postScale(1f, -1f) }
                    8 -> matrix.postRotate(270f)
                }
            }
            if (!matrix.isIdentity) {
                val resized = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (resized !== bitmap) bitmap.recycle()
                bitmap = resized
            }
            @Suppress("DEPRECATION")
            check(tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.WEBP, 84, it) })
            check(tmp.length() > 0 && tmp.renameTo(dest))
            return true
        } finally {
            bitmap.recycle()
            tmp.delete()
        }
    }
}
