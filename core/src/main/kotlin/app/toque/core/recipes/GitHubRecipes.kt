package app.toque.core.recipes

import app.toque.core.json.Json
import app.toque.core.json.list
import app.toque.core.json.obj
import app.toque.core.json.str
import java.net.URLEncoder
import java.util.Locale

/** One public repository, no credentials. All files come from the same immutable commit. */
object GitHubRecipes {
    const val PREFIX = "github-"
    private val repo = Regex("[a-z0-9][a-z0-9-]{0,38}/[a-z0-9_.-]{1,100}")
    private val id = Regex("[a-zA-Z0-9][a-zA-Z0-9_-]{0,79}")
    private val commit = Regex("[0-9a-f]{40}")

    fun repository(input: String): String? {
        val name = input.trim().lowercase(Locale.ROOT).removePrefix("https://github.com/")
            .removeSuffix("/").removeSuffix(".git")
        return name.takeIf { repo.matches(it) && it.substringAfter('/') !in setOf(".", "..") }
    }

    fun prefix(name: String): String {
        require(repository(name) == name)
        return "$PREFIX$name/"
    }

    fun origin(recipe: Recipe): String = recipe.id.removePrefix(PREFIX).substringBeforeLast('/')

    const val MAX_PHOTO_BYTES = 6 * 1024 * 1024
    private val extensions = listOf("jpg", "jpeg", "png", "webp")
    data class Photo(val file: String, val url: String, val size: Int)
    data class Snapshot(val sha: String, val recipes: List<Recipe>, val photos: List<Photo>)

    private fun rawUrl(name: String, sha: String, path: String): String {
        val encoded = path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        return "https://raw.githubusercontent.com/$name/$sha/$encoded"
    }

    private fun regular(entry: Map<String, Any?>, path: String): Boolean =
        entry["type"] == "blob" && entry["mode"] in listOf("100644", "100755") &&
            path.length <= 240 && path.split('/').none { part ->
                part.isEmpty() || part == "." || part == ".." || '\\' in part || part.any { it.isISOControl() }
            }

    // Only actual files from this commit. No remote URLs, redirects, symlinks or local paths.
    private fun photo(name: String, sha: String, entry: Map<String, Any?>, path: String): Photo? {
        if (!regular(entry, path) || path.substringAfterLast('.').lowercase() !in extensions) return null
        val blob = (entry["sha"] as? String)?.takeIf { commit.matches(it) } ?: return null
        val size = (entry["size"] as? Long)?.takeIf { it in 1L..MAX_PHOTO_BYTES.toLong() } ?: return null
        return Photo("github-$blob.webp", rawUrl(name, sha, path), size.toInt())
    }

    /** Null means up to date. No write until every file has passed validation. */
    fun fetch(name: String, previous: String, get: (String, Int, String) -> String): Snapshot? {
        require(repository(name) == name)
        val api = "https://api.github.com/repos/$name"
        val sha = get("$api/commits/HEAD", 128, "application/vnd.github.sha").trim()
        require(commit.matches(sha))
        if (sha == previous) return null
        val root = Json.parse(get("$api/git/trees/$sha?recursive=1", 1024 * 1024, "application/json")).obj()
        require(root["truncated"] == false)
        val available = HashMap<String, Photo>()
        val used = LinkedHashMap<String, Photo>()
        val paths = root["tree"].list().mapNotNull { item ->
            val entry = item.obj()
            val path = entry.str("path") ?: return@mapNotNull null
            if (path.startsWith("images/")) {
                photo(name, sha, entry, path)?.let { available[path] = it }
                return@mapNotNull null
            }
            if (path != "recettes.json" && !(path.startsWith("recettes/") && path.endsWith(".json"))) return@mapNotNull null
            require(regular(entry, path))
            path
        }
        require(paths.size in 1..100)
        val all = ArrayList<Recipe>()
        val seen = HashSet<String>()
        var remaining = 2 * 1024 * 1024
        for (path in paths) {
            try {
                val text = get(rawUrl(name, sha, path), minOf(remaining, 256 * 1024), "text/plain")
                remaining -= text.toByteArray().size
                require(remaining >= 0)
                val file = Json.parseRecipeFile(text).obj()
                require(file["format"] == RecipeCodec.FORMAT && file["recipes"].list().isNotEmpty())
                for (value in file["recipes"].list()) {
                    val recipe = decode(name, value.obj())
                    require(seen.add(recipe.id) && all.size < 500)
                    val explicit = value.obj()["image"] as? String
                    val key = recipe.id.substringAfterLast('/')
                    val image = if (explicit.isNullOrBlank()) {
                        extensions.firstNotNullOfOrNull { available["images/$key.$it"] }
                    } else available[explicit]
                    if (image != null) used[image.file] = image
                    all.add(if (image == null) recipe else recipe.copy(image = image.file))
                }
            } catch (e: Exception) {
                throw IllegalArgumentException(path, e)
            }
        }
        return Snapshot(sha, all, used.values.toList())
    }

