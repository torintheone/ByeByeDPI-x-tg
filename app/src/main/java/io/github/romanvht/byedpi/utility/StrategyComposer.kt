package io.github.romanvht.byedpi.utility

/**
 * Склейка нескольких стратегий byedpi в одну команду с группами `--auto`.
 *
 * Чистый Kotlin без Android: всё проверяется unit-тестами.
 *
 * Сверено с main.c ядра (app/src/main/cpp/byedpi), а не только с README:
 * - глобальные опции (порт, ip, таймаут и т. п.) ядро хранит в одном экземпляре,
 *   их выносим в начало один раз;
 * - `-L` и `-u` относятся к группе (dp->auto_level, dp->cache_ttl), а не ко всей команде;
 *   `-L` принимает буквы s,o,n, цифры ядро отвергает;
 * - номер группы ядро превращает в бит через `1 << id` (int), поэтому групп не больше 31;
 * - `-B N` ссылается на группу по номеру, при склейке номер сдвигается.
 */
object StrategyComposer {

    /** Предел групп: `dp->bit = 1 << dp->id`, сдвиг int, id 31 уже ломает маску. */
    const val MAX_GROUPS = 31

    /** Выше этого числа стратегий первые загрузки заметно замедляются. */
    const val WARN_STRATEGIES = 5

    const val DEFAULT_TIMEOUT = "3"
    const val DEFAULT_TRIGGER = "t,r,s"

    val YOUTUBE_HOSTS = listOf("youtube.com", "googlevideo.com", "ytimg.com", "youtu.be")
    val INSTAGRAM_HOSTS = listOf("instagram.com", "cdninstagram.com", "fbcdn.net")

    data class Options(
        /** Значение `-T`, если ни одна стратегия его не задала. Пусто — не добавлять. */
        val timeout: String = DEFAULT_TIMEOUT,
        /** Триггер группы, с которой начинается каждая следующая стратегия. */
        val trigger: String = DEFAULT_TRIGGER,
        /** Флаги `-L` (s,o,n) для каждой группы, начиная со второй. Пусто — не добавлять. */
        val autoMode: String = "",
        /** Подставляется вместо `{sni}`. */
        val sni: String = "google.com",
    )

    /** Цепочка стратегий, ограниченная доменами. Пустой список доменов — общая цепочка. */
    data class Chain(val hosts: List<String>, val strategies: List<String>)

    sealed class Issue {
        /** Глобальная опция задана в стратегиях по-разному, взято первое значение. */
        data class GlobalConflict(val option: String, val kept: String, val dropped: String) : Issue()
        data class TooManyStrategies(val count: Int) : Issue()
        data class TooManyGroups(val count: Int) : Issue()
        data class UnknownToken(val token: String) : Issue()
        /** В группе уже есть свой `-H`, домены сервиса к ней не добавлены. */
        data class OwnHosts(val group: Int) : Issue()
        data class InvalidSetting(val name: String, val value: String) : Issue()
        object Empty : Issue()
    }

    data class Result(
        val command: String,
        val groups: Int,
        val strategies: Int,
        val warnings: List<Issue>,
        /** Блокирующие проблемы: команду применять нельзя. */
        val errors: List<Issue>,
    ) {
        val isValid: Boolean get() = errors.isEmpty() && command.isNotBlank()
    }

    // ---- описание опций ядра ----

    private class Spec(val short: Char, val long: String, val hasArg: Boolean, val global: Boolean)

    private val specs = listOf(
        // глобальные: всё, что в help выше --timeout, плюс -T, -y и скрытые
        Spec('i', "ip", true, true),
        Spec('p', "port", true, true),
        Spec('D', "daemon", false, true),
        Spec('w', "pidfile", true, true),
        Spec('E', "transparent", false, true),
        Spec('c', "max-conn", true, true),
        Spec('N', "no-domain", false, true),
        Spec('X', "no-ipv6", false, true),
        Spec('U', "no-udp", false, true),
        Spec('I', "conn-ip", true, true),
        Spec('b', "buf-size", true, true),
        Spec('x', "debug", true, true),
        Spec('g', "def-ttl", true, true),
        Spec('F', "tfo", false, true),
        Spec('T', "timeout", true, true),
        Spec('y', "cache-file", true, true),
        Spec('Z', "wait-send", false, true),
        Spec('W', "await-int", true, true),
        Spec('P', "protect-path", true, true),
        Spec('C', "connect-to", true, true),
        Spec('/', "cache-merge", true, true),
        // групповые
        Spec('A', "auto", true, false),
        Spec('L', "auto-mode", true, false),
        Spec('u', "cache-ttl", true, false),
        Spec('B', "copy", true, false),
        Spec('K', "proto", true, false),
        Spec('H', "hosts", true, false),
        Spec('j', "ipset", true, false),
        Spec('V', "pf", true, false),
        Spec('R', "round", true, false),
        Spec('s', "split", true, false),
        Spec('d', "disorder", true, false),
        Spec('o', "oob", true, false),
        Spec('q', "disoob", true, false),
        Spec('f', "fake", true, false),
        Spec('S', "md5sig", false, false),
        Spec('n', "fake-sni", true, false),
        Spec('t', "ttl", true, false),
        Spec('l', "fake-data", true, false),
        Spec('O', "fake-offset", true, false),
        Spec('Q', "fake-tls-mod", true, false),
        Spec('e', "oob-data", true, false),
        Spec('M', "mod-http", true, false),
        Spec('r', "tlsrec", true, false),
        Spec('m', "tlsminor", true, false),
        Spec('a', "udp-fake", true, false),
        Spec('Y', "drop-sack", false, false),
        Spec('#', "comment", true, false),
    )
    private val byShort = specs.associateBy { it.short }
    private val byLong = specs.associateBy { it.long }
    private val ignored = setOf("-h", "--help", "-v", "--version")

