package io.github.romanvht.byedpi.utility

/**
 * Решения сторожа стратегий: когда переключаться и на что. Чистый Kotlin, без таймеров
 * и Android: события подаёт сервис, он же выполняет действие.
 *
 * - переключение после [threshold] провалов подряд (после смены сети — после первого);
 * - кандидаты: последняя удачная для текущей сети, затем пул по порядку;
 * - каждая команда пробуется один раз за «круг»; круг сбрасывается успехом или сменой сети;
 * - если пул кончился — один раз [Action.Exhausted], дальше тишина до успеха или смены сети.
 */
class WatchdogPolicy(private val threshold: Int) {

    sealed class Action {
        object None : Action()
        data class Remember(val command: String, val network: String) : Action()
        data class Switch(val command: String) : Action()
        object Exhausted : Action()
    }

    data class Snapshot(
        val current: String,
        val pool: List<String>,
        val network: String,
        /** Последняя удачная команда для [network], если есть. */
        val goodForNetwork: String?,
    )

    var failures = 0
        private set
    var exhausted = false
        private set
    private var networkChanged = false
    private val tried = mutableSetOf<String>()

    fun onSuccess(snapshot: Snapshot): Action {
        failures = 0
        exhausted = false
        networkChanged = false
        tried.clear()
        return Action.Remember(snapshot.current, snapshot.network)
    }

    /** Через прокси не прошло, напрямую тоже: сети нет, стратегия ни при чём. */
    fun onNoNetwork(): Action = Action.None

    fun onFailure(snapshot: Snapshot): Action {
        if (exhausted) return Action.None
        failures++
        val needed = if (networkChanged) 1 else threshold.coerceAtLeast(1)
        if (failures < needed) return Action.None

        failures = 0
        networkChanged = false
        tried.add(key(snapshot.current))
        val next = candidates(snapshot).firstOrNull { key(it) !in tried }
        if (next == null) {
            exhausted = true
            return Action.Exhausted
        }
        tried.add(key(next))
        return Action.Switch(next)
    }

    fun onNetworkChanged() {
        networkChanged = true
        exhausted = false
        failures = 0
        tried.clear()
    }

    private fun candidates(snapshot: Snapshot): List<String> =
        (listOfNotNull(snapshot.goodForNetwork) + snapshot.pool)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { key(it) }
            .filter { key(it) != key(snapshot.current) }

    private fun key(command: String): String = StrategyComposer.normalize(command)
}
