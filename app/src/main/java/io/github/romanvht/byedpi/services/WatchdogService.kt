package io.github.romanvht.byedpi.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.activities.MainActivity
import io.github.romanvht.byedpi.activities.TestActivity
import io.github.romanvht.byedpi.data.AppStatus
import io.github.romanvht.byedpi.data.START_ACTION
import io.github.romanvht.byedpi.utility.HistoryUtils
import io.github.romanvht.byedpi.utility.SiteCheckUtils
import io.github.romanvht.byedpi.utility.WatchdogPolicy
import io.github.romanvht.byedpi.utility.WatchdogPolicy.Action
import io.github.romanvht.byedpi.utility.getCmdArgs
import io.github.romanvht.byedpi.utility.getCmdEnable
import io.github.romanvht.byedpi.utility.getIntStringNotNull
import io.github.romanvht.byedpi.utility.getPreferences
import io.github.romanvht.byedpi.utility.getStringNotNull
import io.github.romanvht.byedpi.utility.mode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DateFormat
import java.util.Date

/**
 * Сторож стратегий. Живёт в основном процессе (не в :native): ядро и TUN там
 * перезапускаются целиком, а сторож должен пережить перезапуск.
 *
 * Раз в интервал при включённом экране запрашивает контрольный домен через SOCKS
 * byedpi. При провале проверяет прямой доступ (приложение исключено из VPN):
 * если сети нет — ничего не делает. Решения принимает [WatchdogPolicy];
 * переключение = записать команду в byedpi_cmd_args и ServiceManager.restart.
 */
class WatchdogService : Service() {

    companion object {
        private const val TAG = "StrategyWatchdog"
        private const val NOTIFICATION_ID = 6
        private const val ALERT_ID = 7
        private const val CHANNEL = "StrategyWatchdog"
        private const val ALERT_CHANNEL = "StrategyWatchdogAlert"
        private const val MIN_BYTES = 20 * 1024L
        private const val PROBE_TIMEOUT = 8L
        /** Сколько статус Halted после нашего переключения не считается выключением сервиса. */
        private const val SWITCH_GRACE_MS = 30_000L

        const val PREF_ENABLED = "byedpi_watchdog_enabled"
        const val PREF_INTERVAL = "byedpi_watchdog_interval"
        const val PREF_THRESHOLD = "byedpi_watchdog_threshold"
        const val PREF_PAUSE = "byedpi_watchdog_pause"
        const val PREF_DOMAIN = "byedpi_watchdog_domain"
        const val PREF_DIRECT = "byedpi_watchdog_direct"
        const val PREF_POOL = "byedpi_watchdog_pool"
        private const val PREF_GOOD = "byedpi_watchdog_good_"

        const val DEFAULT_INTERVAL = 45
        const val DEFAULT_THRESHOLD = 2
        const val DEFAULT_PAUSE = 150
        const val DEFAULT_DOMAIN = "https://www.youtube.com/"
        const val DEFAULT_DIRECT = "https://connectivitycheck.gstatic.com/generate_204"

        @Volatile private var running = false
        @Volatile private var switchingUntil = 0L

        /**
         * Привести сторож в соответствие с настройкой и состоянием ByeDPI.
         * Вызывается при каждой смене статуса (ServiceManager.publish) и из настроек.
         */
        fun sync(context: Context) {
            val app = context.applicationContext
            val enabled = app.getPreferences().getBoolean(PREF_ENABLED, false)
            val active = appStatus.first == AppStatus.Running || SystemClock.elapsedRealtime() < switchingUntil
            val shouldRun = enabled && active && !TestService.isRunning
            if (shouldRun && !running) {
                try {
                    ContextCompat.startForegroundService(app, Intent(app, WatchdogService::class.java).setAction(START_ACTION))
                } catch (e: Exception) {
                    // Android 12+: из фона foreground-сервис не запустить, подхватится при следующем запуске
                    Log.w(TAG, "Cannot start watchdog", e)
                }
            } else if (!shouldRun && running) {
                app.stopService(Intent(app, WatchdogService::class.java))
            }
        }

        fun pool(context: Context): List<String> {
            val explicit = context.getPreferences().getStringNotNull(PREF_POOL, "")
                .lines().map { it.trim() }.filter { it.isNotEmpty() }
            return explicit.ifEmpty { HistoryUtils(context).getPinnedHistory().map { it.text } }
        }
    }