    /** Опция после разбора. `raw` — токен как был, для неизвестных. */
    data class Opt(val name: Char, val arg: String?, val raw: String? = null) {
        val isUnknown: Boolean get() = raw != null
    }

    /** Группа: опции до следующего `-A`. У первой группы стратегии trigger == null. */
    data class Group(val trigger: String?, val opts: List<Opt>)

    data class Parsed(val globals: List<Opt>, val groups: List<Group>, val unknown: List<String>)

    /** Разбор одной стратегии: глобальные опции отдельно, остальное по группам. */
    fun parse(strategy: String, sni: String = "google.com"): Parsed {
        val text = strategy.replace("{sni}", "\"$sni\"")
        val tokens = shellSplit(text)
        val globals = mutableListOf<Opt>()
        val unknown = mutableListOf<String>()
        val groups = mutableListOf<Group>()
        var trigger: String? = null
        var current = mutableListOf<Opt>()

        fun add(opt: Opt) {
            val spec = byShort[opt.name]
            when {
                opt.isUnknown -> current.add(opt)
                spec != null && spec.global -> globals.add(opt)
                opt.name == 'A' -> {
                    groups.add(Group(trigger, current))
                    trigger = opt.arg.orEmpty()
                    current = mutableListOf()
                }
                else -> current.add(opt)
            }
        }

        var i = 0
        while (i < tokens.size) {
            val token = tokens[i]
            i++
            if (token in ignored) continue
            if (token.startsWith("--") && token.length > 2) {
                val body = token.substring(2)
                val name = body.substringBefore('=')
                val spec = byLong[name]
                if (spec == null) {
                    unknown.add(token)
                    add(Opt('?', null, token))
                    continue
                }
                val arg = when {
                    !spec.hasArg -> null
                    '=' in body -> body.substringAfter('=')
                    i < tokens.size -> tokens[i++]
                    else -> ""
                }
                add(Opt(spec.short, arg))
            } else if (token.startsWith("-") && token.length > 1) {
                // getopt: связка флагов без аргумента (-SY), аргумент слитно (-s1) или отдельно (-s 1)
                var j = 1
                while (j < token.length) {
                    val spec = byShort[token[j]]
                    if (spec == null) {
                        unknown.add(token)
                        add(Opt('?', null, token))
                        break
                    }
                    if (!spec.hasArg) {
                        add(Opt(spec.short, null))
                        j++
                        continue
                    }
                    val arg = when {
                        j + 1 < token.length -> token.substring(j + 1)
                        i < tokens.size -> tokens[i++]
                        else -> ""
                    }
                    add(Opt(spec.short, arg))
                    break
                }
            } else {
                unknown.add(token)
                add(Opt('?', null, token))
            }
        }
        groups.add(Group(trigger, current))
        return Parsed(globals, groups, unknown)
    }

    /** Склейка стратегий в одну цепочку. */
    fun compose(strategies: List<String>, options: Options = Options()): Result =
        composeChains(listOf(Chain(emptyList(), strategies)), options)