    // Keep instructions legible and prevent imported text from changing the visual reading order.
    private fun checkText(value: Any?) {
        when (value) {
            is List<*> -> value.forEach(::checkText)
            is Map<*, *> -> value.values.forEach(::checkText)
            is String -> require(value.length <= 4096 && value.none {
                (it.isISOControl() && it !in "\t\n\r") || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069'
            })
        }
    }

    // RecipeCodec normally tolerates missing or malformed fields in local backups. A remote
    // update must never silently omit an instruction or reinterpret a machine setting.
    private fun decode(name: String, raw: Map<String, Any?>): Recipe {
        val key = raw["id"] as? String ?: error("id")
        require(id.matches(key) && raw["title"] is String)
        checkText(raw)
        require((raw["title"] as String).length <= 180)
        require(raw["steps"].list().size in 1..200 && raw["tags"].list().size <= 64)
        require(raw["ingredients"].list().size <= 40 &&
            raw["ingredients"].list().sumOf { it.obj()["items"].list().size } <= 200)
        for (field in listOf("servings", "prepMinutes", "totalMinutes", "difficulty")) {
            if (field in raw) require(raw[field] is Long && (raw[field] as Long) in 0L..10080L)
        }
        if ("difficulty" in raw) require((raw["difficulty"] as Long) in 1L..3L)
        val r = requireNotNull(RecipeCodec.fromMap(raw))
        require(r.steps.isNotEmpty() && r.steps.size == raw["steps"].list().size && r.steps.size <= 200)
        for ((i, step) in r.steps.withIndex()) {
            val data = raw["steps"].list()[i].obj()
            require(data["text"] is String && step.text.isNotBlank())
            if (data["weigh"] != null) {
                val grams = requireNotNull(step.weigh).grams
                require(data["weigh"].obj()["grams"] == grams.toLong())
            }
            if (data["machine"] != null) {
                val machine = requireNotNull(step.machine)
                require(machine.pulses in 0..10)
                val canonical = RecipeCodec.machineMap(machine)
                for ((field, value) in data["machine"].obj()) {
                    val expected = canonical[field] ?: error(field)
                    require(value == (if (expected is Int) expected.toLong() else expected))
                }
            }
        }
        if ("ingredients" in raw) {
            require(raw["ingredients"] is List<*> && r.ingredients.size == raw["ingredients"].list().size)
            r.ingredients.forEachIndexed { i, group ->
                require(group.items.size == raw["ingredients"].list()[i].obj()["items"].list().size)
            }
        }
        val author = raw["author"] ?: ""
        require(author is String && author.length <= 80 && author.none { it.isISOControl() })
        val clean = r.copy(
            id = prefix(name) + key, author = author.trim(), source = RecipeSource.GITHUB, favorite = false, image = "",
            devices = emptyList(), rating = 0.0, ratingCount = 0,
            servings = if ("servings" in raw) r.servings else 1,
            steps = r.steps.map { it.copy(needsReview = it.machine != null, reviewAlone = it.machine != null) },
        )
        require(RecipeRules.check(clean) == null)
        return clean
    }
}
