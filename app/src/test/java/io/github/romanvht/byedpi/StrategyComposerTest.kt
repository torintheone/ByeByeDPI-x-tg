package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.utility.StrategyComposer
import io.github.romanvht.byedpi.utility.StrategyComposer.Chain
import io.github.romanvht.byedpi.utility.StrategyComposer.Issue
import io.github.romanvht.byedpi.utility.StrategyComposer.Options
import io.github.romanvht.byedpi.utility.shellSplit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StrategyComposerTest {

    private val noTimeout = Options(timeout = "")

    @Test
    fun simpleChainWithDefaultTimeout() {
        val result = StrategyComposer.compose(listOf("-d1", "-s1+s -r1+s"))
        assertEquals("-T3 -d1 -At,r,s -s1+s -r1+s", result.command)
        assertEquals(2, result.groups)
        assertTrue(result.isValid)
    }

    @Test
    fun ownAutoGroupsAreKept() {
        val result = StrategyComposer.compose(
            listOf("-f-200 -Qr -a1 -As -d1 -a1", "-o1 -a1 -At,r,s -f-1 -a1"),
            noTimeout,
        )
        assertEquals("-f-200 -Qr -a1 -As -d1 -a1 -At,r,s -o1 -a1 -At,r,s -f-1 -a1", result.command)
        assertEquals(4, result.groups)
    }

    @Test
    fun sniPlaceholderIsQuoted() {
        val result = StrategyComposer.compose(listOf("-n {sni} -Qr -f-204"), Options(timeout = "", sni = "vk.com"))
        assertEquals("-nvk.com -Qr -f-204", result.command)
    }

    @Test
    fun quotedArgumentsSurviveRoundTrip() {
        val result = StrategyComposer.compose(
            listOf("-H \":a.com b.com\" -d1", "-l \":GET / HTTP/1.1\\\"x\" -f1"),
            noTimeout,
        )
        val tokens = shellSplit(result.command)
        assertEquals(listOf("-H", ":a.com b.com", "-d1", "-At,r,s", "-l", ":GET / HTTP/1.1\"x", "-f1"), tokens)
    }

    @Test
    fun longOptionsAreNormalized() {
        val result = StrategyComposer.compose(
            listOf("--disorder 1 --auto=torst --tlsrec 1+s", "--split=2 --md5sig"),
            noTimeout,
        )
        // -A torst: ядро смотрит только на первую букву каждой части
        assertEquals("-d1 -Atorst -r1+s -At,r,s -s2 -S", result.command)
        assertEquals(3, result.groups)
    }

    @Test
    fun globalsMovedToFrontOnce() {
        val result = StrategyComposer.compose(
            listOf("-p 1080 -T5 -d1", "-p1080 -g8 -s1"),
            noTimeout,
        )
        assertEquals("-p1080 -T5 -g8 -d1 -At,r,s -s1", result.command)
        assertTrue(result.warnings.none { it is Issue.GlobalConflict })
    }

    @Test
    fun timeoutNotAddedWhenStrategyHasOne() {
        val result = StrategyComposer.compose(listOf("-d1 --timeout 2", "-s1"))
        assertEquals("-T2 -d1 -At,r,s -s1", result.command)
    }

    @Test
    fun conflictingGlobalsWarnAndKeepFirst() {
        val result = StrategyComposer.compose(listOf("-g8 -d1", "-g5 -s1"), noTimeout)
        assertEquals("-g8 -d1 -At,r,s -s1", result.command)
        assertEquals(listOf(Issue.GlobalConflict("-g", "8", "5")), result.warnings)
    }

    @Test
    fun flagClusterIsSplit() {
        val parsed = StrategyComposer.parse("-SYd1")
        assertEquals(listOf('S', 'Y', 'd'), parsed.groups[0].opts.map { it.name })
        assertEquals("1", parsed.groups[0].opts[2].arg)
    }

    @Test
    fun autoModeAddedToEveryGroupButFirst() {
        val result = StrategyComposer.compose(
            listOf("-d1 -As -s1", "-o1"),
            Options(timeout = "", autoMode = "o"),
        )
        assertEquals("-d1 -As -s1 -Lo -At,r,s -o1 -Lo", result.command)
    }

    @Test
    fun numericAutoModeIsRejected() {
        val result = StrategyComposer.compose(listOf("-d1"), Options(autoMode = "1"))
        assertFalse(result.isValid)
        assertTrue(result.errors.any { it is Issue.InvalidSetting })
    }

    @Test
    fun invalidTriggerAndTimeoutRejected() {
        assertFalse(StrategyComposer.compose(listOf("-d1"), Options(trigger = "x")).isValid)
        assertFalse(StrategyComposer.compose(listOf("-d1"), Options(timeout = "abc")).isValid)
        assertTrue(StrategyComposer.compose(listOf("-d1"), Options(timeout = "2.5")).isValid)
    }

    @Test
    fun customTrigger() {
        val result = StrategyComposer.compose(listOf("-d1", "-s1"), Options(timeout = "", trigger = "s"))
        assertEquals("-d1 -As -s1", result.command)
    }

    @Test
    fun duplicatesAndBlanksIgnored() {
        val result = StrategyComposer.compose(listOf("-d1", " ", "-d1 ", "-s1"), noTimeout)
        assertEquals("-d1 -At,r,s -s1", result.command)
        assertEquals(2, result.strategies)
    }

    @Test
    fun emptyInputIsError() {
        val result = StrategyComposer.compose(emptyList())
        assertFalse(result.isValid)
        assertEquals(listOf(Issue.Empty), result.errors)
    }

    @Test
    fun strategyStartingWithAutoDropsEmptyGroup() {
        val result = StrategyComposer.compose(listOf("-d1", "-As -s1"), noTimeout)
        assertEquals("-d1 -As -s1", result.command)
        assertEquals(2, result.groups)
    }

    @Test
    fun copyIndexShifted() {
        val result = StrategyComposer.compose(listOf("-d1", "-s1 -At -B1"), noTimeout)
        // -B1 второй стратегии ссылается на её первую группу, а она теперь вторая в команде
        assertEquals("-d1 -At,r,s -s1 -At -B2", result.command)
    }

    @Test
    fun tooManyStrategiesWarns() {
        val list = (1..6).map { "-d$it" }
        val result = StrategyComposer.compose(list, noTimeout)
        assertTrue(result.isValid)
        assertTrue(Issue.TooManyStrategies(6) in result.warnings)
    }

    @Test
    fun tooManyGroupsIsError() {
        val list = (1..32).map { "-d$it" }
        val result = StrategyComposer.compose(list, noTimeout)
        assertFalse(result.isValid)
        assertTrue(Issue.TooManyGroups(32) in result.errors)
    }

    @Test
    fun exactlyMaxGroupsIsValid() {
        val list = (1..StrategyComposer.MAX_GROUPS).map { "-d$it" }
        assertTrue(StrategyComposer.compose(list, noTimeout).isValid)
    }

    @Test
    fun unknownTokensKeptWithWarning() {
        val result = StrategyComposer.compose(listOf("-d1 --bogus -z1 stray"), noTimeout)
        assertEquals("-d1 --bogus -z1 stray", result.command)
        assertEquals(3, result.warnings.count { it is Issue.UnknownToken })
    }

    @Test
    fun helpAndVersionDropped() {
        val result = StrategyComposer.compose(listOf("--help -d1 -v"), noTimeout)
        assertEquals("-d1", result.command)
    }

    @Test
    fun servicesModeLimitsEveryGroup() {
        val result = StrategyComposer.composeChains(
            listOf(
                Chain(emptyList(), listOf("-d1")),
                Chain(listOf("youtube.com", "googlevideo.com"), listOf("-f-1 -As -s1", "-o1")),
                Chain(listOf("instagram.com"), listOf("-r1+s")),
            ),
            noTimeout,
        )
        assertEquals(
            "-H \":youtube.com googlevideo.com\" -f-1" +
                " -As -H \":youtube.com googlevideo.com\" -s1" +
                " -At,r,s -H \":youtube.com googlevideo.com\" -o1" +
                " -An -H:instagram.com -r1+s" +
                " -An -d1",
            result.command,
        )
        assertEquals(5, result.groups)
        assertTrue(result.isValid)
    }

    @Test
    fun servicesModeOnlyLimitedChainsAddsImplicitGroup() {
        val result = StrategyComposer.composeChains(
            listOf(Chain(listOf("youtube.com"), listOf("-d1"))),
            noTimeout,
        )
        assertEquals("-H:youtube.com -d1", result.command)
        // все группы ограничены доменами: ядро добавит пустую группу само
        assertEquals(2, result.groups)
    }

    @Test
    fun servicesModeKeepsOwnHosts() {
        val result = StrategyComposer.composeChains(
            listOf(Chain(listOf("youtube.com"), listOf("-H:x.com -d1"))),
            noTimeout,
        )
        assertEquals("-H:x.com -d1", result.command)
        assertTrue(result.warnings.any { it is Issue.OwnHosts })
    }

    @Test
    fun realStrategiesFromAssets() {
        val strategies = listOf(
            "-n {sni} -Qr -f-204 -s1:5+sm -a1 -As -d1 -s3+s -s5+s -q7 -a1 -As -o2 -f-43 -a1 -As -r5 -Mh -s1:5+s -s3:7+sm -a1",
            "-o1 -a1 -At,r,s -f-1 -a1 -Ar,s -o1 -a1 -At -r1+s -f-1 -t6 -a1",
        )
        val result = StrategyComposer.compose(strategies)
        assertEquals(8, result.groups)
        assertTrue(result.command.startsWith("-T3 -ngoogle.com -Qr -f-204"))
        assertTrue(" -As -r5 -Mh -s1:5+s -s3:7+sm -a1 -At,r,s -o1 -a1 -At,r,s -f-1" in result.command)
        // повторная сборка готовой команды ничего не меняет
        assertEquals(result.command, StrategyComposer.compose(listOf(result.command)).command)
    }

    @Test
    fun alreadySubstitutedSniFromTestResults() {
        // TestService.loadSettings хранит в результатах уже подставленный SNI в кавычках
        val result = StrategyComposer.compose(listOf("-n \"google.com\" -Qr -f-205 -a1"), noTimeout)
        assertEquals("-ngoogle.com -Qr -f-205 -a1", result.command)
    }
}
