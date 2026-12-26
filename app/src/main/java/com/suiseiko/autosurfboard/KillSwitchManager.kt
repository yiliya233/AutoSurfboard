package com.suiseiko.autosurfboard

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Process as AndroidProcess
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

object KillSwitchManager {
    private const val TAG = "AutoSurfboard"
    private const val PREFS_NAME = "killswitch_prefs"
    private const val KEY_KS_ENABLED = "ks_enabled"
    private const val KEY_KS_PACKAGES = "ks_packages" // legacy migration
    private const val KEY_KS_LSP_SCOPE = "ks_lsp_scope"
    private const val KEY_KS_EXCLUDED = "ks_excluded"
    private const val KEY_KS_EXTRA = "ks_extra"
    private const val KEY_KS_STATUS = "ks_last_status"
    private const val KEY_KS_SCOPE_DEBUG = "ks_scope_debug"
    private const val CHAIN_NAME = "AUTOSURF_KS"
    private const val LSPD_DB_PATH = "/data/adb/lspd/config/modules_config.db"

    private val FORBIDDEN_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        ModuleConfig.MODULE_PACKAGE,
        ModuleConfig.SURFBOARD_PACKAGE
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun migrateLegacyIfNeeded(context: Context) {
        val sp = prefs(context)
        if (sp.contains(KEY_KS_PACKAGES)) {
            val legacy = sp.getStringSet(KEY_KS_PACKAGES, emptySet())
                ?.filter { it.isNotBlank() && it !in FORBIDDEN_PACKAGES }
                ?.toSet()
                ?: emptySet()
            val extra = sp.getStringSet(KEY_KS_EXTRA, emptySet())?.toMutableSet() ?: mutableSetOf()
            extra.addAll(legacy)
            sp.edit()
                .putStringSet(KEY_KS_EXTRA, extra)
                .remove(KEY_KS_PACKAGES)
                .apply()
        }
    }

