package io.github.romanvht.byedpi.activities

import android.content.Intent
import android.content.res.ColorStateList
import android.net.VpnService
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.adapters.StrategyResultAdapter
import io.github.romanvht.byedpi.data.AppStatus
import io.github.romanvht.byedpi.data.Mode
import io.github.romanvht.byedpi.data.SearchRequest
import io.github.romanvht.byedpi.data.StrategyResult
import io.github.romanvht.byedpi.data.TestState
import io.github.romanvht.byedpi.ewenloy.tgws.EwenloyTgWsServiceExtension
import io.github.romanvht.byedpi.ewenloy.tgws.NativeProxy
import io.github.romanvht.byedpi.ewenloy.tgws.TgWsProxyService
import io.github.romanvht.byedpi.services.ServiceManager
import io.github.romanvht.byedpi.services.TestService
import io.github.romanvht.byedpi.services.appStatus
import io.github.romanvht.byedpi.utility.HistoryUtils
import io.github.romanvht.byedpi.utility.StrategyComposer
import io.github.romanvht.byedpi.utility.StrategyMutator
import io.github.romanvht.byedpi.utility.StrategySearch
import io.github.romanvht.byedpi.utility.getIntStringNotNull
import io.github.romanvht.byedpi.utility.getPreferences
import io.github.romanvht.byedpi.utility.mode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

class TestActivity : BaseActivity() {

    private lateinit var strategiesRecyclerView: RecyclerView
    private lateinit var progressTextView: TextView
    private lateinit var disclaimerTextView: TextView
    private lateinit var startStopButton: MaterialButton
    private lateinit var strategyAdapter: StrategyResultAdapter
    private lateinit var cmdHistoryUtils: HistoryUtils

