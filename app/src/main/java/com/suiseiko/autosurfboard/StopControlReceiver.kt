package com.suiseiko.autosurfboard

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class StopControlReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "AutoSurfboard"
        private const val ALARM_REQUEST_CODE = 1001
        private const val SHORT_DELAY_LIMIT_MS = 8000L

        const val STATUS_PREFS_NAME = "runtime_status"
        const val KEY_LAST_STOP_EVENT = "last_stop_event"
        const val KEY_STARTED_BY_US = "started_by_us"

        const val ACTION_APP_FOREGROUND = "com.suiseiko.autosurfboard.ACTION_APP_FOREGROUND"
        const val ACTION_APP_BACKGROUND = "com.suiseiko.autosurfboard.ACTION_APP_BACKGROUND"
        const val ACTION_MARK_STARTED_BY_US = "com.suiseiko.autosurfboard.ACTION_MARK_STARTED_BY_US"
        const val ACTION_EXECUTE_STOP = "com.suiseiko.autosurfboard.ACTION_EXECUTE_STOP"

        const val EXTRA_PACKAGE = "package"
        const val EXTRA_STARTED_BY_US = "started_by_us"
        const val EXTRA_ONLY_STOP_IF_STARTED_BY_US = "only_stop_if_started_by_us"
        const val EXTRA_USE_ROOT_STOP = "use_root_stop"
        const val EXTRA_DELAY_MS = "delay_ms"
        const val EXTRA_STOP_URI = "stop_uri"
        const val EXTRA_START_URI = "start_uri"

        private val lock = Any()
        private val foregroundPackages = mutableSetOf<String>()
        private var pendingRunnable: Runnable? = null
        private var pendingResult: PendingResult? = null
        private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

        private fun formatNow(): String {
            return SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        }

        private fun statusPrefs(context: Context) =
            context.applicationContext.getSharedPreferences(STATUS_PREFS_NAME, Context.MODE_PRIVATE)

        private fun readStartedByUs(context: Context): Boolean {
            return try {
                statusPrefs(context).getBoolean(KEY_STARTED_BY_US, false)
            } catch (_: Throwable) {
                false
            }
        }

        private fun writeStartedByUs(context: Context, value: Boolean) {
            try {
                statusPrefs(context).edit().putBoolean(KEY_STARTED_BY_US, value).apply()
            } catch (_: Throwable) {
            }
        }

        private fun recordLastStopEvent(context: Context, message: String) {
            try {
                statusPrefs(context)
                    .edit()
                    .putString(KEY_LAST_STOP_EVENT, message)
                    .apply()
            } catch (_: Throwable) {
            }
        }

        private fun executeStopAsync(
            appContext: Context,
            stopUri: String,
            startUri: String,
            useRoot: Boolean,
            pkg: String,
            toFinish: PendingResult?
        ) {
            Thread {
                try {
                    if (useRoot) {
                        // Pre-stop verification: abort if the top app is actually a scoped/foreground app
                        val topPkg = SurfboardController.getTopResumedPackageViaRoot()
                        val stillManaged = synchronized(lock) {
                            foregroundPackages.isNotEmpty() ||
                                (topPkg != null && (topPkg in foregroundPackages || topPkg in KillSwitchManager.getLsposedScope(appContext)))
                        }
                        if (stillManaged) {
                            synchronized(lock) {
                                writeStartedByUs(appContext, true)
                            }
                            recordLastStopEvent(
                                appContext,
                                "${formatNow()} 已取消关闭（顶层仍是受管应用: ${topPkg ?: "foreground"}）"
                            )
                            return@Thread
                        }

                        val (ok, detail) = SurfboardController.stopSurfboardViaRoot(stopUri)
                        if (ok) {
                            recordLastStopEvent(appContext, "${formatNow()} Root 关闭完成: $detail ($pkg)")
                        } else {
                            SurfboardController.stopSurfboard(appContext, stopUri)
                            recordLastStopEvent(appContext, "${formatNow()} Root 关闭失败: $detail ($pkg)")
                        }

                        // Post-stop recovery: if a scoped app entered foreground while stopping, immediately reopen VPN
                        val reopenedDuringStop = synchronized(lock) { foregroundPackages.isNotEmpty() }
                        if (reopenedDuringStop) {
                            synchronized(lock) {
                                writeStartedByUs(appContext, true)
                            }
                            SurfboardController.startSurfboardViaRoot(startUri)
                            recordLastStopEvent(appContext, "${formatNow()} 关闭瞬间检测到新前台，已自动重开 VPN")
                        }
                    } else {
                        val ok = SurfboardController.stopSurfboard(appContext, stopUri)
                        recordLastStopEvent(
                            appContext,
                            if (ok) "${formatNow()} 普通模式关闭 ($pkg)" else "${formatNow()} 普通模式关闭失败 ($pkg)"
                        )
                    }
                } catch (t: Throwable) {
                    recordLastStopEvent(appContext, "${formatNow()} 关闭异常: ${t.message} ($pkg)")
                } finally {
                    try {
                        toFinish?.finish()
                    } catch (_: Throwable) {
                    }
                }
            }.start()
        }

        private fun buildStopPendingIntent(
            context: Context,
            stopUri: String,
            startUri: String,
            useRoot: Boolean,
            pkg: String
        ): PendingIntent {
            val intent = Intent(context, StopControlReceiver::class.java).apply {
                action = ACTION_EXECUTE_STOP
                putExtra(EXTRA_STOP_URI, stopUri)
                putExtra(EXTRA_START_URI, startUri)
                putExtra(EXTRA_USE_ROOT_STOP, useRoot)
                putExtra(EXTRA_PACKAGE, pkg)
            }
            return PendingIntent.getBroadcast(
                context,
                ALARM_REQUEST_CODE,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun cancelPendingStopLocked(context: Context): Boolean {
            val hadRunnable = pendingRunnable != null
            pendingRunnable?.let {
                mainHandler.removeCallbacks(it)
                pendingRunnable = null
            }
            pendingResult?.let {
                pendingResult = null
                try {
                    it.finish()
                } catch (_: Throwable) {
                }
            }
            try {
                val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                val pi = buildStopPendingIntent(
                    context,
                    ModuleConfig.DEFAULT_STOP_URI,
                    ModuleConfig.DEFAULT_START_URI,
                    ModuleConfig.DEFAULT_USE_ROOT_STOP,
                    ""
                )
                alarmManager?.cancel(pi)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to cancel pending alarm: ${t.message}")
            }
            return hadRunnable
        }
    }

    private fun scheduleStopLocked(
        appContext: Context,
        pkg: String,
        stopUri: String,
        startUri: String,
        useRoot: Boolean,
        onlyStopIfStartedByUs: Boolean,
        isStartedByUs: Boolean,
        delayMs: Long,
        existingResult: PendingResult?
    ) {
        if (onlyStopIfStartedByUs && !isStartedByUs) {
            Log.i(TAG, "Background: $pkg skipped stop (not started by us)")
            recordLastStopEvent(appContext, "${formatNow()} 已跳过关闭（非本模块启动, $pkg）")
            try {
                existingResult?.finish()
            } catch (_: Throwable) {
            }
            return
        }

        cancelPendingStopLocked(appContext)
        recordLastStopEvent(appContext, "${formatNow()} 收到退出信号，${delayMs}ms 后关闭 ($pkg)")

        if (delayMs <= SHORT_DELAY_LIMIT_MS) {
            val result = existingResult ?: goAsync()
            pendingResult = result
            val runnable = Runnable {
                val shouldStop: Boolean
                val activeSnapshot: String
                val toFinish: PendingResult?
                synchronized(lock) {
                    pendingRunnable = null
                    toFinish = pendingResult
                    pendingResult = null
                    shouldStop = foregroundPackages.isEmpty()
                    activeSnapshot = foregroundPackages.joinToString(",")
                    if (shouldStop) {
                        writeStartedByUs(appContext, false)
                    }
                }
                if (shouldStop) {
                    executeStopAsync(appContext, stopUri, startUri, useRoot, pkg, toFinish)
                } else {
                    recordLastStopEvent(appContext, "${formatNow()} 已取消关闭（仍有前台: $activeSnapshot）")
                    try {
                        toFinish?.finish()
                    } catch (_: Throwable) {
                    }
                }
            }
            pendingRunnable = runnable
            mainHandler.postDelayed(runnable, delayMs)
            Log.i(TAG, "Scheduled short auto-stop in ${delayMs}ms for $pkg (root=$useRoot)")
        } else {
            try {
                val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                val pi = buildStopPendingIntent(appContext, stopUri, startUri, useRoot, pkg)
                val triggerAt = SystemClock.elapsedRealtime() + delayMs
                alarmManager?.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    triggerAt,
                    pi
                )
                Log.i(TAG, "Scheduled alarm auto-stop in ${delayMs}ms for $pkg (root=$useRoot)")
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to schedule alarm auto-stop: ${t.message}")
                recordLastStopEvent(appContext, "${formatNow()} 定时任务创建失败: ${t.message}")
            } finally {
                try {
                    existingResult?.finish()
                } catch (_: Throwable) {
                }
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val appContext = context.applicationContext

        when (action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                if (KillSwitchManager.isEnabled(appContext)) {
                    val result = goAsync()
                    Thread {
                        try {
                            KillSwitchManager.syncRules(appContext)
                        } finally {
                            try {
                                result.finish()
                            } catch (_: Throwable) {
                            }
                        }
                    }.start()
                }
            }

            ACTION_MARK_STARTED_BY_US -> {
                val pkg = intent.getStringExtra(EXTRA_PACKAGE) ?: "unknown"
                synchronized(lock) {
                    writeStartedByUs(appContext, true)
                }
                if (KillSwitchManager.addDiscoveredPackage(appContext, pkg) && KillSwitchManager.isEnabled(appContext)) {
                    val result = goAsync()
                    Thread {
                        try {
                            KillSwitchManager.syncRules(appContext)
                        } finally {
                            try {
                                result.finish()
                            } catch (_: Throwable) {
                            }
                        }
                    }.start()
                }
                Log.i(TAG, "Marked startedByUs=true from $pkg (no foreground added)")
            }

            ACTION_APP_FOREGROUND -> {
                val pkg = intent.getStringExtra(EXTRA_PACKAGE) ?: return
                val startedFlag = intent.getBooleanExtra(EXTRA_STARTED_BY_US, false)
                val cancelled: Boolean
                val persisted: Boolean
                synchronized(lock) {
                    foregroundPackages.add(pkg)
                    if (startedFlag) {
                        writeStartedByUs(appContext, true)
                    }
                    cancelled = cancelPendingStopLocked(appContext)
                    persisted = readStartedByUs(appContext)
                }
                if (cancelled) {
                    recordLastStopEvent(appContext, "${formatNow()} 已取消关闭（$pkg 进入前台）")
                }
                if (KillSwitchManager.addDiscoveredPackage(appContext, pkg) && KillSwitchManager.isEnabled(appContext)) {
                    val result = goAsync()
                    Thread {
                        try {
                            KillSwitchManager.syncRules(appContext)
                        } finally {
                            try {
                                result.finish()
                            } catch (_: Throwable) {
                            }
                        }
                    }.start()
                }
                Log.i(TAG, "Foreground: $pkg (cancelled=$cancelled, active=${foregroundPackages.size}, startedByUs=$persisted)")
            }

            ACTION_APP_BACKGROUND -> {
                val pkg = intent.getStringExtra(EXTRA_PACKAGE) ?: return
                val startedFlag = intent.getBooleanExtra(EXTRA_STARTED_BY_US, false)
                val onlyStopIfStartedByUs = intent.getBooleanExtra(
                    EXTRA_ONLY_STOP_IF_STARTED_BY_US,
                    ModuleConfig.DEFAULT_ONLY_STOP_IF_STARTED_BY_US
                )
                val useRoot = intent.getBooleanExtra(
                    EXTRA_USE_ROOT_STOP,
                    ModuleConfig.DEFAULT_USE_ROOT_STOP
                )
                val delayMs = intent.getLongExtra(
                    EXTRA_DELAY_MS,
                    ModuleConfig.DEFAULT_STOP_DELAY_SEC * 1000L
                ).coerceAtLeast(0L)
                val stopUri = intent.getStringExtra(EXTRA_STOP_URI)
                    ?.trim()
                    ?.ifEmpty { ModuleConfig.DEFAULT_STOP_URI }
                    ?: ModuleConfig.DEFAULT_STOP_URI
                val startUri = intent.getStringExtra(EXTRA_START_URI)
                    ?.trim()
                    ?.ifEmpty { ModuleConfig.DEFAULT_START_URI }
                    ?: ModuleConfig.DEFAULT_START_URI

                val needsStaleCheck = synchronized(lock) {
                    foregroundPackages.remove(pkg)
                    if (startedFlag) {
                        writeStartedByUs(appContext, true)
                    }
                    val isStartedByUs = startedFlag || readStartedByUs(appContext)
                    if (foregroundPackages.isNotEmpty()) {
                        if (useRoot) {
                            true
                        } else {
                            Log.i(TAG, "Background: $pkg ignored, still active=${foregroundPackages.size}")
                            false
                        }
                    } else {
                        scheduleStopLocked(
                            appContext = appContext,
                            pkg = pkg,
                            stopUri = stopUri,
                            startUri = startUri,
                            useRoot = useRoot,
                            onlyStopIfStartedByUs = onlyStopIfStartedByUs,
                            isStartedByUs = isStartedByUs,
                            delayMs = delayMs,
                            existingResult = null
                        )
                        false
                    }
                }

                if (needsStaleCheck) {
                    val result = goAsync()
                    Thread {
                        val topPkg = SurfboardController.getTopResumedPackageViaRoot()
                        var finishNow = false
                        synchronized(lock) {
                            if (topPkg != null) {
                                val removed = foregroundPackages.removeAll { it != topPkg }
                                if (removed) {
                                    Log.i(TAG, "Pruned stale foreground packages; topPkg=$topPkg, remaining=$foregroundPackages")
                                }
                            }
                            if (foregroundPackages.isEmpty()) {
                                val isStartedByUs = startedFlag || readStartedByUs(appContext)
                                scheduleStopLocked(
                                    appContext = appContext,
                                    pkg = pkg,
                                    stopUri = stopUri,
                                    startUri = startUri,
                                    useRoot = useRoot,
                                    onlyStopIfStartedByUs = onlyStopIfStartedByUs,
                                    isStartedByUs = isStartedByUs,
                                    delayMs = delayMs,
                                    existingResult = result
                                )
                            } else {
                                Log.i(TAG, "Background: $pkg ignored, active=$foregroundPackages (topPkg=$topPkg)")
                                finishNow = true
                            }
                        }
                        if (finishNow) {
                            try {
                                result.finish()
                            } catch (_: Throwable) {
                            }
                        }
                    }.start()
                }
            }

            ACTION_EXECUTE_STOP -> {
                val stopUri = intent.getStringExtra(EXTRA_STOP_URI)
                    ?.trim()
                    ?.ifEmpty { ModuleConfig.DEFAULT_STOP_URI }
                    ?: ModuleConfig.DEFAULT_STOP_URI
                val startUri = intent.getStringExtra(EXTRA_START_URI)
                    ?.trim()
                    ?.ifEmpty { ModuleConfig.DEFAULT_START_URI }
                    ?: ModuleConfig.DEFAULT_START_URI
                val useRoot = intent.getBooleanExtra(
                    EXTRA_USE_ROOT_STOP,
                    ModuleConfig.DEFAULT_USE_ROOT_STOP
                )
                val pkg = intent.getStringExtra(EXTRA_PACKAGE) ?: "unknown"
                val shouldStop = synchronized(lock) {
                    if (foregroundPackages.isEmpty()) {
                        writeStartedByUs(appContext, false)
                        true
                    } else {
                        false
                    }
                }
                if (shouldStop) {
                    val result = goAsync()
                    executeStopAsync(appContext, stopUri, startUri, useRoot, pkg, result)
                }
            }
        }
    }
}
