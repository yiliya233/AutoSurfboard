package com.suiseiko.autosurfboard

import de.robv.android.xposed.XSharedPreferences

object ModuleConfig {
    const val MODULE_PACKAGE = "com.suiseiko.autosurfboard"
    const val PREFS_NAME = "config"
    const val SURFBOARD_PACKAGE = "com.getsurfboard"

    const val KEY_ENABLED = "enabled"
    const val KEY_AUTO_START = "auto_start"
    const val KEY_AUTO_STOP = "auto_stop"
    const val KEY_STOP_DELAY_SEC = "stop_delay_sec"
    const val KEY_ONLY_STOP_IF_STARTED_BY_US = "only_stop_if_started_by_us"
    const val KEY_USE_ROOT_STOP = "use_root_stop"
    const val KEY_WAIT_VPN_READY = "wait_vpn_ready"
    const val KEY_WAIT_TIMEOUT_MS = "wait_timeout_ms"
    const val KEY_STRICT_BLOCK_ON_TIMEOUT = "strict_block_on_timeout"
    const val KEY_START_URI = "start_uri"
    const val KEY_STOP_URI = "stop_uri"

    const val DEFAULT_ENABLED = true
    const val DEFAULT_AUTO_START = true
    const val DEFAULT_AUTO_STOP = true
    const val DEFAULT_STOP_DELAY_SEC = 5
    const val DEFAULT_ONLY_STOP_IF_STARTED_BY_US = true
    const val DEFAULT_USE_ROOT_STOP = true
    const val DEFAULT_WAIT_VPN_READY = true
    const val DEFAULT_WAIT_TIMEOUT_MS = 5000
    const val DEFAULT_STRICT_BLOCK_ON_TIMEOUT = true
    const val DEFAULT_START_URI = "surfboard:///start"
    const val DEFAULT_STOP_URI = "surfboard:///stop"

    @Volatile
    private var prefsInstance: XSharedPreferences? = null

    data class ConfigSnapshot(
        val enabled: Boolean = DEFAULT_ENABLED,
        val autoStart: Boolean = DEFAULT_AUTO_START,
        val autoStop: Boolean = DEFAULT_AUTO_STOP,
        val stopDelaySec: Int = DEFAULT_STOP_DELAY_SEC,
        val onlyStopIfStartedByUs: Boolean = DEFAULT_ONLY_STOP_IF_STARTED_BY_US,
        val useRootStop: Boolean = DEFAULT_USE_ROOT_STOP,
        val waitVpnReady: Boolean = DEFAULT_WAIT_VPN_READY,
        val waitTimeoutMs: Int = DEFAULT_WAIT_TIMEOUT_MS,
        val strictBlockOnTimeout: Boolean = DEFAULT_STRICT_BLOCK_ON_TIMEOUT,
        val startUri: String = DEFAULT_START_URI,
        val stopUri: String = DEFAULT_STOP_URI
    )

    private fun getXSharedPreferences(): XSharedPreferences? {
        val current = prefsInstance
        if (current != null) return current
        return try {
            val created = XSharedPreferences(MODULE_PACKAGE, PREFS_NAME)
            created.makeWorldReadable()
            prefsInstance = created
            created
        } catch (_: Throwable) {
            null
        }
    }

    fun loadFromXposed(): ConfigSnapshot {
        val prefs = getXSharedPreferences() ?: return ConfigSnapshot()
        return try {
            prefs.reload()
            ConfigSnapshot(
                enabled = prefs.getBoolean(KEY_ENABLED, DEFAULT_ENABLED),
                autoStart = prefs.getBoolean(KEY_AUTO_START, DEFAULT_AUTO_START),
                autoStop = prefs.getBoolean(KEY_AUTO_STOP, DEFAULT_AUTO_STOP),
                stopDelaySec = prefs.getInt(KEY_STOP_DELAY_SEC, DEFAULT_STOP_DELAY_SEC).coerceIn(0, 300),
                onlyStopIfStartedByUs = prefs.getBoolean(
                    KEY_ONLY_STOP_IF_STARTED_BY_US,
                    DEFAULT_ONLY_STOP_IF_STARTED_BY_US
                ),
                useRootStop = prefs.getBoolean(KEY_USE_ROOT_STOP, DEFAULT_USE_ROOT_STOP),
                waitVpnReady = prefs.getBoolean(KEY_WAIT_VPN_READY, DEFAULT_WAIT_VPN_READY),
                waitTimeoutMs = prefs.getInt(KEY_WAIT_TIMEOUT_MS, DEFAULT_WAIT_TIMEOUT_MS).coerceIn(500, 30000),
                strictBlockOnTimeout = prefs.getBoolean(
                    KEY_STRICT_BLOCK_ON_TIMEOUT,
                    DEFAULT_STRICT_BLOCK_ON_TIMEOUT
                ),
                startUri = prefs.getString(KEY_START_URI, DEFAULT_START_URI)
                    ?.trim()
                    ?.ifEmpty { DEFAULT_START_URI }
                    ?: DEFAULT_START_URI,
                stopUri = prefs.getString(KEY_STOP_URI, DEFAULT_STOP_URI)
                    ?.trim()
                    ?.ifEmpty { DEFAULT_STOP_URI }
                    ?: DEFAULT_STOP_URI
            )
        } catch (_: Throwable) {
            ConfigSnapshot()
        }
    }
}
