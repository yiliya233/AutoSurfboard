package com.suiseiko.autosurfboard

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class HookEntry : IXposedHookLoadPackage {

    companion object {
        private val SKIP_PACKAGES = setOf(
            "android",
            "com.android.systemui",
            ModuleConfig.SURFBOARD_PACKAGE
        )

        private val appInitialized = AtomicBoolean(false)
        private val networkHooksInstalled = AtomicBoolean(false)
        private val startedCount = AtomicInteger(0)

        private fun log(message: String) {
            XposedBridge.log("[AutoSurfboard] $message")
        }

        private fun isProcessForeground(): Boolean {
            return try {
                val info = ActivityManager.RunningAppProcessInfo()
                ActivityManager.getMyMemoryState(info)
                info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            } catch (_: Throwable) {
                true
            }
        }

        private fun sendControlBroadcast(
            context: Context,
            action: String,
            pkg: String,
            extras: Intent.() -> Unit = {}
        ) {
            try {
                val intent = Intent(action).apply {
                    component = ComponentName(
                        ModuleConfig.MODULE_PACKAGE,
                        "${ModuleConfig.MODULE_PACKAGE}.StopControlReceiver"
                    )
                    addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                    putExtra(StopControlReceiver.EXTRA_PACKAGE, pkg)
                    extras()
                }
                context.sendBroadcast(intent)
            } catch (t: Throwable) {
                log("[$pkg] Failed to send control broadcast $action: ${t.message}")
            }
        }
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val pkg = lpparam.packageName
        if (pkg == ModuleConfig.MODULE_PACKAGE) {
            try {
                XposedHelpers.findAndHookMethod(
                    ModuleStatus::class.java.name,
                    lpparam.classLoader,
                    "isModuleActive",
                    XC_MethodReplacement.returnConstant(true)
                )
            } catch (t: Throwable) {
                log("Failed to hook ModuleStatus: ${t.message}")
            }
            return
        }

        if (pkg in SKIP_PACKAGES) return
        if (!lpparam.isFirstApplication) return

        log("Loaded in target package: $pkg")
        hookApplicationOnCreate(pkg)
        hookNetworkGate(pkg)
    }

    private fun hookApplicationOnCreate(pkg: String) {
        try {
            XposedHelpers.findAndHookMethod(
                Application::class.java,
                "onCreate",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val app = param.thisObject as? Application ?: return
                        if (!appInitialized.compareAndSet(false, true)) return

                        VpnGate.setAppContext(app)
                        val config = ModuleConfig.loadFromXposed()
                        val inForeground = isProcessForeground()
                        if (config.enabled && config.autoStart && inForeground && !SurfboardController.isVpnActive(app)) {
                            val launched = SurfboardController.startSurfboard(
                                context = app,
                                uriString = config.startUri,
                                logger = { log("[$pkg] $it") }
                            )
                            if (launched) {
                                VpnGate.markTriggeredByUs()
                                sendControlBroadcast(app, StopControlReceiver.ACTION_MARK_STARTED_BY_US, pkg) {
                                    putExtra(StopControlReceiver.EXTRA_STARTED_BY_US, true)
                                }
                                log("[$pkg] Started Surfboard in onCreate, sent MARK_STARTED_BY_US")
                            }
                        } else if (!inForeground) {
                            log("[$pkg] Background process startup in onCreate, skipped auto-start")
                        }

                        registerLifecycleCallbacks(app, pkg)
                    }
                }
            )
        } catch (t: Throwable) {
            log("[$pkg] Failed to hook Application.onCreate: ${t.message}")
        }
    }

    private fun registerLifecycleCallbacks(app: Application, pkg: String) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                VpnGate.setAppContext(activity)
            }

            override fun onActivityStarted(activity: Activity) {
                val count = startedCount.incrementAndGet()
                val config = ModuleConfig.loadFromXposed()
                if (count == 1) {
                    if (config.enabled && config.autoStart && !SurfboardController.isVpnActive(activity)) {
                        val launched = SurfboardController.startSurfboard(
                            context = activity,
                            uriString = config.startUri,
                            logger = { log("[$pkg] $it") }
                        )
                        if (launched) {
                            VpnGate.markTriggeredByUs()
                        }
                    }
                    sendControlBroadcast(activity.applicationContext, StopControlReceiver.ACTION_APP_FOREGROUND, pkg) {
                        putExtra(StopControlReceiver.EXTRA_STARTED_BY_US, VpnGate.startedByUs.get())
                    }
                    log("[$pkg] Activity foreground, sent FOREGROUND broadcast (startedByUs=${VpnGate.startedByUs.get()})")
                }
            }

            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}

            override fun onActivityStopped(activity: Activity) {
                val remaining = startedCount.decrementAndGet().coerceAtLeast(0)
                if (startedCount.get() < 0) {
                    startedCount.set(0)
                }
                if (remaining != 0) return

                val config = ModuleConfig.loadFromXposed()
                if (!config.enabled || !config.autoStop) return

                val configuredDelayMs = config.stopDelaySec.toLong() * 1000L
                val lastStart = VpnGate.lastStartTriggerElapsedMs.get()
                val elapsedSinceStart = SystemClock.elapsedRealtime() - lastStart
                val effectiveDelayMs = if (lastStart > 0L && elapsedSinceStart < 2500L) {
                    maxOf(configuredDelayMs, 3000L)
                } else {
                    configuredDelayMs
                }

                sendControlBroadcast(activity.applicationContext, StopControlReceiver.ACTION_APP_BACKGROUND, pkg) {
                    putExtra(StopControlReceiver.EXTRA_DELAY_MS, effectiveDelayMs)
                    putExtra(StopControlReceiver.EXTRA_STOP_URI, config.stopUri)
                    putExtra(StopControlReceiver.EXTRA_START_URI, config.startUri)
                    putExtra(StopControlReceiver.EXTRA_ONLY_STOP_IF_STARTED_BY_US, config.onlyStopIfStartedByUs)
                    putExtra(StopControlReceiver.EXTRA_USE_ROOT_STOP, config.useRootStop)
                    putExtra(StopControlReceiver.EXTRA_STARTED_BY_US, VpnGate.startedByUs.get())
                }
                log("[$pkg] Activity background, sent BACKGROUND broadcast (delayMs=$effectiveDelayMs, startedByUs=${VpnGate.startedByUs.get()}, useRoot=${config.useRootStop})")
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    private fun hookNetworkGate(pkg: String) {
        if (!networkHooksInstalled.compareAndSet(false, true)) return

        try {
            XposedHelpers.findAndHookMethod(
                InetAddress::class.java,
                "getAllByName",
                String::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val host = param.args.getOrNull(0) as? String ?: return
                        if (VpnGate.isLoopbackTarget(host)) return

                        val config = ModuleConfig.loadFromXposed()
                        try {
                            VpnGate.ensureVpnReadyOrWait(config, host) { log("[$pkg] $it") }
                        } catch (e: IOException) {
                            param.throwable = e
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            log("[$pkg] Failed to hook InetAddress.getAllByName: ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                Socket::class.java,
                "connect",
                SocketAddress::class.java,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val endpoint = param.args.getOrNull(0) as? InetSocketAddress ?: return
                        val host = endpoint.hostString ?: endpoint.address?.hostAddress ?: return
                        if (VpnGate.isLoopbackTarget(host)) return

                        val config = ModuleConfig.loadFromXposed()
                        try {
                            VpnGate.ensureVpnReadyOrWait(config, "$host:${endpoint.port}") {
                                log("[$pkg] $it")
                            }
                        } catch (e: IOException) {
                            param.throwable = e
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            log("[$pkg] Failed to hook Socket.connect: ${t.message}")
        }
    }
}
