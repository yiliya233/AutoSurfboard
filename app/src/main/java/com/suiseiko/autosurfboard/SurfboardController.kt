package com.suiseiko.autosurfboard

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

object SurfboardController {
    private const val TAG = "AutoSurfboard"
    private const val MIN_START_INTERVAL_MS = 1500L

    private val lastStartCallElapsedMs = AtomicLong(0L)

    fun isVpnActive(context: Context): Boolean {
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? ConnectivityManager ?: return false

            val active = cm.activeNetwork
            if (active != null) {
                val caps = cm.getNetworkCapabilities(active)
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    return true
                }
            }

            @Suppress("DEPRECATION")
            val networks = cm.allNetworks
            for (network in networks) {
                val caps = cm.getNetworkCapabilities(network)
                if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    return true
                }
            }
            false
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to query VPN state: ${t.message}")
            false
        }
    }

    fun startSurfboard(
        context: Context,
        uriString: String,
        force: Boolean = false,
        logger: ((String) -> Unit)? = null
    ): Boolean {
        val now = SystemClock.elapsedRealtime()
        val prev = lastStartCallElapsedMs.get()
        if (!force && prev > 0L && now - prev < MIN_START_INTERVAL_MS) {
            return false
        }
        if (!force && !lastStartCallElapsedMs.compareAndSet(prev, now)) {
            return false
        }
        if (force) {
            lastStartCallElapsedMs.set(now)
        }
        return launchUri(context, uriString, "start", logger)
    }

    fun stopSurfboard(
        context: Context,
        uriString: String,
        logger: ((String) -> Unit)? = null
    ): Boolean {
        return launchUri(context, uriString, "stop", logger)
    }

    fun checkRootAccess(): Boolean {
        var process: Process? = null
        return try {
            process = ProcessBuilder("su", "-c", "id")
                .redirectErrorStream(true)
                .start()
            val finished = process.waitFor(3, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return false
            }
            val output = process.inputStream.bufferedReader().use { it.readText().trim() }
            val ok = process.exitValue() == 0 && output.contains("uid=0")
            Log.i(TAG, "Root check: ok=$ok, output=$output")
            ok
        } catch (t: Throwable) {
            Log.w(TAG, "Root check failed: ${t.message}")
            false
        } finally {
            try {
                process?.destroy()
            } catch (_: Throwable) {
            }
        }
    }

    fun startSurfboardViaRoot(
        uriString: String,
        logger: ((String) -> Unit)? = null
    ): Pair<Boolean, String> {
        return runAmStartViaRoot(uriString, "start", logger)
    }

    fun stopSurfboardViaRoot(
        uriString: String,
        logger: ((String) -> Unit)? = null
    ): Pair<Boolean, String> {
        return runAmStartViaRoot(uriString, "stop", logger)
    }

    private fun runAmStartViaRoot(
        uriString: String,
        actionLabel: String,
        logger: ((String) -> Unit)? = null
    ): Pair<Boolean, String> {
        val safeUri = uriString
            .replace("'", "")
            .replace("\r", "")
            .replace("\n", "")
            .trim()
        if (safeUri.isEmpty()) {
            return false to "URI 为空"
        }

        val cmd = "am start --user 0 -a android.intent.action.VIEW -d '$safeUri'"
        var process: Process? = null
        return try {
            process = ProcessBuilder("su", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val outputBuilder = StringBuilder()
            val readerThread = Thread {
                try {
                    process.inputStream.bufferedReader().use { reader ->
                        outputBuilder.append(reader.readText().trim())
                    }
                } catch (_: Throwable) {
                }
            }
            readerThread.start()
            val finished = process.waitFor(5, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                readerThread.join(500)
                val msg = "Root $actionLabel timed out (5s)"
                Log.e(TAG, msg)
                logger?.invoke(msg)
                return false to "执行超时 (5s)"
            }
            readerThread.join(500)
            val output = outputBuilder.toString().trim()
            val exitCode = process.exitValue()
            val ok = exitCode == 0 && !output.contains("Error:", ignoreCase = true)
            val detail = if (output.isNotEmpty()) output else "exit=$exitCode"
            val logMsg = "Root $actionLabel ($safeUri): ok=$ok, detail=$detail"
            Log.i(TAG, logMsg)
            logger?.invoke(logMsg)
            ok to detail
        } catch (t: Throwable) {
            val detail = "${t.javaClass.simpleName}: ${t.message}"
            Log.e(TAG, "Root $actionLabel exception: $detail")
            logger?.invoke("Root $actionLabel exception: $detail")
            false to detail
        } finally {
            try {
                process?.destroy()
            } catch (_: Throwable) {
            }
        }
    }

    fun getTopResumedPackageViaRoot(): String? {
        val cmd = """
            LINE=${'$'}(dumpsys activity activities | grep -m 1 'topResumedActivity=')
            if [ -z "${'$'}LINE" ]; then
                LINE=${'$'}(dumpsys activity activities | grep -m 1 'mResumedActivity:')
            fi
            echo "${'$'}LINE"
        """.trimIndent()
        var process: Process? = null
        return try {
            process = ProcessBuilder("su", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val outputBuilder = StringBuilder()
            val readerThread = Thread {
                try {
                    process.inputStream.bufferedReader().use { reader ->
                        outputBuilder.append(reader.readText().trim())
                    }
                } catch (_: Throwable) {
                }
            }
            readerThread.start()
            val finished = process.waitFor(3, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                readerThread.join(300)
                return null
            }
            readerThread.join(300)
            val output = outputBuilder.toString()
            val match = Regex("""([a-zA-Z0-9_]+(?:\.[a-zA-Z0-9_]+)+)/""").find(output)
            val pkg = match?.groupValues?.getOrNull(1)
            Log.i(TAG, "Top resumed package: $pkg")
            pkg
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to get top resumed package: ${t.message}")
            null
        } finally {
            try {
                process?.destroy()
            } catch (_: Throwable) {
            }
        }
    }

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        return try {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        } catch (_: Throwable) {
            false
        }
    }

    fun grantBackgroundPermissionsViaRoot(packageName: String): Pair<Boolean, String> {
        val safePkg = packageName.replace(Regex("[^a-zA-Z0-9._]"), "")
        if (safePkg.isEmpty()) return false to "包名为空"
        val cmd = """
            dumpsys deviceidle whitelist +$safePkg
            cmd appops set $safePkg RUN_IN_BACKGROUND allow 2>/dev/null || true
            cmd appops set $safePkg RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true
            cmd appops set $safePkg 10008 allow 2>/dev/null || true
        """.trimIndent()
        var process: Process? = null
        return try {
            process = ProcessBuilder("su", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val outputBuilder = StringBuilder()
            val readerThread = Thread {
                try {
                    process.inputStream.bufferedReader().use { reader ->
                        outputBuilder.append(reader.readText().trim())
                    }
                } catch (_: Throwable) {
                }
            }
            readerThread.start()
            val finished = process.waitFor(5, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                readerThread.join(300)
                return false to "执行超时 (5s)"
            }
            readerThread.join(300)
            val output = outputBuilder.toString().trim()
            val ok = process.exitValue() == 0
            Log.i(TAG, "Grant bg perms via root: ok=$ok, output=$output")
            ok to output
        } catch (t: Throwable) {
            false to "${t.javaClass.simpleName}: ${t.message}"
        } finally {
            try {
                process?.destroy()
            } catch (_: Throwable) {
            }
        }
    }

    fun requestIgnoreBatteryOptimization(context: Context): Boolean {
        val candidates = listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return true
            } catch (_: Throwable) {
            }
        }
        return false
    }

    fun openAutostartSettings(context: Context): Boolean {
        val candidates = listOf(
            Intent().apply {
                component = ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent().apply {
                component = ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.permissions.PermissionsEditorActivity"
                )
                putExtra("extra_pkgname", context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return true
            } catch (_: Throwable) {
            }
        }
        return false
    }

    private fun launchUri(
        context: Context,
        uriString: String,
        actionLabel: String,
        logger: ((String) -> Unit)?
    ): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uriString)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            context.startActivity(intent)
            val msg = "Triggered Surfboard $actionLabel: $uriString"
            Log.i(TAG, msg)
            logger?.invoke(msg)
            true
        } catch (t: Throwable) {
            val msg = "Failed to trigger Surfboard $actionLabel ($uriString): ${t.javaClass.simpleName}: ${t.message}"
            Log.e(TAG, msg)
            logger?.invoke(msg)
            false
        }
    }
}