    private val strategies = mutableListOf<StrategyResult>()
    private var renderedRunId = -1L
    private val isTesting: Boolean get() = TestService.isRunning
    private val prefs by lazy { getPreferences() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ServiceManager.refresh(this)
        setContentView(R.layout.activity_proxy_test)
        setupToolbar()

        cmdHistoryUtils = HistoryUtils(this)
        strategiesRecyclerView = findViewById(R.id.strategiesRecyclerView)
        startStopButton = findViewById(R.id.startStopButton)
        progressTextView = findViewById(R.id.progressTextView)
        disclaimerTextView = findViewById(R.id.disclaimerTextView)

        strategyAdapter = StrategyResultAdapter(this,
            onApply = { command ->
                addToHistory(command)
            },
            onSelectionChanged = { updateStartStopButton() }
        )

        strategiesRecyclerView.layoutManager = LinearLayoutManager(this)
        strategiesRecyclerView.adapter = strategyAdapter

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TestService.state.collect { state ->
                    renderState(state)
                    if (!state.isLoaded && !state.isRunning) TestService.loadResults(applicationContext)
                }
            }
        }

        startStopButton.setOnClickListener {
            startStopButton.isClickable = false

            when {
                strategyAdapter.selectionMode -> showComposeDialog()
                isTesting -> TestService.stop()
                else -> TestService.start(this)
            }

            startStopButton.postDelayed({ startStopButton.isClickable = true }, 1000)
        }

        startStopButton.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                startStopButton.strokeWidth = 10
                startStopButton.strokeColor = ColorStateList.valueOf(android.graphics.Color.argb(100, 0, 0, 0))
            } else {
                startStopButton.strokeWidth = 0
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (strategyAdapter.selectionMode) {
                    setSelectionMode(false)
                    return
                }
                if (!isTesting && appStatus.first == AppStatus.Running) {
                    val intent = Intent(this@TestActivity, MainActivity::class.java)
                    intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    startActivity(intent)
                }
                finish()
            }
        })

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    override fun onCreateOptionsMenu(menu: Menu?): Boolean {
        menuInflater.inflate(R.menu.menu_test, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val selecting = strategyAdapter.selectionMode
        menu.findItem(R.id.action_compose)?.isVisible = !selecting
        menu.findItem(R.id.action_search)?.isVisible = !selecting
        menu.findItem(R.id.action_select_best)?.isVisible = selecting
        menu.findItem(R.id.action_compose_cancel)?.isVisible = selecting
        menu.findItem(R.id.action_copy_log)?.isVisible = !selecting
        menu.findItem(R.id.action_settings)?.isVisible = !selecting
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_compose -> {
                when {
                    isTesting -> Toast.makeText(this, R.string.test_unavailable, Toast.LENGTH_SHORT).show()
                    strategies.none { it.isCompleted } ->
                        Toast.makeText(this, R.string.compose_no_results, Toast.LENGTH_SHORT).show()
                    else -> {
                        setSelectionMode(true)
                        Toast.makeText(this, R.string.compose_select_hint, Toast.LENGTH_SHORT).show()
                    }
                }
                true
            }
            R.id.action_search -> {
                if (isTesting) {
                    Toast.makeText(this, R.string.test_unavailable, Toast.LENGTH_SHORT).show()
                } else {
                    showSearchDialog()
                }
                true
            }
            R.id.action_select_best -> {
                strategyAdapter.selectBest(StrategyComposer.WARN_STRATEGIES)
                true
            }
            R.id.action_compose_cancel -> {
                setSelectionMode(false)
                true
            }
            R.id.action_copy_log -> {
                copyLog()
                true
            }
            R.id.action_settings -> {
                if (!isTesting) {
                    val intent = Intent(this, TestSettingsActivity::class.java)
                    startActivity(intent)
                } else {
                    Toast.makeText(this, R.string.test_unavailable, Toast.LENGTH_SHORT).show()
                }
                true
            }
            android.R.id.home -> {
                onBackPressedDispatcher.onBackPressed()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun setSelectionMode(enabled: Boolean) {
        strategyAdapter.setSelectionMode(enabled)
        updateStartStopButton()
        invalidateOptionsMenu()
    }

    private fun updateStartStopButton() {
        startStopButton.text = when {
            strategyAdapter.selectionMode ->
                getString(R.string.compose_button, strategyAdapter.selectedStrategies().size)
            isTesting -> getString(R.string.test_stop)
            else -> getString(R.string.test_start)
        }
    }

    private fun showComposeDialog() {
        val selected = strategyAdapter.selectedStrategies()
        if (selected.isEmpty()) {
            Toast.makeText(this, R.string.compose_select_hint, Toast.LENGTH_SHORT).show()
            return
        }
        StrategyComposeDialog(this, selected, appStatus.first == AppStatus.Running) { command ->
            setSelectionMode(false)
            addToHistory(command)
        }.show()
    }

    private fun showSearchDialog() {
        val config = StrategySearch.Config(
            generations = prefs.getIntStringNotNull("byedpi_search_generations", 3).coerceIn(1, 10),
            mutationsPerParent = prefs.getIntStringNotNull("byedpi_search_mutations", 6).coerceIn(1, 20),
            keep = prefs.getIntStringNotNull("byedpi_search_keep", 5).coerceIn(1, 10),
            timeLimitMs = prefs.getIntStringNotNull("byedpi_search_time", 20).coerceIn(1, 180) * 60_000L,
        )
        // Затравка — лучшие стратегии последней проверки, где был хоть один успешный запрос
        val seeds = strategies
            .filter { it.isCompleted && it.successCount > 0 }
            .sortedWith(compareByDescending<StrategyResult> { it.successPercentage }.thenByDescending { it.successCount })
            .take(config.keep)
            .map { it.command }
        if (seeds.isEmpty()) {
            Toast.makeText(this, R.string.search_no_seeds, Toast.LENGTH_LONG).show()
            return
        }

        val profiles = listOf(
            SearchRequest.PROFILE_LISTS to R.string.search_profile_lists,
            SearchRequest.PROFILE_YOUTUBE to R.string.search_profile_youtube,
            SearchRequest.PROFILE_SOCIAL to R.string.search_profile_social,
        )
        val padding = (20 * resources.displayMetrics.density).toInt()
        val planned = StrategySearch(config, StrategyMutator(kotlin.random.Random(0))).plannedEvaluations(seeds.size)
        val group = RadioGroup(this)
        profiles.forEachIndexed { index, (_, title) ->
            group.addView(RadioButton(this).apply {
                id = View.generateViewId()
                text = getString(title)
                isChecked = index == 0
            })
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            addView(TextView(this@TestActivity).apply {
                text = getString(R.string.search_warning, seeds.size, planned,
                    (config.timeLimitMs / 60_000L).toInt())
            })
            addView(TextView(this@TestActivity).apply {
                text = getString(R.string.search_profile)
                setPadding(0, padding / 2, 0, 0)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            addView(group)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.search_title)
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton(R.string.search_begin) { _, _ ->
                val checked = (0 until group.childCount).indexOfFirst { (group.getChildAt(it) as RadioButton).isChecked }
                val profile = profiles.getOrNull(checked)?.first ?: SearchRequest.PROFILE_LISTS
                TestService.startSearch(this, SearchRequest(seeds, profile, config))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun renderState(state: TestState) {
        if (state.isRunning && strategyAdapter.selectionMode) setSelectionMode(false)
        updateStartStopButton()
        startStopButton.isEnabled = !state.isStopping
        if (state.isRunning) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        progressTextView.text = when {
            state.isRunning && state.isSearch && state.searchGeneration == 0 ->
                getString(R.string.search_progress_seeds, state.currentStrategy, state.searchPlanned)
            state.isRunning && state.isSearch -> getString(R.string.search_progress,
                state.searchGeneration, state.searchGenerations, state.currentStrategy, state.searchPlanned)
            state.isRunning && state.currentStrategy > 0 -> getString(R.string.test_process, state.currentStrategy, state.strategies.size)
            state.isRunning -> ""
            state.failed || state.wasInterrupted -> getString(R.string.test_proxy_error)
            state.strategies.isNotEmpty() -> getString(R.string.test_complete)
            else -> ""
        }
        disclaimerTextView.visibility = if (state.wasInterrupted || (!state.isRunning && state.strategies.isEmpty())) View.VISIBLE else View.GONE
        disclaimerTextView.text = getString(if (state.wasInterrupted) R.string.test_crash else R.string.test_disclaimer)

        strategyAdapter.setTestingState(state.isRunning)
        val replace = renderedRunId != state.runId || strategies.map { it.command } != state.strategies.map { it.command }
        val reorder = replace || strategies.indices.any { strategies[it].isCompleted != state.strategies[it].isCompleted }
        if (replace) {
            strategies.clear()
            strategies.addAll(state.strategies.map { it.copy(siteResults = it.siteResults.toMutableList()) })
            renderedRunId = state.runId
        } else {
            strategies.forEachIndexed { index, strategy ->
                val value = state.strategies[index]
                if (strategy.copy(isExpanded = value.isExpanded) != value) {
                    strategy.successCount = value.successCount
                    strategy.totalRequests = value.totalRequests
                    strategy.currentProgress = value.currentProgress
                    strategy.isCompleted = value.isCompleted
                    strategy.siteResults.clear()
                    strategy.siteResults.addAll(value.siteResults)
                    if (!reorder) strategyAdapter.updateStrategy(strategy)
                }
            }
        }
        if (reorder) strategyAdapter.updateStrategies(strategies)
    }

    private fun addToHistory(command: String) {
        if (isTesting) return

        prefs.edit(commit = true) {
            putString("byedpi_cmd_args", command)
            // Команда работает только в режиме командной строки: иначе ядро возьмёт UI-настройки
            putBoolean("byedpi_enable_cmd_settings", true)
        }
        lifecycleScope.launch(Dispatchers.IO) {
            cmdHistoryUtils.addCommand(command)

            val mode = prefs.mode()
            if (mode == Mode.VPN && VpnService.prepare(this@TestActivity) != null) return@launch

            val toastText = withContext(Dispatchers.Main) {
                if (!isTesting && appStatus.first == AppStatus.Running) {
                    ServiceManager.restart(this@TestActivity, mode)
                    R.string.service_restart
                } else {
                    R.string.cmd_history_applied
                }
            }

            withContext(Dispatchers.Main) {
                Toast.makeText(this@TestActivity, toastText, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun copyLog() {
        val completeStrategies = strategies.filter { it.isCompleted }

        if (completeStrategies.isEmpty()) {
            Toast.makeText(this, R.string.toast_copied, Toast.LENGTH_SHORT).show()
            return
        }

        val sb = StringBuilder()

        completeStrategies.forEach { strategy ->
            sb.appendLine("${strategy.command}\n")

            strategy.siteResults.forEach { site ->
                sb.appendLine("${site.site} - ${site.successCount}/${site.totalCount}")
            }

            sb.appendLine("\n${strategy.successCount}/${strategy.totalRequests}")
            sb.appendLine("-------------")
        }

        val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val clip = android.content.ClipData.newPlainText("proxy_test_log", sb.toString())
        clipboard.setPrimaryClip(clip)

        Toast.makeText(this, R.string.toast_copied, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val PROTO_MTPROTO = 0
        const val PROTO_SOCKS5 = 1
        const val PROTO_UNKNOWN = 2
    }

    /**
     * Определяет тип прокси на локальном порту.
     * MTProto-прокси (tgwsproxy) ждёт 64-байтный obfuscated2-handshake и молчит
     * на чужие данные. SOCKS5-сервер ответил бы 0x05 на greeting 0x05 0x01 0x00.
     */
    private fun detectProxyProtocol(host: String, port: Int): Int {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), 3000)
                socket.soTimeout = 2500
                val out = socket.getOutputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00)) // SOCKS5 greeting
                out.flush()
                when (val first = socket.getInputStream().read()) {
                    0x05 -> PROTO_SOCKS5          // ответил как SOCKS5 — не то
                    -1 -> PROTO_MTPROTO           // сразу закрыл — поведение MTProto
                    else -> PROTO_UNKNOWN         // неизвестный ответ
                }
            }
        } catch (_: java.net.SocketTimeoutException) {
            PROTO_MTPROTO // молчит, ждёт 64-байтный handshake — это MTProto
        } catch (_: Exception) {
            PROTO_UNKNOWN // соединение сброшено или иная ошибка
        }
    }

    private fun isHostReachable(host: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }
}