    private sealed class Status {
        object Waiting : Status()
        data class Ok(val time: Long) : Status()
        data class Failing(val count: Int, val threshold: Int) : Status()
        object NoNetwork : Status()
        object Switched : Status()
        object Exhausted : Status()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var loop: Job? = null
    private var policy: WatchdogPolicy? = null
    private var policyThreshold = 0
    private var pauseUntil = 0L
    private var status: Status = Status.Waiting
    private var networkKey: String? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON) wake.trySend(Unit)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        createChannels()
        ContextCompat.registerReceiver(this, screenReceiver,
            IntentFilter(Intent.ACTION_SCREEN_ON), ContextCompat.RECEIVER_NOT_EXPORTED)
        registerNetworkCallback()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification())
            }
        } catch (e: Exception) {
            Log.e(TAG, "Cannot enter foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (loop == null) loop = scope.launch { runLoop() }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Exception) {
        }
        networkCallback?.let {
            try {
                (getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        super.onDestroy()
    }

    private suspend fun runLoop() {
        val power = getSystemService(POWER_SERVICE) as PowerManager
        var nextCheck = SystemClock.elapsedRealtime()
        while (scope.isActive) {
            val wait = nextCheck - SystemClock.elapsedRealtime()
            // Внеочередная проверка: включение экрана или смена сети приходят в wake
            val woken = wait <= 0 || withTimeoutOrNull(wait) { wake.receive() } != null
            if (!power.isInteractive) {
                wake.receive() // экран выключен: ждём включения, проверки на паузе
                nextCheck = SystemClock.elapsedRealtime()
                continue
            }
            val now = SystemClock.elapsedRealtime()
            if (now < pauseUntil) {
                nextCheck = pauseUntil
                continue
            }
            if (!woken && now < nextCheck) continue
            val prefs = getPreferences()
            nextCheck = now + prefs.getIntStringNotNull(PREF_INTERVAL, DEFAULT_INTERVAL).coerceIn(15, 3600) * 1000L
            try {
                check()
            } catch (e: Exception) {
                Log.e(TAG, "Check failed", e)
            }
        }
    }

    private suspend fun check() {
        if (appStatus.first != AppStatus.Running || TestService.isRunning) {
            // После перезапуска процесса системой статус здесь ещё «остановлен»:
            // ServiceManager найдёт работающий :native и опубликует Running
            ServiceManager.refresh(this)
            setStatus(Status.Waiting)
            return
        }
        val prefs = getPreferences()
        val threshold = prefs.getIntStringNotNull(PREF_THRESHOLD, DEFAULT_THRESHOLD).coerceIn(1, 10)
        val policy = policy?.takeIf { policyThreshold == threshold }
            ?: WatchdogPolicy(threshold).also { policy = it; policyThreshold = threshold }

        val configuration = withContext(Dispatchers.IO) { NativeEngine.configuration(this@WatchdogService) }
        val host = when (configuration.host) {
            "0.0.0.0" -> "127.0.0.1"
            "::", "[::]" -> "::1"
            else -> configuration.host
        }
        val domain = prefs.getStringNotNull(PREF_DOMAIN, DEFAULT_DOMAIN).trim().ifEmpty { DEFAULT_DOMAIN }
        val proxied = SiteCheckUtils(host, configuration.port).isReachable(domain, PROBE_TIMEOUT, MIN_BYTES)

        val network = networkKey ?: "other"
        val snapshot = WatchdogPolicy.Snapshot(
            current = currentCommand(),
            pool = pool(this),
            network = network,
            goodForNetwork = prefs.getString(PREF_GOOD + network, null),
        )

        var noNetwork = false
        val action = if (proxied) {
            policy.onSuccess(snapshot)
        } else {
            val direct = prefs.getStringNotNull(PREF_DIRECT, DEFAULT_DIRECT).trim().ifEmpty { DEFAULT_DIRECT }
            if (SiteCheckUtils(null, 0).isReachable(direct, PROBE_TIMEOUT)) {
                policy.onFailure(snapshot)
            } else {
                noNetwork = true
                setStatus(Status.NoNetwork)
                policy.onNoNetwork()
            }
        }
        Log.i(TAG, "proxied=$proxied network=$network action=$action")

        when (action) {
            is Action.Remember -> {
                if (action.command.isNotBlank()) prefs.edit { putString(PREF_GOOD + action.network, action.command) }
                setStatus(Status.Ok(System.currentTimeMillis()))
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(ALERT_ID)
            }
            is Action.Switch -> switchTo(action.command, prefs.getIntStringNotNull(PREF_PAUSE, DEFAULT_PAUSE))
            Action.Exhausted -> {
                setStatus(Status.Exhausted)
                showExhausted()
            }
            Action.None -> if (!proxied && !noNetwork && !policy.exhausted) {
                setStatus(Status.Failing(policy.failures, threshold))
            }
        }
    }

    private fun switchTo(command: String, pauseSec: Int) {
        // Пока шла проверка, сервис могли выключить: restart тогда включил бы его снова
        if (appStatus.first != AppStatus.Running || TestService.isRunning) return
        Log.i(TAG, "Switching strategy to: $command")
        getPreferences().edit(commit = true) {
            putString("byedpi_cmd_args", command)
            putBoolean("byedpi_enable_cmd_settings", true)
        }
        switchingUntil = SystemClock.elapsedRealtime() + SWITCH_GRACE_MS
        pauseUntil = SystemClock.elapsedRealtime() + pauseSec.coerceIn(30, 1800) * 1000L
        setStatus(Status.Switched)
        ServiceManager.restart(this, getPreferences().mode())
    }

    private fun currentCommand(): String {
        val prefs = getPreferences()
        return if (prefs.getCmdEnable()) prefs.getCmdArgs() else ""
    }

    // ---- сеть ----

    private fun registerNetworkCallback() {
        val manager = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val key = when {
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                    else -> "other"
                }
                scope.launch {
                    val previous = networkKey
                    networkKey = key
                    if (previous != null && previous != key) {
                        Log.i(TAG, "Network changed: $previous -> $key")
                        policy?.onNetworkChanged()
                        pauseUntil = 0
                        wake.trySend(Unit)
                    }
                }
            }
        }
        try {
            // Приложение исключено из VPN, поэтому сеть по умолчанию для него — реальная (Wi-Fi/мобильная)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                manager.registerDefaultNetworkCallback(callback)
            } else {
                manager.registerNetworkCallback(
                    NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
                    callback,
                )
            }
            networkCallback = callback
        } catch (e: Exception) {
            Log.w(TAG, "Cannot watch network changes", e)
        }
    }

    // ---- уведомления ----

    private fun setStatus(value: Status) {
        status = value
        if (running) (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIFICATION_ID, notification())
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, getString(R.string.watchdog_channel), NotificationManager.IMPORTANCE_MIN
        ).apply { setShowBadge(false) })
        manager.createNotificationChannel(NotificationChannel(
            ALERT_CHANNEL, getString(R.string.watchdog_alert_channel), NotificationManager.IMPORTANCE_DEFAULT
        ))
    }

    private fun strategyLabel(): String {
        val command = currentCommand()
        if (command.isBlank()) return getString(R.string.watchdog_ui_settings)
        val named = HistoryUtils(this).getHistory().firstOrNull { it.text == command }?.name
        return named?.takeIf { it.isNotBlank() } ?: command.take(60).let { if (command.length > 60) "$it…" else it }
    }

    private fun statusText(): String = when (val value = status) {
        Status.Waiting -> getString(R.string.watchdog_status_waiting)
        is Status.Ok -> getString(R.string.watchdog_status_ok,
            DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(value.time)))
        is Status.Failing -> getString(R.string.watchdog_status_failing, value.count, value.threshold)
        Status.NoNetwork -> getString(R.string.watchdog_status_no_network)
        Status.Switched -> getString(R.string.watchdog_status_switched)
        Status.Exhausted -> getString(R.string.watchdog_status_exhausted)
    }

    private fun notification(): Notification {
        val strategy = getString(R.string.watchdog_strategy, strategyLabel())
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.watchdog_title))
            .setContentText(strategy)
            .setStyle(NotificationCompat.BigTextStyle().bigText("$strategy\n${statusText()}"))
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(PendingIntent.getActivity(this, 0,
                Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    private fun showExhausted() {
        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.watchdog_exhausted_title))
            .setContentText(getString(R.string.watchdog_exhausted_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(getString(R.string.watchdog_exhausted_text)))
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(this, 1,
                Intent(this, TestActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(ALERT_ID, notification)
    }
}
