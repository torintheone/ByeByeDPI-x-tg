package io.github.romanvht.byedpi.utility

import io.github.romanvht.byedpi.utility.StrategyComposer.Group
import io.github.romanvht.byedpi.utility.StrategyComposer.Opt
import io.github.romanvht.byedpi.utility.StrategyComposer.Parsed
import kotlin.random.Random

/**
 * Мутации стратегии byedpi по одному параметру. Чистый Kotlin, детерминирован
 * при заданном [Random].
 *
 * Только опции и значения, которые принимает ядро (main.c, parse_offset):
 * позиция — offset[:repeats:skip][+flag], флаг — s/h/n и вторая буква e/m/r/s.
 */
class StrategyMutator(private val random: Random, private val sni: String = "google.com") {

    companion object {
        /** Опции разбиения с позицией. */
        private const val SPLITS = "sdoqf"
        private const val POSITIONED = SPLITS + "r"
        private val POS = Regex("""^(-?\d+)((?::\d+){0,2})(\+[shn][emrs]?)?$""")
        private val FLAGS = listOf("", "+s", "+sm", "+se", "+h", "+hm", "+n")
        private val TRIGGERS = listOf("t", "s", "t,r,s", "r,s")
        private val NEW_SPLITS = listOf(
            Opt('d', "1"), Opt('s', "1+s"), Opt('d', "3+s"), Opt('s', "5+sm"),
            Opt('f', "-1"), Opt('o', "1"), Opt('q', "1"), Opt('s', "1:3+sm"),
        )
        private val TLSREC = listOf("1+s", "3+s", "5+sm", "2")
        private val OOB = listOf("1", "2", "1+s")
    }

    private val sniArg = sni

    private class Mutation(val name: String, val apply: (Parsed, Int) -> Parsed?)

    private val mutations = listOf(
        Mutation("shift") { p, g -> shiftPosition(p, g) },
        Mutation("flag") { p, g -> changeFlag(p, g) },
        Mutation("ttl") { p, g -> fakeTtl(p, g) },
        Mutation("tlsrec") { p, g -> toggle(p, g, 'r') { Opt('r', TLSREC.random(random)) } },
        Mutation("oob") { p, g -> toggle(p, g, 'o') { Opt('o', OOB.random(random)) } },
        Mutation("qr") { p, g -> if (has(p, g, 'f')) toggleValue(p, g, Opt('Q', "r")) else null },
        Mutation("md5") { p, g -> if (has(p, g, 'f')) toggleValue(p, g, Opt('S', null)) else null },
        Mutation("sni") { p, g -> if (has(p, g, 'f')) toggle(p, g, 'n') { Opt('n', sniArg) } else null },
        Mutation("mh") { p, g -> toggleValue(p, g, Opt('M', "h")) },
        Mutation("udp") { p, g -> toggleValue(p, g, Opt('a', "1")) },
        Mutation("add") { p, g -> addSplit(p, g) },
        Mutation("remove") { p, g -> removeSplit(p, g) },
        Mutation("trigger") { p, g -> changeTrigger(p, g) },
        Mutation("drop") { p, g -> dropGroup(p, g) },
    )

    /**
     * Одна мутация стратегии. null — если за несколько попыток не вышло ничего
     * нового и годного (например, стратегию не удалось разобрать).
     */
    fun mutate(strategy: String, attempts: Int = 20): String? {
        val parsed = StrategyComposer.parse(strategy, sni)
        if (parsed.unknown.isNotEmpty()) return null
        val original = StrategyComposer.render(parsed)
        repeat(attempts) {
            val group = random.nextInt(parsed.groups.size)
            val mutation = mutations.random(random)
            val result = mutation.apply(parsed, group) ?: return@repeat
            if (!isValid(result)) return@repeat
            val text = StrategyComposer.render(result)
            if (text != original) return text
        }
        return null
    }

    /** Несколько разных мутаций, без повторов и без уже виденных. */
    fun mutants(strategy: String, count: Int, seen: Set<String> = emptySet()): List<String> {
        val out = linkedSetOf<String>()
        var tries = 0
        while (out.size < count && tries < count * 10) {
            tries++
            val mutant = mutate(strategy) ?: continue
            if (mutant !in seen) out.add(mutant)
        }
        return out.toList()
    }

    private fun isValid(parsed: Parsed): Boolean {
        if (parsed.groups.isEmpty()) return false
        if (parsed.groups.none { group -> group.opts.any { it.name in SPLITS } }) return false
        return StrategyComposer.countGroups(parsed.groups) <= StrategyComposer.MAX_GROUPS
    }