    fun isEnabled(context: Context): Boolean {
        return try {
            prefs(context).getBoolean(KEY_KS_ENABLED, false)
        } catch (_: Throwable) {
            false
        }
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_KS_ENABLED, enabled).apply()
    }

    fun getLsposedScope(context: Context): Set<String> {
        return try {
            prefs(context).getStringSet(KEY_KS_LSP_SCOPE, emptySet())
                ?.filter { it.isNotBlank() && it !in FORBIDDEN_PACKAGES }
                ?.toSet()
                ?: emptySet()
        } catch (_: Throwable) {
            emptySet()
        }
    }

    fun getExcludedPackages(context: Context): Set<String> {
        return try {
            prefs(context).getStringSet(KEY_KS_EXCLUDED, emptySet())
                ?.filter { it.isNotBlank() && it !in FORBIDDEN_PACKAGES }
                ?.toSet()
                ?: emptySet()
        } catch (_: Throwable) {
            emptySet()
        }
    }

    private fun getExtraPackages(context: Context): Set<String> {
        migrateLegacyIfNeeded(context)
        return try {
            prefs(context).getStringSet(KEY_KS_EXTRA, emptySet())
                ?.filter { it.isNotBlank() && it !in FORBIDDEN_PACKAGES }
                ?.toSet()
                ?: emptySet()
        } catch (_: Throwable) {
            emptySet()
        }
    }

    fun getProtectedPackages(context: Context): Set<String> {
        val lspScope = getLsposedScope(context)
        val extra = getExtraPackages(context)
        val excluded = getExcludedPackages(context)
        return ((lspScope + extra) - excluded) - FORBIDDEN_PACKAGES
    }

    fun updateUserSelection(context: Context, selectedPackages: Set<String>) {
        val cleanedSelected = selectedPackages
            .filter { it.isNotBlank() && it !in FORBIDDEN_PACKAGES }
            .toSet()
        val lspScope = getLsposedScope(context)
        val excluded = lspScope - cleanedSelected
        val extra = cleanedSelected - lspScope
        prefs(context).edit()
            .putStringSet(KEY_KS_EXCLUDED, excluded)
            .putStringSet(KEY_KS_EXTRA, extra)
            .remove(KEY_KS_PACKAGES)
            .apply()
    }

    /**
     * Reads LSPosed's modules_config.db via Root and returns the set of packages
     * checked for this module, or null if the DB cannot be read.
     */
    fun readLsposedScopeViaRoot(context: Context): Set<String>? {
        val appCtx = context.applicationContext
        val tmpDb = File(appCtx.cacheDir, "lspd_scope_tmp.db")
        val tmpWal = File(appCtx.cacheDir, "lspd_scope_tmp.db-wal")
        val tmpShm = File(appCtx.cacheDir, "lspd_scope_tmp.db-shm")
        val myUid = AndroidProcess.myUid()

        val copyScript = """
            if [ ! -f '$LSPD_DB_PATH' ]; then
                echo "NO_DB"
                exit 2
            fi
            cp -f '$LSPD_DB_PATH' '${tmpDb.absolutePath}' || exit 3
            [ -f '${LSPD_DB_PATH}-wal' ] && cp -f '${LSPD_DB_PATH}-wal' '${tmpWal.absolutePath}' || rm -f '${tmpWal.absolutePath}'
            [ -f '${LSPD_DB_PATH}-shm' ] && cp -f '${LSPD_DB_PATH}-shm' '${tmpShm.absolutePath}' || rm -f '${tmpShm.absolutePath}'
            chown $myUid:$myUid '${tmpDb.absolutePath}' '${tmpWal.absolutePath}' '${tmpShm.absolutePath}' 2>/dev/null || chmod 644 '${tmpDb.absolutePath}' '${tmpWal.absolutePath}' '${tmpShm.absolutePath}' 2>/dev/null || true
            chmod 644 '${tmpDb.absolutePath}' 2>/dev/null || true
            [ -f '${tmpWal.absolutePath}' ] && chmod 644 '${tmpWal.absolutePath}' 2>/dev/null || true
            [ -f '${tmpShm.absolutePath}' ] && chmod 644 '${tmpShm.absolutePath}' 2>/dev/null || true
            echo "COPIED"
        """.trimIndent()

        var db: SQLiteDatabase? = null
        return try {
            val (ok, output) = runRootScript(copyScript)
            if (!ok || !output.contains("COPIED") || !tmpDb.exists()) {
                Log.w(TAG, "Failed to copy LSPosed DB: ok=$ok, output=$output")
                return null
            }

            db = SQLiteDatabase.openDatabase(
                tmpDb.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )

            // Inspect tables dynamically (LSPosed 1.x uses mid join; LSPosed 2.x stores module_pkg_name directly)
            val tables = mutableListOf<String>()
            db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                while (c.moveToNext()) {
                    c.getString(0)?.let { tables.add(it) }
                }
            }
            val scopeTable = tables.firstOrNull { it.equals("scope", ignoreCase = true) }
                ?: tables.firstOrNull { it.equals("scopes", ignoreCase = true) }
            if (scopeTable == null) {
                setScopeDebug(appCtx, "未找到 scope 表 (tables=${tables.joinToString(",")})")
                return null
            }

            val cols = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info($scopeTable)", null).use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    val col = if (nameIdx >= 0) c.getString(nameIdx) else c.getString(1)
                    if (!col.isNullOrBlank()) cols.add(col.lowercase())
                }
            }

            val modCol = when {
                "module_pkg_name" in cols -> "module_pkg_name"
                else -> cols.firstOrNull { it.contains("module") && it.contains("pkg") }
            }
            val appCol = when {
                "app_pkg_name" in cols -> "app_pkg_name"
                "pkg_name" in cols -> "pkg_name"
                else -> cols.firstOrNull { it.contains("app") && it.contains("pkg") }
            }

            val result = mutableSetOf<String>()
            val queryMode: String
            if (modCol != null && appCol != null) {
                // LSPosed 2.x schema: scope table has module_pkg_name directly
                queryMode = "direct($scopeTable:$modCol->$appCol)"
                val sql = "SELECT DISTINCT $appCol FROM $scopeTable WHERE $modCol = ?"
                db.rawQuery(sql, arrayOf(ModuleConfig.MODULE_PACKAGE)).use { cursor ->
                    while (cursor.moveToNext()) {
                        val pkg = cursor.getString(0)?.trim()
                        if (!pkg.isNullOrEmpty() && pkg !in FORBIDDEN_PACKAGES) {
                            result.add(pkg)
                        }
                    }
                }
            } else if ("mid" in cols && appCol != null && tables.any { it.equals("modules", ignoreCase = true) }) {
                // LSPosed 1.x schema: scope.mid joins modules.mid
                val modTable = tables.first { it.equals("modules", ignoreCase = true) }
                queryMode = "join($scopeTable.mid=$modTable.mid)"
                val sql = """
                    SELECT DISTINCT s.$appCol
                    FROM $scopeTable s
                    JOIN $modTable m ON s.mid = m.mid
                    WHERE m.module_pkg_name = ?
                """.trimIndent()
                db.rawQuery(sql, arrayOf(ModuleConfig.MODULE_PACKAGE)).use { cursor ->
                    while (cursor.moveToNext()) {
                        val pkg = cursor.getString(0)?.trim()
                        if (!pkg.isNullOrEmpty() && pkg !in FORBIDDEN_PACKAGES) {
                            result.add(pkg)
                        }
                    }
                }
            } else {
                setScopeDebug(appCtx, "表结构不匹配 ($scopeTable cols=${cols.joinToString(",")})")
                return null
            }

            setScopeDebug(appCtx, "已同步 LSPosed 作用域 (${result.size} 个)")
            Log.i(TAG, "Read LSPosed scope via $queryMode (${result.size}): $result")
            result
        } catch (t: Throwable) {
            val msg = "读取失败: ${t.javaClass.simpleName}: ${t.message}"
            setScopeDebug(appCtx, msg)
            Log.w(TAG, "Failed to read LSPosed scope DB: $msg")
            null
        } finally {
            try {
                db?.close()
            } catch (_: Throwable) {
            }
            try {
                if (tmpDb.exists()) tmpDb.delete()
                if (tmpWal.exists()) tmpWal.delete()
                if (tmpShm.exists()) tmpShm.delete()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Refreshes the cached LSPosed scope from Root DB.
     * Falls back to cached scope if DB cannot be read.
     */
    fun refreshLsposedScope(context: Context): Set<String> {
        migrateLegacyIfNeeded(context)
        val fresh = readLsposedScopeViaRoot(context)
        return if (fresh != null) {
            prefs(context).edit().putStringSet(KEY_KS_LSP_SCOPE, fresh).apply()
            fresh
        } else {
            getLsposedScope(context)
        }
    }

    /**
     * Records a package reported by HookEntry.
     * Returns true if this package was newly added and is not excluded by the user.
     */
    fun addDiscoveredPackage(context: Context, pkg: String): Boolean {
        if (pkg.isBlank() || pkg in FORBIDDEN_PACKAGES) return false
        val lspScope = getLsposedScope(context).toMutableSet()
        if (!lspScope.add(pkg)) return false
        prefs(context).edit().putStringSet(KEY_KS_LSP_SCOPE, lspScope).apply()
        return pkg !in getExcludedPackages(context)
    }

    fun getScopeDebug(context: Context): String {
        return try {
            prefs(context).getString(KEY_KS_SCOPE_DEBUG, "") ?: ""
        } catch (_: Throwable) {
            ""
        }
    }

    private fun setScopeDebug(context: Context, msg: String) {
        try {
            prefs(context).edit().putString(KEY_KS_SCOPE_DEBUG, msg).apply()
        } catch (_: Throwable) {
        }
    }

    fun getLastStatus(context: Context): String {
        return try {
            prefs(context).getString(KEY_KS_STATUS, "未启用（关闭后不会拦截直连）") ?: "未启用"
        } catch (_: Throwable) {
            "未启用"
        }
    }

    private fun setLastStatus(context: Context, status: String) {
        try {
            prefs(context).edit().putString(KEY_KS_STATUS, status).apply()
        } catch (_: Throwable) {
        }
    }

    private fun buildCleanupScript(): String {
        return """
            for TOOL in iptables ip6tables; do
                if command -v ${'$'}TOOL >/dev/null 2>&1; then
                    while ${'$'}TOOL -w 2 -D OUTPUT -j $CHAIN_NAME 2>/dev/null; do :; done
                    ${'$'}TOOL -w 2 -F $CHAIN_NAME 2>/dev/null || true
                    ${'$'}TOOL -w 2 -X $CHAIN_NAME 2>/dev/null || true
                fi
            done
            true
        """.trimIndent()
    }

    private fun buildApplyScript(uids: List<Int>): String {
        val sb = StringBuilder()
        sb.appendLine("iptables -w 2 -N $CHAIN_NAME 2>/dev/null || true")
        sb.appendLine("iptables -w 2 -F $CHAIN_NAME")
        sb.appendLine("iptables -w 2 -C OUTPUT -j $CHAIN_NAME 2>/dev/null || iptables -w 2 -I OUTPUT 1 -j $CHAIN_NAME")
        sb.appendLine("iptables -w 2 -A $CHAIN_NAME -o lo -j RETURN")
        sb.appendLine("iptables -w 2 -A $CHAIN_NAME -o tun+ -j RETURN")
        for (uid in uids) {
            sb.appendLine("iptables -w 2 -A $CHAIN_NAME -m owner --uid-owner $uid -j REJECT --reject-with icmp-port-unreachable")
        }

        sb.appendLine("V6_OK=0")
        sb.appendLine("if command -v ip6tables >/dev/null 2>&1; then")
        sb.appendLine("  if ip6tables -w 2 -N $CHAIN_NAME 2>/dev/null || ip6tables -w 2 -L $CHAIN_NAME >/dev/null 2>&1; then")
        sb.appendLine("    ip6tables -w 2 -F $CHAIN_NAME 2>/dev/null || true")
        sb.appendLine("    ip6tables -w 2 -C OUTPUT -j $CHAIN_NAME 2>/dev/null || ip6tables -w 2 -I OUTPUT 1 -j $CHAIN_NAME 2>/dev/null || true")
        sb.appendLine("    ip6tables -w 2 -A $CHAIN_NAME -o lo -j RETURN 2>/dev/null || true")
        sb.appendLine("    ip6tables -w 2 -A $CHAIN_NAME -o tun+ -j RETURN 2>/dev/null || true")
        for (uid in uids) {
            sb.appendLine("    ip6tables -w 2 -A $CHAIN_NAME -m owner --uid-owner $uid -j REJECT --reject-with icmp6-port-unreachable 2>/dev/null || true")
        }
        sb.appendLine("    V6_OK=1")
        sb.appendLine("  fi")
        sb.appendLine("fi")
        sb.appendLine("echo \"OK:V6=${'$'}V6_OK\"")
        return sb.toString()
    }

    private fun runRootScript(script: String): Pair<Boolean, String> {
        var process: Process? = null
        return try {
            process = ProcessBuilder("su", "-c", script)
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
            val finished = process.waitFor(6, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                readerThread.join(500)
                return false to "执行超时 (6s)"
            }
            readerThread.join(500)
            val output = outputBuilder.toString().trim()
            val ok = process.exitValue() == 0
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

    fun syncRules(context: Context, refreshScopeFirst: Boolean = true): Pair<Boolean, String> {
        val appCtx = context.applicationContext
        if (refreshScopeFirst) {
            refreshLsposedScope(appCtx)
        }
        val enabled = isEnabled(appCtx)
        val packages = getProtectedPackages(appCtx)

        if (!enabled || packages.isEmpty()) {
            val (ok, detail) = runRootScript(buildCleanupScript())
            val status = when {
                !ok -> "清理规则失败：$detail"
                !enabled -> "未启用（已清理内核规则）"
                else -> "已开启但无受保护应用（已清理规则）"
            }
            setLastStatus(appCtx, status)
            Log.i(TAG, "KillSwitch cleanup: ok=$ok, status=$status")
            return ok to status
        }

        val pm = appCtx.packageManager
        val uids = packages.mapNotNull { pkg ->
            try {
                val info = pm.getApplicationInfo(pkg, 0)
                if (info.uid >= 10000) info.uid else null
            } catch (_: Throwable) {
                null
            }
        }.distinct().sorted()

        if (uids.isEmpty()) {
            runRootScript(buildCleanupScript())
            val status = "未找到有效的应用 UID（已清理规则）"
            setLastStatus(appCtx, status)
            return false to status
        }

        val (ok, output) = runRootScript(buildApplyScript(uids))
        val status = if (ok) {
            val hasV6 = output.contains("OK:V6=1")
            if (hasV6) {
                "已锁定 ${uids.size} 个应用 (IPv4+IPv6，仅放行 tun+)"
            } else {
                "已锁定 ${uids.size} 个应用 (IPv4，仅放行 tun+)"
            }
        } else {
            "应用规则失败：${output.ifEmpty { "请检查 Root 权限" }}"
        }
        setLastStatus(appCtx, status)
        Log.i(TAG, "KillSwitch sync: ok=$ok, uids=$uids, status=$status")
        return ok to status
    }
}
