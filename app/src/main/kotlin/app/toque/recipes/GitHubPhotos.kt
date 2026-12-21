package app.toque.recipes

import android.graphics.Bitmap
import app.toque.Logbook
import app.toque.core.recipes.GitHubRecipes
import java.io.File

/** The cache key is the Git blob id, independent of the recipe, repository and commit. */
internal object GitHubPhotos {
    val cacheName = Regex("github-[0-9a-f]{40}\\.webp")

    /** A failed photo must not prevent a recipe from being used. Retry network failures next time. */
    fun sync(repo: RecipeRepo, photos: List<GitHubRecipes.Photo>, log: Logbook, decode: (ByteArray) -> Bitmap?, read: (String, Int) -> ByteArray): Boolean {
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
                val image = try {
                    decode(data)
                } catch (e: Exception) {
                    // A broken or stalled isolated service should cost at most one timeout per sync.
                    log.write("GitHub", "Photo service unavailable: " + e.javaClass.simpleName)
                    return false
                }
                if (image == null) log.write("GitHub", "Photo illisible : " + photo.file)
                else {
                    save(image, dest)
                    repo.photoSaved(dest.name)
                }
            } catch (e: Exception) {
                complete = false
                log.write("GitHub", photo.file + " : " + e.message)
            }
        }
        return complete
    }

    // Only re-encode bounded raw pixels. Never give the original bytes to the UI process codecs.
    private fun save(bitmap: Bitmap, dest: File) {
        val tmp = File(dest.parentFile, dest.name + ".part")
        try {
            @Suppress("DEPRECATION")
            check(tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.WEBP, 84, it) })
            check(tmp.length() > 0 && tmp.renameTo(dest))
        } finally {
            bitmap.recycle()
            tmp.delete()
        }
    }
}
