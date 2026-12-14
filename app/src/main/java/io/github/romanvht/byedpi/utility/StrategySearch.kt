package io.github.romanvht.byedpi.utility

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Эволюционный поиск стратегий: затравка → мутации по одному параметру → отбор лучших.
 *
 * Чистый Kotlin: проверка стратегии передаётся снаружи ([evaluate]), поэтому цикл
 * тестируется без ядра и сети. Остановка — отменой корутины или по лимиту времени.
 */
class StrategySearch(
    private val config: Config,
    private val mutator: StrategyMutator,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Config(
        val generations: Int = 3,
        val mutationsPerParent: Int = 6,
        /** Сколько лучших переходит в следующее поколение. */
        val keep: Int = 5,
        val timeLimitMs: Long = 20 * 60_000L,
    )

    data class Candidate(
        val command: String,
        /** Доля успешных запросов, 0..1. */
        val score: Double,
        /** 0 — затравка, дальше номер поколения. */
        val generation: Int,
    )

    enum class StopReason { Completed, TimeLimit, NoMutations }

    data class Outcome(val evaluated: List<Candidate>, val best: List<Candidate>, val reason: StopReason)

    /** Сколько проверок максимум: для прогресса. */
    fun plannedEvaluations(seeds: Int): Int {
        val parents = minOf(seeds, config.keep)
        return seeds + config.generations * parents * config.mutationsPerParent
    }

    /**
     * @param onGeneration вызывается перед каждым поколением (0 — проверка затравки).
     */
    suspend fun run(
        seeds: List<String>,
        evaluate: suspend (command: String, generation: Int) -> Double,
        onGeneration: suspend (generation: Int) -> Unit = {},
    ): Outcome {
        val started = clock()
        val seen = mutableSetOf<String>()
        val evaluated = mutableListOf<Candidate>()

        fun timeUp() = clock() - started >= config.timeLimitMs

        suspend fun check(command: String, generation: Int): Candidate? {
            currentCoroutineContext().ensureActive()
            if (timeUp()) return null
            val candidate = Candidate(command, evaluate(command, generation).coerceIn(0.0, 1.0), generation)
            evaluated.add(candidate)
            return candidate
        }

        fun best(): List<Candidate> = evaluated
            .sortedWith(compareByDescending<Candidate> { it.score }.thenBy { it.generation }.thenBy { it.command.length })
            .take(config.keep)

        // Затравку проверяем заново: прошлый тест мог идти по другому набору сайтов
        onGeneration(0)
        for (seed in seeds.map { StrategyComposer.normalize(it) }.distinct()) {
            if (!seen.add(seed)) continue
            check(seed, 0) ?: return Outcome(evaluated, best(), StopReason.TimeLimit)
        }

        for (generation in 1..config.generations) {
            val parents = best()
            val children = parents.flatMap { parent ->
                mutator.mutants(parent.command, config.mutationsPerParent, seen).also { seen.addAll(it) }
            }
            if (children.isEmpty()) return Outcome(evaluated, best(), StopReason.NoMutations)
            onGeneration(generation)
            for (child in children) {
                check(child, generation) ?: return Outcome(evaluated, best(), StopReason.TimeLimit)
            }
        }
        return Outcome(evaluated, best(), StopReason.Completed)
    }
}