    /**
     * Склейка по сервисам: сначала цепочки с доменами (каждая группа получает `-H`),
     * общая цепочка — последней. Каждая цепочка начинается группой `-An`: её ядро
     * выбирает для нового соединения, если домен подходит.
     */
    fun composeChains(chains: List<Chain>, options: Options = Options()): Result {
        val warnings = mutableListOf<Issue>()
        val errors = mutableListOf<Issue>()

        val trigger = options.trigger.trim().ifEmpty { DEFAULT_TRIGGER }
        if (!trigger.matches(Regex("""[trsnc](,[trsnc])*"""))) {
            errors.add(Issue.InvalidSetting("trigger", options.trigger))
        }
        val autoMode = options.autoMode.trim()
        if (autoMode.isNotEmpty() && !autoMode.matches(Regex("""[son](,[son])*"""))) {
            errors.add(Issue.InvalidSetting("auto-mode", options.autoMode))
        }
        val timeout = options.timeout.trim()
        if (timeout.isNotEmpty() && timeout.toFloatOrNull()?.takeIf { it > 0 } == null) {
            errors.add(Issue.InvalidSetting("timeout", options.timeout))
        }

        val ordered = chains.filter { it.hosts.isNotEmpty() } + chains.filter { it.hosts.isEmpty() }
        val nonEmpty = ordered.map { chain ->
            chain.copy(strategies = chain.strategies.map { it.trim() }.filter { it.isNotEmpty() }.distinct())
        }.filter { it.strategies.isNotEmpty() }

        val totalStrategies = nonEmpty.sumOf { it.strategies.size }
        if (totalStrategies == 0) {
            return Result("", 0, 0, warnings, errors + Issue.Empty)
        }
        if (totalStrategies > WARN_STRATEGIES) warnings.add(Issue.TooManyStrategies(totalStrategies))

        val globals = linkedMapOf<Char, Opt>()
        val groups = mutableListOf<Group>()

        for (chain in nonEmpty) {
            val hostsArg = chain.hosts.takeIf { it.isNotEmpty() }?.joinToString(" ", prefix = ":")
            chain.strategies.forEachIndexed { index, strategy ->
                val parsed = parse(strategy, options.sni)
                parsed.unknown.forEach { warnings.add(Issue.UnknownToken(it)) }
                for (opt in parsed.globals) {
                    val kept = globals[opt.name]
                    if (kept == null) {
                        globals[opt.name] = opt
                    } else if (kept.arg != opt.arg) {
                        warnings.add(Issue.GlobalConflict(render(kept.name, null).trim(),
                            kept.arg.orEmpty(), opt.arg.orEmpty()))
                    }
                }

                val offset = groups.size
                var own = parsed.groups.map { group ->
                    group.copy(opts = group.opts.map { opt ->
                        if (opt.name == 'B') shiftCopy(opt, offset) else opt
                    })
                }
                // Стратегия, начинающаяся с -A: пустая первая группа не нужна, если это не начало команды
                if (offset > 0 && own.size > 1 && own[0].opts.isEmpty()) {
                    own = own.drop(1)
                    if (index == 0) own = listOf(own[0].copy(trigger = "n")) + own.drop(1)
                }

                own.forEachIndexed { groupIndex, group ->
                    var result = group
                    if (groupIndex == 0 && result.trigger == null) {
                        result = result.copy(trigger = when {
                            offset == 0 -> null
                            index == 0 -> "n"   // начало новой цепочки сервиса
                            else -> trigger
                        })
                    }
                    if (hostsArg != null) {
                        if (result.opts.any { it.name == 'H' }) {
                            warnings.add(Issue.OwnHosts(groups.size))
                        } else {
                            result = result.copy(opts = listOf(Opt('H', hostsArg)) + result.opts)
                        }
                    }
                    if (autoMode.isNotEmpty() && groups.isNotEmpty() && result.opts.none { it.name == 'L' }) {
                        result = result.copy(opts = result.opts + Opt('L', autoMode))
                    }
                    groups.add(result)
                }
            }
        }

        if (timeout.isNotEmpty() && 'T' !in globals) globals['T'] = Opt('T', timeout)

        val groupCount = countGroups(groups)
        if (groupCount > MAX_GROUPS) errors.add(Issue.TooManyGroups(groupCount))

        val command = render(globals.values, groups)

        return Result(command, groupCount, totalStrategies, warnings.distinct(), errors)
    }

    /** Команда из разобранных частей: глобальные опции, затем группы. */
    fun render(globals: Collection<Opt>, groups: List<Group>): String = buildString {
        globals.forEach { append(render(it)) }
        groups.forEach { group ->
            group.trigger?.let { append(render('A', it)) }
            group.opts.forEach { append(render(it)) }
        }
    }.trim()

    fun render(parsed: Parsed): String = render(parsed.globals, parsed.groups)

    /** Каноническая запись стратегии: для сравнения и дедупликации. */
    fun normalize(strategy: String, sni: String = "google.com"): String = render(parse(strategy, sni))

    /** Сколько групп создаст ядро, включая ту, что оно добавляет само, если все группы ограничены. */
    fun countGroups(groups: List<Group>): Int {
        val allLimited = groups.all { group ->
            group.opts.any { it.name in "HKVj" } ||
                (group.trigger != null && group.trigger.any { it in "trsc" })
        }
        return groups.size + if (allLimited) 1 else 0
    }

    /** Число групп в готовой команде. */
    fun countGroups(command: String): Int = countGroups(parse(command).groups)

    private fun shiftCopy(opt: Opt, offset: Int): Opt {
        val n = opt.arg?.toIntOrNull() ?: return opt
        return opt.copy(arg = (n + offset).toString())
    }

    private fun render(opt: Opt): String =
        if (opt.isUnknown) " " + quote(opt.raw.orEmpty()) else render(opt.name, opt.arg)

    private fun render(name: Char, arg: String?): String = when {
        arg == null -> " -$name"
        isSimple(arg) -> " -$name$arg"
        else -> " -$name ${quote(arg)}"
    }

    private fun isSimple(arg: String): Boolean =
        arg.isNotEmpty() && arg.none { it.isWhitespace() || it == '"' || it == '\'' || it == '\\' }

    /** Кавычки в стиле shellSplit: внутри "..." экранируется только сама кавычка. */
    fun quote(value: String): String =
        if (isSimple(value)) value else "\"" + value.replace("\"", "\\\"") + "\""
}