    private fun has(p: Parsed, g: Int, name: Char) = p.groups[g].opts.any { it.name == name }

    private fun withGroup(p: Parsed, g: Int, opts: List<Opt>, trigger: String? = p.groups[g].trigger): Parsed =
        p.copy(groups = p.groups.toMutableList().also { it[g] = Group(trigger, opts) })

    private fun positioned(p: Parsed, g: Int): List<Int> =
        p.groups[g].opts.indices.filter { i ->
            val opt = p.groups[g].opts[i]
            opt.name in POSITIONED && opt.arg != null && POS.matches(opt.arg)
        }

    private fun shiftPosition(p: Parsed, g: Int): Parsed? {
        val index = positioned(p, g).randomOrNull(random) ?: return null
        val opt = p.groups[g].opts[index]
        val match = POS.matchEntire(opt.arg!!) ?: return null
        val offset = match.groupValues[1].toInt()
        val delta = listOf(-2, -1, 1, 2).random(random)
        val shifted = offset + delta
        // знак offset не меняем: отрицательный считается от конца пакета
        if ((offset >= 0 && shifted < 0) || (offset < 0 && shifted >= 0)) return null
        if (shifted == 0 && match.groupValues[3].isEmpty()) return null
        val arg = "$shifted${match.groupValues[2]}${match.groupValues[3]}"
        return withGroup(p, g, p.groups[g].opts.toMutableList().also { it[index] = opt.copy(arg = arg) })
    }

    private fun changeFlag(p: Parsed, g: Int): Parsed? {
        val index = positioned(p, g).randomOrNull(random) ?: return null
        val opt = p.groups[g].opts[index]
        val match = POS.matchEntire(opt.arg!!) ?: return null
        val offset = match.groupValues[1].toInt()
        if (offset < 0) return null
        val flag = (FLAGS - match.groupValues[3]).random(random)
        if (offset == 0 && flag.isEmpty()) return null
        val arg = "$offset${match.groupValues[2]}$flag"
        return withGroup(p, g, p.groups[g].opts.toMutableList().also { it[index] = opt.copy(arg = arg) })
    }

    private fun fakeTtl(p: Parsed, g: Int): Parsed? {
        if (!has(p, g, 'f')) return null
        val opts = p.groups[g].opts.toMutableList()
        val index = opts.indexOfFirst { it.name == 't' }
        if (index < 0) {
            opts.add(Opt('t', (3..10).random(random).toString()))
        } else {
            val current = opts[index].arg?.toIntOrNull() ?: 8
            val next = ((1..12) - current).random(random)
            opts[index] = Opt('t', next.toString())
        }
        return withGroup(p, g, opts)
    }

    /** Убрать все опции [name] из группы или добавить одну, созданную [create]. */
    private fun toggle(p: Parsed, g: Int, name: Char, create: () -> Opt): Parsed {
        val opts = p.groups[g].opts
        return if (opts.any { it.name == name }) withGroup(p, g, opts.filter { it.name != name })
        else withGroup(p, g, opts + create())
    }

    private fun toggleValue(p: Parsed, g: Int, opt: Opt): Parsed {
        val opts = p.groups[g].opts
        return if (opt in opts) withGroup(p, g, opts - opt) else withGroup(p, g, opts + opt)
    }

    private fun addSplit(p: Parsed, g: Int): Parsed? {
        val opt = NEW_SPLITS.random(random)
        if (opt in p.groups[g].opts) return null
        return withGroup(p, g, p.groups[g].opts + opt)
    }

    private fun removeSplit(p: Parsed, g: Int): Parsed? {
        val splits = p.groups[g].opts.indices.filter { p.groups[g].opts[it].name in SPLITS }
        if (splits.size < 2) return null
        val index = splits.random(random)
        return withGroup(p, g, p.groups[g].opts.filterIndexed { i, _ -> i != index })
    }

    private fun changeTrigger(p: Parsed, g: Int): Parsed? {
        val trigger = p.groups[g].trigger ?: return null
        val next = (TRIGGERS - trigger).random(random)
        return withGroup(p, g, p.groups[g].opts, next)
    }

    private fun dropGroup(p: Parsed, g: Int): Parsed? {
        if (g == 0 || p.groups.size < 2) return null
        return p.copy(groups = p.groups.filterIndexed { i, _ -> i != g })
    }
}
