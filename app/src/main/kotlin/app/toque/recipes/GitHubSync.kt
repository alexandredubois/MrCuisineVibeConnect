package app.toque.recipes

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.toque.ExtraRoots
import app.toque.TimeSync
import app.toque.ToqueApp
import app.toque.core.i18n.tr
import app.toque.core.recipes.GitHubRecipes
import java.io.ByteArrayOutputStream
import java.net.URL
import java.text.DateFormat
import java.util.Date
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread

/** One writer for manual sync, foreground polling and unlink. Operations start on the main thread. */
class GitHubSync(private val app: ToqueApp) {
    private val store = app.getSharedPreferences("github-recipes", 0)
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()
    private var nextCheck = 0L
    val name get() = store.getString("name", "").orEmpty()
    var busy = false
        private set
    var automatic: Boolean
        get() = store.getBoolean("auto", true)
        set(value) { store.edit().putBoolean("auto", value).apply() }

    val status get() = if (busy) tr("Synchronisation en cours…") else store.getString("status", "").orEmpty()

    fun onChange(listener: () -> Unit): () -> Unit {
        listeners.add(listener)
        return { listeners.remove(listener) }
    }

    private fun changed() = listeners.toList().forEach { it() }

    /** Called by the foreground minute timer, including after a cold launch. */
    fun consider() {
        if (automatic && name.isNotEmpty() && TimeSync.plausible() && SystemClock.elapsedRealtime() >= nextCheck) sync()
    }

    fun unlink() = runTask {
        app.recipes.replaceGitHub(emptyList())
        store.edit().clear().commit()
    }

    fun sync(repository: String = name) = runTask {
        val old = if (repository == name) store.getString("commit", "").orEmpty() else ""
        val snapshot = GitHubRecipes.fetch(repository, old, ::get)
        val edit = store.edit()
        if (snapshot != null) {
            app.recipes.replaceGitHub(snapshot.recipes)
            edit.putString("name", repository).putString("commit", snapshot.sha)
        }
        val stamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())
        edit.putString("status", tr("Dernière synchro le %s", stamp)).commit()
    }

    private fun runTask(work: () -> Unit) {
        if (busy) return
        busy = true
        changed()
        thread(name = "toque-github") {
            var ok = false
            try {
                work()
                ok = true
            } catch (e: Exception) {
                val detail = e.message.orEmpty().take(160)
                app.log.write("GitHub", e.toString() + " " + e.cause)
                store.edit().putString("status", tr("Synchronisation impossible : %s", detail)).apply()
            } finally {
                main.post {
                    nextCheck = SystemClock.elapsedRealtime() + if (ok) 3_600_000L else 900_000L
                    busy = false
                    changed()
                }
            }
        }
    }

    private fun get(url: String, limit: Int, accept: String): String {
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
            return out.toByteArray().decodeToString(throwOnInvalidSequence = true)
        } finally {
            c.disconnect()
        }
    }
}
