package com.reivex.browser.offline

/** Pure collection-scoped hierarchy model. Components are titles, never filesystem paths. */
internal object OfflineFolderPathPolicy {
    const val MAX_COMPONENTS = 32
    const val MAX_COMPONENT_CHARS = 80
    const val MAX_COLLECTION_CHARS = 160
    const val MAX_TOTAL_CHARS = 1_024

    /** collection is preserved as one literal legacy name; separators in it are never parsed. */
    data class Path(val collection: String, val components: List<String>)

    fun create(collection: String, components: List<String>): Path? {
        if (collection.isBlank() || collection.length > MAX_COLLECTION_CHARS || hasControl(collection)) return null
        if (components.size > MAX_COMPONENTS || components.any { !validComponent(it) }) return null
        val total = collection.length + components.sumOf(String::length) + components.size
        if (total > MAX_TOTAL_CHARS) return null
        return Path(collection, components.toList())
    }

    fun breadcrumb(path: Path): String = listOf(path.collection).plus(path.components).joinToString(" › ")

    /** True for the same path or a descendant; collection names and components compare exactly. */
    fun contains(parent: Path, candidate: Path): Boolean = parent.collection == candidate.collection &&
        parent.components.size <= candidate.components.size &&
        parent.components.indices.all { parent.components[it] == candidate.components[it] }

    fun isDescendant(parent: Path, candidate: Path): Boolean =
        parent.components.size < candidate.components.size && contains(parent, candidate)

    /** Navigate one hierarchy level up. Collection root has no parent in this hierarchy. */
    fun navigateUp(path: Path): Path? = path.components.dropLast(1).takeIf { path.components.isNotEmpty() }
        ?.let { Path(path.collection, it) }

    private fun validComponent(value: String): Boolean = value.isNotBlank() &&
        value.length <= MAX_COMPONENT_CHARS && !hasControl(value) &&
        '/' !in value && '\\' !in value && value != "." && value != ".."

    private fun hasControl(value: String): Boolean = value.any { it.isISOControl() || it.category == CharCategory.FORMAT }
}

/** Exact array decoder used by durable metadata and collection packages. */
internal fun decodeOfflineFolderComponents(collection: String, array: org.json.JSONArray?): List<String>? {
    if (array == null || array.length() > OfflineFolderPathPolicy.MAX_COMPONENTS) return null
    val entries = (0 until array.length()).map { i -> array.opt(i) as? String ?: return null }
    return OfflineFolderPathPolicy.create(collection, entries)?.components
}
