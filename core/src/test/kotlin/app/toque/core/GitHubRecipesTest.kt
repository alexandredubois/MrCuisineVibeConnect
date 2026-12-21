package app.toque.core

import app.toque.core.recipes.*
import org.junit.Assert.*
import org.junit.Test

class GitHubRecipesTest {
    private val sha = "a".repeat(40)
    private val name = "chef/ma-cuisine"
    private val entry = """{"path":"recettes/Été/ma recette.json","type":"blob","mode":"100644"}"""
    private val file = """{"format":"toque-recettes-1","recipes":[{
        "id":"sauce","title":"Sauce","source":"user","image":"../private","favorite":true,
        "steps":[{"text":"Peser","weigh":{"grams":50}},{"text":"Remuer","needsReview":false,
        "machine":{"program":"manuel","seconds":30,"speed":2,"tempC":0}}]}]}"""

    private fun fetch(text: String = file, entries: String = entry, truncated: Boolean = false) =
        GitHubRecipes.fetch(name, "") { url, _, _ ->
            when (url) {
                "https://api.github.com/repos/$name/commits/HEAD" -> sha
                "https://api.github.com/repos/$name/git/trees/$sha?recursive=1" ->
                    """{"tree":[$entries],"truncated":$truncated}"""
                "https://raw.githubusercontent.com/$name/$sha/recettes/%C3%89t%C3%A9/ma%20recette.json" -> text
                else -> throw AssertionError(url)
            }
        }!!

    @Test fun onlyGitHub() {
        assertEquals(name, GitHubRecipes.repository(" https://github.com/Chef/Ma-Cuisine.git "))
        assertEquals(name, GitHubRecipes.repository("chef/ma-cuisine"))
        for (bad in listOf("https://evil.org/a/b", "a/..", "a/b/c", "a/b?ref=x", "a/b#x", "a/@x"))
            assertNull(GitHubRecipes.repository(bad))
    }

    @Test fun immutableAndReviewed() {
        val s = fetch()
        assertEquals(sha, s.sha)
        val r = s.recipes.single()
        assertEquals("github-chef/ma-cuisine/sauce", r.id)
        assertEquals(RecipeSource.GITHUB, r.source)
        assertEquals("", r.image)
        assertFalse(r.favorite)
        assertEquals(50, r.steps.first().weigh!!.grams)
        assertTrue(r.steps.last().needsReview && r.steps.last().reviewAlone)
        assertEquals(r.id, fetch(file.replace("Sauce", "Sauce maison")).recipes.single().id)
        assertEquals(RecipeSource.GITHUB, ChipSelection(user = true).tap(RecipeChip.GITHUB).filter.source)
        assertFalse(ChipSelection(github = true).tap(RecipeChip.MEALIE).github)
    }

    @Test fun familyRecipesKeepTheirAuthorAndSource() {
        val r = fetch(file.replace("\"source\"", "\"author\":\"  Mélanie  \",\"source\"")).recipes.single()
        assertEquals("Mélanie", r.author)
        assertEquals(name, GitHubRecipes.origin(r))
        val index = SearchIndex(listOf(r))
        assertEquals(r.id, index.search("melanie").single().entry.id)
        assertEquals(r.id, index.search("chef").single().entry.id)
        assertEquals("", fetch().recipes.single().author)
        assertThrows(IllegalArgumentException::class.java) {
            fetch(file.replace("\"source\"", "\"author\":42,\"source\""))
        }
    }

    @Test fun photosBelongToThisCommitAndOnlyUsedBlobsAreFetched() {
        val blob = "b".repeat(40)
        val photo = """{"path":"images/sauce.jpg","type":"blob","mode":"100644","sha":"$blob","size":300}"""
        val plain = file.replace("../private", "")
        val s = fetch(plain, "$entry,$photo")
        assertEquals("github-$blob.webp", s.recipes.single().image)
        assertEquals(s.photos.single().file, s.recipes.single().image)
        assertEquals("https://raw.githubusercontent.com/$name/$sha/images/sauce.jpg", s.photos.single().url)
        val nested = photo.replace("sauce.jpg", "Été/ma sauce.PNG")
        val exact = fetch(file.replace("../private", "images/Été/ma sauce.PNG"), "$entry,$nested")
        assertTrue(exact.photos.single().url.endsWith("/images/%C3%89t%C3%A9/ma%20sauce.PNG"))
        val shared = plain.replace("\"image\":\"\"", "\"image\":\"images/sauce.jpg\"")
        val second = shared.substringAfter("\"recipes\":[").substringBeforeLast("]").replace("\"sauce\"", "\"sauce2\"")
        assertEquals(1, fetch(shared.dropLast(2) + "," + second + "]}", "$entry,$photo").photos.size)
        assertTrue(fetch(file, "$entry,$photo").photos.isEmpty())
        assertTrue(fetch(plain, "$entry,$nested").photos.isEmpty())
        for (invalid in listOf(photo.replace("100644", "120000"), photo.replace("300", "99999999"),
            photo.replace(blob, "../../bad"), photo.replace("sauce.jpg", "../sauce.jpg"))) {
            assertTrue(fetch(plain, "$entry,$invalid").photos.isEmpty())
        }
        assertTrue(fetch(file.replace("../private", "https://example.com/sauce.jpg"), "$entry,$photo").photos.isEmpty())
        val changed = fetch(plain, "$entry," + photo.replace(blob, "c".repeat(40)))
        assertNotEquals(s.recipes.single().image, changed.recipes.single().image)
    }

    @Test fun unchangedSkipsFiles() {
        var requests = 0
        assertNull(GitHubRecipes.fetch(name, sha) { _, _, _ -> requests++; sha })
        assertEquals(1, requests)
    }

    @Test fun repeatedKeysOrOutOfRangeValuesCannotChangeTheDisplayedRecipe() {
        for (bad in listOf(
            file.replace("\"speed\":2", "\"speed\":1,\"speed\":2"),
            file.replace("\"speed\":2", "\"speed\":02"),
            file.replace("\"title\":", "\"servings\":4294967300,\"title\":"),
            file.replace("Sauce", "Sauce\\u202E"),
            file.replace("Remuer", "a".repeat(4097)),
            file.replace("\"seconds\":30", "\"seconds\":30,\"pulses\":11")
        )) assertThrows(IllegalArgumentException::class.java) { fetch(bad) }
    }

    @Test fun brokenOrPartialSnapshotRejected() {
        for (bad in listOf("{}", file.replace("manuel", "bogus"), file.replace("30", "-1"),
            file.replace("50", "0"), file.replace("30", "30.1"), file.replace("sauce", "../mine"),
            file.replace("speed", "speeed"), file.replace("speed\":2", "speed\":99"))) {
            assertThrows(Exception::class.java) { fetch(bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { fetch(entries = "$entry,$entry") }
        assertThrows(IllegalArgumentException::class.java) { fetch(entries = "") }
        assertThrows(IllegalArgumentException::class.java) { fetch(truncated = true) }
        assertThrows(IllegalArgumentException::class.java) { fetch(entries = entry.replace("100644", "120000")) }
    }
}
