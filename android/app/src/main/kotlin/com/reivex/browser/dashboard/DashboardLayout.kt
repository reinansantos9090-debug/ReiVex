package com.reivex.browser.dashboard

internal enum class DashboardCard(val id: String) {
    DOWNLOADS("downloads"),
    PROJECTS("projects"),
    ACTIVITY("activity"),
    UPDATES("updates"),
    GITHUB_COUNTS("github_counts")
}

internal data class DashboardLayout(
    val order: List<DashboardCard>,
    val hidden: Set<DashboardCard>,
) {
    fun isVisible(card: DashboardCard): Boolean = card !in hidden
    fun toggle(card: DashboardCard): DashboardLayout =
        copy(hidden = if (isVisible(card)) hidden + card else hidden - card)

    fun move(card: DashboardCard, by: Int): DashboardLayout {
        val from = order.indexOf(card)
        val to = from + by
        if (from !in order.indices || to !in order.indices) return this
        return copy(order = order.toMutableList().apply { add(to, removeAt(from)) })
    }

    fun encodeOrder(): String = order.joinToString(",") { it.id }
    fun encodeHidden(): String = order.filter { it in hidden }.joinToString(",") { it.id }

    companion object {
        fun decode(order: String, hidden: String): DashboardLayout {
            val known = DashboardCard.entries.associateBy { it.id }
            val decoded = order.split(',').mapNotNull(known::get)
            val defaults = DashboardCard.entries
            return DashboardLayout(
                (decoded + defaults).distinct(),
                hidden.split(',').mapNotNull(known::get).toSet(),
            )
        }
    }
}
