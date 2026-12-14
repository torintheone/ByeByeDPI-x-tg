package io.github.romanvht.byedpi.data

data class TestState(
    val runId: Long = 0,
    val isLoaded: Boolean = false,
    val isRunning: Boolean = false,
    val isStopping: Boolean = false,
    val currentStrategy: Int = 0,
    val strategies: List<StrategyResult> = emptyList(),
    val failed: Boolean = false,
    val wasInterrupted: Boolean = false,
    /** Поиск стратегий: -1 — обычная проверка, 0 — проверка затравки, дальше номер поколения. */
    val searchGeneration: Int = -1,
    val searchGenerations: Int = 0,
    /** Сколько проверок запланировано при поиске (верхняя граница). */
    val searchPlanned: Int = 0,
) {
    val isSearch: Boolean get() = searchGeneration >= 0
}
