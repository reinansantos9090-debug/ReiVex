package com.reivex.browser.downloads

import org.json.JSONArray
import org.json.JSONObject

internal data class BrowserTabGroup(val id: String, val label: String, val color: Int)
internal data class BrowserTabPlacement(val pinned: Boolean = false, val groupId: String? = null)
internal data class BrowserTabOrganization(
    val groups: List<BrowserTabGroup> = emptyList(),
    val placements: List<BrowserTabPlacement> = emptyList(),
) {
    fun placementAt(index: Int) = placements.getOrElse(index) { BrowserTabPlacement() }
}

internal const val MAX_BROWSER_TAB_GROUPS = 12
internal const val BROWSER_TAB_GROUP_COLORS = 5

internal fun browserTabGroupName(raw: String) =
    raw.take(40).filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim()

internal fun normalTabMatchesQuery(title: String, address: String, query: String): Boolean =
    query.trim().split(Regex("\\s+")).all { term ->
        title.contains(term, ignoreCase = true) || address.contains(term, ignoreCase = true)
    }

internal fun BrowserTabOrganization.encode(): String = JSONObject()
    .put("groups", JSONArray().apply {
        groups.take(MAX_BROWSER_TAB_GROUPS).forEach { group ->
            put(JSONObject().put("id", group.id).put("label", group.label).put("color", group.color))
        }
    })
    .put("tabs", JSONArray().apply {
        placements.take(MAX_NORMAL_BROWSER_TABS).forEach { tab ->
            put(JSONObject().put("pin", tab.pinned).put("group", tab.groupId))
        }
    }).toString()

internal fun decodeBrowserTabOrganization(raw: String?, tabCount: Int): BrowserTabOrganization {
    if (raw == null || raw.length > 8192 || tabCount !in 0..MAX_NORMAL_BROWSER_TABS) return BrowserTabOrganization()
    return runCatching {
        val root = JSONObject(raw)
        val rawGroups = root.getJSONArray("groups")
        val groups = (0 until minOf(rawGroups.length(), MAX_BROWSER_TAB_GROUPS)).mapNotNull { index ->
            val entry = rawGroups.optJSONObject(index) ?: return@mapNotNull null
            val id = entry.optString("id")
            val label = browserTabGroupName(entry.optString("label"))
            val color = entry.optInt("color", -1)
            if (!groupIdPattern.matches(id) || label.isBlank() || color !in 0 until BROWSER_TAB_GROUP_COLORS) null
            else BrowserTabGroup(id, label, color)
        }.distinctBy(BrowserTabGroup::id)
        val groupIds = groups.mapTo(HashSet(), BrowserTabGroup::id)
        val placements = root.optJSONArray("tabs")?.takeIf { it.length() == tabCount }?.let { array ->
            (0 until tabCount).map { index ->
                val entry = array.optJSONObject(index)
                BrowserTabPlacement(entry?.optBoolean("pin") == true, entry?.optString("group")?.takeIf(groupIds::contains))
            }
        }.orEmpty()
        BrowserTabOrganization(groups, placements)
    }.getOrDefault(BrowserTabOrganization())
}

private val groupIdPattern = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
