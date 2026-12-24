package dev.kwuo.catalog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CatalogTest {
    @Test
    fun quotesDangerousInputSafely() {
        val rendered = ShellQuoter.render(
            "cat {file}",
            mapOf("file" to "a b; rm -rf / 'x'"),
        )
        assertEquals("cat 'a b; rm -rf / '\"'\"'x'\"'\"''", rendered)
    }

    @Test
    fun offlineKeywordSearchFindsExpectedActions() {
        val results = KeywordSearch.search("show my files", DefaultCatalog.actions)
        assertTrue(results.isNotEmpty())
        assertEquals("list", results.first().id)

        val deleteResults = KeywordSearch.search("delete folder", DefaultCatalog.actions)
        assertTrue(deleteResults.any { it.id == "bin" })
    }
}
