package app.toque.recipes

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.toque.ExtraRoots
import app.toque.TimeSync
import app.toque.Logbook
import app.toque.core.i18n.tr
import app.toque.core.recipes.GitHubRecipes
import java.io.ByteArrayOutputStream
import java.net.URL
import java.text.DateFormat
import java.util.Date
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread

/** One writer for manual sync, foreground polling and unlink. Operations start on the main thread. */
class GitHubSync(
    private val app: Context,
    private val recipes: RecipeRepo,
    private val log: Logbook,
    private val decodePhoto: ((ByteArray) -> android.graphics.Bitmap?)? = null,
    private val downloadPhoto: ((String, Int) -> ByteArray)? = null,
    private val download: ((String, Int, String) -> String)? = null,
) {
    private val store = app.getSharedPreferences("github-recipes", 0)
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()
    private val nextCheck = mutableMapOf<String, Long>()
    // A preference entry per repository. Migrate the first single-repository prototype once.
    init {
        val old = store.getString("name", null)
        if (old != null && GitHubRecipes.repository(old) == old) {
            store.edit().putString("sha:$old", "").remove("name").remove("commit").remove("status").apply()
        }
    }

    val names: List<String> get() = store.all.keys.filter { it.startsWith("sha:") }.map { it.substring(4) }.sorted()
    var error = ""
        private set
    var busy = false
        private set
    var automatic: Boolean
        get() = store.getBoolean("auto", true)
        set(value) { store.edit().putBoolean("auto", value).apply() }

    fun status(name: String): String = store.getString("status:$name", "").orEmpty()

    fun onChange(listener: () -> Unit): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    private fun changed() = listeners.toList().forEach { it() }

    /** Called by the foreground minute timer, including after a cold launch. */
    fun consider() {
        if (!automatic || busy || !TimeSync.plausible()) return
        val now = SystemClock.elapsedRealtime()
        runTask(names.filter { now >= (nextCheck[it] ?: 0L) })
    }

    fun unlink(name: String) = runTask(listOf(name), remove = true)
    fun sync(name: String) = runTask(listOf(name))
    fun syncAll() = runTask(names)

    private fun update(name: String) {
        // The first photo-aware sync must also check previously linked repositories.
        val old = if (store.getBoolean("safePhotos:$name", false)) store.getString("sha:$name", "").orEmpty() else ""
        val snapshot = GitHubRecipes.fetch(name, old, download ?: ::get)
        var complete = true
        if (snapshot != null) {
            IsolatedPhotos(app).use { worker ->
                complete = GitHubPhotos.sync(recipes, snapshot.photos, log, decodePhoto ?: worker::decode) { url, size ->
                    downloadPhoto?.invoke(url, size) ?: bytes(url, size, "image/*")
                }
            }
            recipes.replaceGitHub(name, snapshot.recipes)
        }
        val stamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())
        store.edit().putString("sha:$name", snapshot?.sha ?: old).remove("photos:$name").putBoolean("safePhotos:$name", complete)
            .putString("status:$name", tr("Dernière synchro le %s", stamp)).commit()
    }

    private fun runTask(targets: List<String>, remove: Boolean = false) {
        if (busy || targets.isEmpty()) return
        busy = true
        error = ""
        changed()
        thread(name = "toque-github") {
            val due = mutableMapOf<String, Long>()
            var failure = ""
            try {
                for (name in targets) {
                    try {
                        if (remove) {
                            recipes.replaceGitHub(name, emptyList())
                            store.edit().remove("sha:$name").remove("photos:$name").remove("safePhotos:$name").remove("status:$name").commit()
                        } else update(name)
                        due[name] = SystemClock.elapsedRealtime() + 3_600_000L
                    } catch (e: Exception) {
                        log.write("GitHub", "$name $e " + e.cause)
                        val message = tr("Synchronisation impossible : %s", e.message.orEmpty().take(160))
                        if (name in names) store.edit().putString("status:$name", message).apply()
                        else failure = "$name · $message"
                        due[name] = SystemClock.elapsedRealtime() + 900_000L
                    }
                }
            } finally {
                main.post {
                    if (remove) nextCheck.keys.removeAll(targets.toSet()) else nextCheck.putAll(due)
                    busy = false
                    error = failure
                    changed()
                }
            }
        }
    }

    private fun get(url: String, limit: Int, accept: String): String =
        bytes(url, limit, accept).decodeToString(throwOnInvalidSequence = true)

    private fun bytes(url: String, limit: Int, accept: String): ByteArray {
        val c = URL(url).openConnection() as HttpsURLConnection
        try {
            c.sslSocketFactory = ExtraRoots.socketFactory(app)
            c.instanceFollowRedirects = false
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.setRequestProperty("User-Agent", "Toque-Recipes")
            c.setRequestProperty("Accept", accept)
            check(c.responseCode == 200) { "GitHub HTTP " + c.responseCode }
            val out = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(out.size() + n <= limit)
                    out.write(buffer, 0, n)
                }
            }
            return out.toByteArray()
        } finally {
            c.disconnect()
        }
    }
}
