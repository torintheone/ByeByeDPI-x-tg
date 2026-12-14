package io.github.romanvht.byedpi.data

import io.github.romanvht.byedpi.utility.StrategySearch

/** Запуск поиска стратегий: затравка, набор сайтов и параметры эволюции. */
data class SearchRequest(
    val seeds: List<String>,
    val profile: String,
    val config: StrategySearch.Config,
) {
    companion object {
        const val PROFILE_LISTS = "lists"
        const val PROFILE_YOUTUBE = "youtube"
        const val PROFILE_SOCIAL = "social"
    }
}
