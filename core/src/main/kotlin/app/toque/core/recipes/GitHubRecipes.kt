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

    data class Snapshot(val sha: String, val recipes: List<Recipe>)

    /** Null means up to date. No write until every file has passed validation. */
    fun fetch(name: String, previous: String, get: (String, Int, String) -> String): Snapshot? {
        require(repository(name) == name)
        val api = "https://api.github.com/repos/$name"
        val sha = get("$api/commits/HEAD", 128, "application/vnd.github.sha").trim()
        require(commit.matches(sha))
        if (sha == previous) return null
        val root = Json.parse(get("$api/git/trees/$sha?recursive=1", 1024 * 1024, "application/json")).obj()
        require(root["truncated"] == false)
        val paths = root["tree"].list().mapNotNull { item ->
            val entry = item.obj()
            val path = entry.str("path") ?: return@mapNotNull null
            if (path != "recettes.json" && !(path.startsWith("recettes/") && path.endsWith(".json"))) return@mapNotNull null
            require(entry["type"] == "blob" && entry["mode"] in listOf("100644", "100755"))
            require(path.length <= 240 && path.split('/').none { it.isEmpty() || it == "." || it == ".." || '\\' in it })
            path
        }
        require(paths.size in 1..100)
        val all = ArrayList<Recipe>()
        val seen = HashSet<String>()
        var remaining = 2 * 1024 * 1024
        for (path in paths) {
            val encoded = path.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
            try {
                val text = get("https://raw.githubusercontent.com/$name/$sha/$encoded", minOf(remaining, 256 * 1024), "text/plain")
                remaining -= text.toByteArray().size
                require(remaining >= 0)
                val file = Json.parse(text).obj()
                require(file["format"] == RecipeCodec.FORMAT && file["recipes"].list().isNotEmpty())
                for (value in file["recipes"].list()) {
                    val recipe = decode(name, value.obj())
                    require(seen.add(recipe.id) && all.size < 500)
                    all.add(recipe)
                }
            } catch (e: Exception) {
                throw IllegalArgumentException(path, e)
            }
        }
        return Snapshot(sha, all)
    }

    // RecipeCodec normally tolerates missing or malformed fields in local backups. A remote
    // update must never silently omit an instruction or reinterpret a machine setting.
    private fun decode(name: String, raw: Map<String, Any?>): Recipe {
        val key = raw["id"] as? String ?: error("id")
        require(id.matches(key) && raw["title"] is String)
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
