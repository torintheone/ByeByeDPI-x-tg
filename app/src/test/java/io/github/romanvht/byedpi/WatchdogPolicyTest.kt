package io.github.romanvht.byedpi

import io.github.romanvht.byedpi.utility.WatchdogPolicy
import io.github.romanvht.byedpi.utility.WatchdogPolicy.Action
import io.github.romanvht.byedpi.utility.WatchdogPolicy.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchdogPolicyTest {

    private val pool = listOf("-d1", "-s1+s", "-o1")

    private fun snap(current: String, good: String? = null, network: String = "wifi") =
        Snapshot(current, pool, network, good)

    @Test
    fun switchesOnlyAfterThreshold() {
        val policy = WatchdogPolicy(3)
        assertEquals(Action.None, policy.onFailure(snap("-d1")))
        assertEquals(Action.None, policy.onFailure(snap("-d1")))
        assertEquals(Action.Switch("-s1+s"), policy.onFailure(snap("-d1")))
        assertEquals(0, policy.failures)
    }

    @Test
    fun successResetsCounterAndRemembers() {
        val policy = WatchdogPolicy(2)
        policy.onFailure(snap("-d1"))
        assertEquals(Action.Remember("-d1", "wifi"), policy.onSuccess(snap("-d1")))
        assertEquals(Action.None, policy.onFailure(snap("-d1")))
    }

    @Test
    fun noNetworkDoesNotCount() {
        val policy = WatchdogPolicy(2)
        policy.onFailure(snap("-d1"))
        repeat(5) { assertEquals(Action.None, policy.onNoNetwork()) }
        assertEquals(1, policy.failures)
    }

    @Test
    fun walksPoolOnceThenExhaustedOnce() {
        val policy = WatchdogPolicy(1)
        assertEquals(Action.Switch("-s1+s"), policy.onFailure(snap("-d1")))
        assertEquals(Action.Switch("-o1"), policy.onFailure(snap("-s1+s")))
        assertEquals(Action.Exhausted, policy.onFailure(snap("-o1")))
        assertTrue(policy.exhausted)
        // не крутится по кругу и не шлёт уведомление повторно
        repeat(3) { assertEquals(Action.None, policy.onFailure(snap("-o1"))) }
    }

    @Test
    fun successAfterExhaustionStartsNewRound() {
        val policy = WatchdogPolicy(1)
        policy.onFailure(snap("-d1"))
        policy.onFailure(snap("-s1+s"))
        policy.onFailure(snap("-o1"))
        policy.onSuccess(snap("-o1"))
        assertEquals(Action.Switch("-d1"), policy.onFailure(snap("-o1")))
    }

    @Test
    fun rememberedGoodForNetworkGoesFirst() {
        val policy = WatchdogPolicy(1)
        assertEquals(Action.Switch("-o1"), policy.onFailure(snap("-d1", good = "-o1")))
    }

    @Test
    fun networkChangeSwitchesAfterFirstFailure() {
        val policy = WatchdogPolicy(3)
        policy.onFailure(snap("-d1"))
        policy.onNetworkChanged()
        assertEquals(Action.Switch("-o1"), policy.onFailure(snap("-d1", good = "-o1", network = "cell")))
        // дальше снова обычный порог
        assertEquals(Action.None, policy.onFailure(snap("-o1", network = "cell")))
    }

    @Test
    fun networkChangeClearsExhaustion() {
        val policy = WatchdogPolicy(1)
        policy.onFailure(snap("-d1"))
        policy.onFailure(snap("-s1+s"))
        policy.onFailure(snap("-o1"))
        policy.onNetworkChanged()
        assertEquals(Action.Switch("-d1"), policy.onFailure(snap("-o1")))
    }

    @Test
    fun equivalentCommandsAreTheSame() {
        val policy = WatchdogPolicy(1)
        // текущая "-d 1" — то же, что "-d1" из пула: её не выбираем
        assertEquals(Action.Switch("-s1+s"), policy.onFailure(snap("-d 1")))
    }

    @Test
    fun emptyPoolIsExhaustedImmediately() {
        val policy = WatchdogPolicy(1)
        assertEquals(Action.Exhausted, policy.onFailure(Snapshot("-d1", emptyList(), "wifi", null)))
    }
}
