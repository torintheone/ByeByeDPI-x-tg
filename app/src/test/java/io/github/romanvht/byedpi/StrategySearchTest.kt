package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.utility.StrategyComposer
import io.github.romanvht.byedpi.utility.StrategyMutator
import io.github.romanvht.byedpi.utility.StrategySearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class StrategySearchTest {

    private val knownOptions = "ipDwEcNXUIbxgFTyZWPC/ALuBKHjVRsdoqfSntlOQeMrmaY#"
    private val position = Regex("""^-?\d+(:\d+){0,2}(\+[shn][emrs]?)?$""")

    private val seeds = listOf(
        "-n {sni} -Qr -f-204 -s1:5+sm -a1 -As -d1 -s3+s -s5+s -q7 -a1",
        "-o1 -a1 -At,r,s -f-1 -a1 -Ar,s -o1 -a1 -At -r1+s -f-1 -t6 -a1",
        "-d1 -s1+s -d3+s -s6+s -d9+s -s12+s -d15+s -s20+s -d25+s -s30+s -d35+s -a1",
        "-s1 -q1 -Y -At -s1 -d1 -r1+s -S -a1",
    ).map { it.replace("{sni}", "\"google.com\"") }

    /** Мутант должен разбираться без неизвестных опций, с корректными позициями. */
    private fun assertValidStrategy(command: String) {
        val parsed = StrategyComposer.parse(command)
        assertTrue("unknown in $command", parsed.unknown.isEmpty())
        assertTrue(parsed.groups.size <= StrategyComposer.MAX_GROUPS)
        for (group in parsed.groups) {
            group.trigger?.let { assertTrue("trigger $it", it.matches(Regex("""[trsnc](,[trsnc])*"""))) }
            for (opt in group.opts) {
                assertTrue("option ${opt.name}", opt.name in knownOptions)
                if (opt.name in "sdoqfr") assertTrue("pos ${opt.arg} in $command", position.matches(opt.arg!!))
                if (opt.name == 't') assertTrue(opt.arg!!.toInt() in 1..12)
            }
        }
        assertTrue(parsed.groups.any { g -> g.opts.any { it.name in "sdoqf" } })
    }

    @Test
    fun mutantsAreValidAndDiffer() {
        val mutator = StrategyMutator(Random(42))
        for (seed in seeds) {
            val normalized = StrategyComposer.normalize(seed)
            repeat(200) {
                val mutant = mutator.mutate(seed)
                assertNotNull(mutant)
                assertNotEquals(normalized, mutant)
                assertValidStrategy(mutant!!)
            }
        }
    }

    @Test
    fun mutationIsDeterministicForSeed() {
        val a = StrategyMutator(Random(7)).mutants(seeds[0], 10)
        val b = StrategyMutator(Random(7)).mutants(seeds[0], 10)
        assertEquals(a, b)
    }

    @Test
    fun mutantsAreUniqueAndSkipSeen() {
        val mutator = StrategyMutator(Random(1))
        val first = mutator.mutants(seeds[1], 8)
        assertEquals(first.size, first.toSet().size)
        val second = mutator.mutants(seeds[1], 8, first.toSet())
        assertTrue(second.none { it in first })
    }

    @Test
    fun singleParameterChange() {
        // мутация меняет один параметр: число групп меняется не больше чем на 1
        val mutator = StrategyMutator(Random(3))
        repeat(100) {
            val mutant = mutator.mutate(seeds[1])!!
            val diff = StrategyComposer.parse(seeds[1]).groups.size - StrategyComposer.parse(mutant).groups.size
            assertTrue(diff in 0..1)
        }
    }

    @Test
    fun unknownOptionsAreNotMutated() {
        assertNull(StrategyMutator(Random(0)).mutate("-d1 --bogus"))
    }

    @Test
    fun searchKeepsBestAndDeduplicates() = runBlocking {
        val search = StrategySearch(
            StrategySearch.Config(generations = 2, mutationsPerParent = 4, keep = 2),
            StrategyMutator(Random(5)),
        )
        // «сеть»: чем больше в стратегии -r (tlsrec), тем лучше
        val outcome = search.run(seeds, evaluate = { command, _ ->
            StrategyComposer.parse(command).groups.sumOf { g -> g.opts.count { it.name == 'r' } } / 10.0
        })
        assertEquals(StrategySearch.StopReason.Completed, outcome.reason)
        val commands = outcome.evaluated.map { it.command }
        assertEquals(commands.size, commands.toSet().size)
        assertEquals(seeds.size + 2 * 2 * 4, outcome.evaluated.size)
        assertEquals(search.plannedEvaluations(seeds.size), outcome.evaluated.size)
        assertEquals(2, outcome.best.size)
        val bestSeed = outcome.evaluated.filter { it.generation == 0 }.maxOf { it.score }
        assertTrue(outcome.best.first().score >= bestSeed)
    }

    @Test
    fun timeLimitStopsSearch() = runBlocking {
        var now = 0L
        val search = StrategySearch(
            StrategySearch.Config(generations = 3, mutationsPerParent = 5, keep = 3, timeLimitMs = 1000),
            StrategyMutator(Random(9)),
            clock = { now },
        )
        val outcome = search.run(seeds, evaluate = { _, _ -> now += 300; 0.5 })
        assertEquals(StrategySearch.StopReason.TimeLimit, outcome.reason)
        assertEquals(4, outcome.evaluated.size)
    }

    @Test
    fun cancellationPropagates() {
        var evaluated = 0
        val thrown = runCatching {
            runBlocking {
                coroutineScope {
                    StrategySearch(StrategySearch.Config(), StrategyMutator(Random(2))).run(seeds, evaluate = { _, _ ->
                        evaluated++
                        if (evaluated == 2) this@coroutineScope.cancel()
                        0.1
                    })
                }
            }
        }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
        assertEquals(2, evaluated)
    }

    @Test
    fun seedsAreNormalizedAndDeduplicated() = runBlocking {
        val outcome = StrategySearch(StrategySearch.Config(generations = 0), StrategyMutator(Random(0)))
            .run(listOf("-d 1", "-d1", "--disorder=1"), evaluate = { _, _ -> 1.0 })
        assertEquals(listOf("-d1"), outcome.evaluated.map { it.command })
        assertFalse(outcome.best.isEmpty())
    }
}
