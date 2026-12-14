package io.github.romanvht.byedpi.activities

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.adapters.ComposeOrderAdapter
import io.github.romanvht.byedpi.adapters.ComposeOrderAdapter.Target
import io.github.romanvht.byedpi.data.StrategyResult
import io.github.romanvht.byedpi.utility.ClipboardUtils
import io.github.romanvht.byedpi.utility.StrategyComposer
import io.github.romanvht.byedpi.utility.StrategyComposer.Chain
import io.github.romanvht.byedpi.utility.StrategyComposer.Issue
import io.github.romanvht.byedpi.utility.getPreferences
import io.github.romanvht.byedpi.utility.getStringNotNull

/**
 * Диалог сборки auto-команды: порядок стратегий, привязка к сервисам, превью.
 * Логика склейки — в [StrategyComposer], здесь только UI.
 */
class StrategyComposeDialog(
    private val context: Context,
    strategies: List<StrategyResult>,
    private val serviceRunning: Boolean,
    private val onApply: (String) -> Unit,
) {
    private val prefs = context.getPreferences()
    private val options = StrategyComposer.Options(
        timeout = prefs.getStringNotNull("byedpi_compose_timeout", StrategyComposer.DEFAULT_TIMEOUT),
        trigger = prefs.getStringNotNull("byedpi_compose_trigger", StrategyComposer.DEFAULT_TRIGGER),
        autoMode = prefs.getStringNotNull("byedpi_compose_automode", ""),
        sni = prefs.getStringNotNull("byedpi_proxytest_sni", "google.com"),
    )

    private val view = LayoutInflater.from(context).inflate(R.layout.dialog_compose, null)
    private val info: TextView = view.findViewById(R.id.composeInfo)
    private val warnings: TextView = view.findViewById(R.id.composeWarnings)
    private val preview: TextView = view.findViewById(R.id.composePreview)
    private val adapter = ComposeOrderAdapter(strategies) { update() }
    private var dialog: AlertDialog? = null
    private var result: StrategyComposer.Result? = null

    fun show() {
        val list: RecyclerView = view.findViewById(R.id.composeList)
        list.layoutManager = LinearLayoutManager(context)
        adapter.attach(list)

        dialog = AlertDialog.Builder(context)
            .setTitle(R.string.compose_title)
            .setView(view)
            .setPositiveButton(if (serviceRunning) R.string.compose_apply_restart else R.string.cmd_history_apply, null)
            .setNeutralButton(R.string.cmd_history_copy, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .apply {
                setOnShowListener {
                    getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val current = result ?: return@setOnClickListener
                        if (!current.isValid) return@setOnClickListener
                        dismiss()
                        onApply(current.command)
                    }
                    getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                        result?.command?.takeIf { it.isNotBlank() }?.let {
                            ClipboardUtils.copy(context, it, "command")
                        }
                    }
                    update()
                }
            }
        dialog?.show()
    }

    private fun update() {
        val chains = Target.entries.map { target ->
            Chain(hostsOf(target), adapter.items.filter { it.target == target }.map { it.strategy.command })
        }
        val current = StrategyComposer.composeChains(chains, options)
        result = current

        info.text = context.getString(R.string.compose_info,
            current.strategies, current.groups, StrategyComposer.MAX_GROUPS)
        preview.text = current.command

        val messages = (current.errors + current.warnings).map { describe(it) }
        warnings.visibility = if (messages.isEmpty()) View.GONE else View.VISIBLE
        warnings.text = messages.joinToString("\n") { "• $it" }

        dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = current.isValid
    }

    private fun hostsOf(target: Target): List<String> = when (target) {
        Target.All -> emptyList()
        Target.YouTube -> StrategyComposer.YOUTUBE_HOSTS
        Target.Instagram -> StrategyComposer.INSTAGRAM_HOSTS
    }

    private fun describe(issue: Issue): String = when (issue) {
        is Issue.GlobalConflict -> context.getString(R.string.compose_warn_conflict, issue.option, issue.kept, issue.dropped)
        is Issue.TooManyStrategies -> context.getString(R.string.compose_warn_strategies, StrategyComposer.WARN_STRATEGIES)
        is Issue.TooManyGroups -> context.getString(R.string.compose_err_groups, issue.count, StrategyComposer.MAX_GROUPS)
        is Issue.UnknownToken -> context.getString(R.string.compose_warn_unknown, issue.token)
        is Issue.OwnHosts -> context.getString(R.string.compose_warn_own_hosts, issue.group + 1)
        is Issue.InvalidSetting -> context.getString(R.string.compose_err_setting, issue.name, issue.value)
        Issue.Empty -> context.getString(R.string.compose_err_empty)
    }
}
