package dev.kwuo.catalog

/**
 * Safely single-quotes any value inserted into a catalog command template.
 * Rule from AGENTS.md: "Shell-quote every value put into a catalog blank."
 */
object ShellQuoter {
    fun quote(value: String): String {
        if (value.isEmpty()) return "''"
        return "'" + value.replace("'", "'\"'\"'") + "'"
    }

    fun render(template: String, values: Map<String, String>): String {
        var result = template
        for ((key, value) in values) {
            result = result.replace("{$key}", quote(value))
        }
        return result
    }
}

data class CatalogAction(
    val id: String,
    val label: String,
    val command: String,
    val keywords: List<String>,
    val risk: String,
    val packages: List<String> = emptyList(),
) {
    fun placeholders(): List<String> =
        Regex("\\{([a-zA-Z0-9_]+)\\}").findAll(command).map { it.groupValues[1] }.distinct().toList()
}

/**
 * Offline keyword search over catalog actions.
 */
object KeywordSearch {
    fun search(query: String, actions: List<CatalogAction>, limit: Int = 5): List<CatalogAction> {
        val terms = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
        if (terms.isEmpty()) return actions.take(limit)

        return actions.mapNotNull { action ->
            val labelLower = action.label.lowercase()
            val kwSet = action.keywords.map { it.lowercase() }.toSet()
            var score = 0
            for (term in terms) {
                if (term in kwSet) score += 3
                else if (kwSet.any { it.startsWith(term) || term.startsWith(it) }) score += 2
                if (labelLower.contains(term)) score += 2
                if (action.id.lowercase() == term) score += 2
            }
            if (score > 0) action to score else null
        }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }
    }
}
