package com.suiseiko.autosurfboard

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

object VpnGate {
    private const val POLL_INTERVAL_MS = 50L
    private const val ROUTE_SETTLE_MS = 150L
    private const val TRIGGER_COOLDOWN_MS = 3000L

    private val appContextRef = AtomicReference<Context?>(null)
    val startedByUs = AtomicBoolean(false)
    val lastStartTriggerElapsedMs = AtomicLong(0L)

    fun setAppContext(context: Context) {
        appContextRef.compareAndSet(null, context.applicationContext)
    }

    fun getAppContext(): Context? = appContextRef.get()

    fun markTriggeredByUs() {
        startedByUs.set(true)
        lastStartTriggerElapsedMs.set(SystemClock.elapsedRealtime())
    }

    fun isLoopbackTarget(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val normalized = host.trim().lowercase().removePrefix("[").removeSuffix("]")
        return normalized == "localhost" ||
            normalized == "127.0.0.1" ||
            normalized == "::1" ||
            normalized == "::" ||
            normalized == "0:0:0:0:0:0:0:1" ||
            normalized == "0.0.0.0" ||
            normalized.startsWith("127.")
    }

    @Throws(IOException::class)
    fun ensureVpnReadyOrWait(
        config: ModuleConfig.ConfigSnapshot,
        targetDesc: String,
        logger: ((String) -> Unit)? = null
    ) {
        if (!config.enabled || !config.waitVpnReady) return
        if (Looper.myLooper() == Looper.getMainLooper()) return
        if (isLoopbackTarget(targetDesc)) return

        val ctx = appContextRef.get() ?: return
        if (SurfboardController.isVpnActive(ctx)) return

        val now = SystemClock.elapsedRealtime()
        val lastTrigger = lastStartTriggerElapsedMs.get()
        if (config.autoStart && (lastTrigger == 0L || now - lastTrigger >= TRIGGER_COOLDOWN_MS)) {
            val launched = SurfboardController.startSurfboard(ctx, config.startUri, logger = logger)
            if (launched) {
                markTriggeredByUs()
            }
        }

        val deadline = SystemClock.elapsedRealtime() + config.waitTimeoutMs.toLong()
        while (SystemClock.elapsedRealtime() < deadline) {
            if (SurfboardController.isVpnActive(ctx)) {
                try {
                    Thread.sleep(ROUTE_SETTLE_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                return
            }
            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }

        if (SurfboardController.isVpnActive(ctx)) {
            try {
                Thread.sleep(ROUTE_SETTLE_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            return
        }

        if (config.strictBlockOnTimeout) {
            val msg = "AutoSurfboard: VPN 未在 ${config.waitTimeoutMs}ms 内就绪，已拦截请求以防地区泄露 ($targetDesc)"
            logger?.invoke(msg)
            throw IOException(msg)
        }
    }
}
