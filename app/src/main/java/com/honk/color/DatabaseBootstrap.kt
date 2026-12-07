package com.honk.color

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Repairs the missing first-run boxctl profile without touching an existing row.
 * SQLite runs against an app-owned copy; the root DB is replaced only after commit.
 */
object DatabaseBootstrap {
    fun ensure(context: Context, home: String, bin: String): RootResult {
        val staged = File(context.cacheDir, "honk-box-bootstrap.db")
        val uid = context.applicationInfo.uid
        val stage = staged.absolutePath
        staged.parentFile?.mkdirs()
        if (!staged.exists()) staged.createNewFile()
        val stagedWal = File(stage + "-wal")
        val stagedShm = File(stage + "-shm")
        if (!stagedWal.exists()) stagedWal.createNewFile()
        if (!stagedShm.exists()) stagedShm.createNewFile()
        val prepare = """
            set -eu
            '$bin/boxctl' --home '$home' --core honk --bin-path '$bin/honk' --config '$home/config.dae' status >/dev/null 2>&1 || :
            test -s '$home/box.db' || { echo 'boxctl 未能创建 box.db'; exit 1; }
            cp '$home/box.db' '${stage}'
            if [ -f '$home/box.db-wal' ]; then cp '$home/box.db-wal' '${stage}-wal'; else rm -f '${stage}-wal'; fi
            if [ -f '$home/box.db-shm' ]; then cp '$home/box.db-shm' '${stage}-shm'; else rm -f '${stage}-shm'; fi
            chown $uid:$uid '${stage}'
            [ ! -f '${stage}-wal' ] || chown $uid:$uid '${stage}-wal'
            [ ! -f '${stage}-shm' ] || chown $uid:$uid '${stage}-shm'
            chmod 0600 '${stage}'
        """.trimIndent()
        val prepared = root(prepare)
        if (!prepared.ok) return prepared

        var changed = false
        try {
            val db = SQLiteDatabase.openDatabase(stage, null, SQLiteDatabase.OPEN_READWRITE)
            try {
                db.beginTransaction()
                try {
                    val profileChanged = insertIfMissing(
                        db,
                        "runtime_profile",
                        mapOf(
                            "id" to 1L,
                            "core_name" to "honk",
                            "mode" to "ebpf",
                            "proxy_mode" to "core",
                            "auto_sync_config" to 0L,
                            "performance_mode" to 0L,
                            "clean_vendor_firewall" to 0L,
                            "ipv6_mode" to "enable",
                            "config_name" to "config.dae",
                            "tproxy_port" to "12345",
                            "redir_port" to "9797",
                            "quic" to "disable",
                            "mihomo_dns_forward" to "disable",
                            "mihomo_dns_port" to "",
                            "proxy_tcp" to 1L,
                            "proxy_udp" to 1L,
                            "dns_hijack_tcp" to 1L,
                            "dns_hijack_udp" to 1L,
                            "dns_hijack_mode" to "tproxy",
                            "cgroup_memcg" to 0L,
                            "memcg_limit" to "0",
                            "taskset_cpu" to 0L,
                            "allow_cpu" to "",
                            "cgroup_blkio" to 0L,
                            "weight" to "100",
                            "bypass_cn" to 1L,
                            "tun_device" to "",
                            "fake_ip_range" to "",
                            "fake_ip6_range" to "",
                            "boot_auto_start" to 0L
                        )
                    )
                    val dnsModeChanged = repairDnsHijackMode(db)
                    val mihomoForwardChanged = repairMihomoDnsForward(db)
                    val cnipChanged = insertIfMissing(
                        db,
                        "cnip_settings",
                        mapOf(
                            "id" to 1L,
                            "bypass_cnip" to 1L,
                            "cnip_mode" to "ipset",
                            "bypass_ipv4" to 1L,
                            "bypass_ipv6" to 1L,
                            "ipv4_file" to "",
                            "ipv4_url" to "",
                            "ipv6_file" to "",
                            "ipv6_url" to ""
                        )
                    )
                    val networkControlChanged = ensureNetworkControl(db)
                    changed = profileChanged || cnipChanged || dnsModeChanged ||
                        mihomoForwardChanged || networkControlChanged
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
                db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { }
                db.rawQuery("PRAGMA journal_mode=DELETE", null).use { }
            } finally {
                db.close()
            }
        } catch (error: Exception) {
            cleanup(staged)
            return RootResult(1, "初始化 box.db 默认运行记录失败，原数据库未修改：" + (error.message ?: "unknown"))
        }

        if (!changed) {
            cleanup(staged)
            return RootResult(0, "box.db 已有运行配置，保留现有数据库")
        }

        val commit = """
            set -eu
            test -s '$home/box.db' || { echo '原 box.db 不存在，拒绝替换'; exit 1; }
            # boxctl status above validates and removes stale PID files; only this runtime's PID file is relevant.
            if [ -s '$home/run/box.pid' ]; then
              echo 'Honk Core 正在运行，拒绝在线替换数据库；请先停止服务再重新打开应用'
              exit 1
            fi
            if [ ! -e '$home/box.db.profile-init.bak' ]; then
              cp -p '$home/box.db' '$home/box.db.profile-init.bak'
            fi
            cp '${stage}' '$home/box.db.new'
            chmod 0600 '$home/box.db.new'
            mv -f '$home/box.db.new' '$home/box.db'
            rm -f '$home/box.db-wal' '$home/box.db-shm'
            echo '已修复 box.db 运行记录；原数据库备份保留为 box.db.profile-init.bak'
        """.trimIndent()
        val committed = root(commit)
        cleanup(staged)
        return committed
    }

    /**
     * boxctl accepts only disable/tproxy/redirect. Earlier bootstrap builds
     * accidentally wrote "fakeip", which is a core DNS enhanced-mode label,
     * not a supported boxctl DNS hijack mode.
     */
    private fun repairDnsHijackMode(db: SQLiteDatabase): Boolean {
        val current = db.rawQuery(
            "SELECT dns_hijack_mode FROM runtime_profile WHERE id = 1 LIMIT 1",
            null
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else return false
        }
        if (current in setOf("disable", "tproxy", "redirect")) return false
        val values = ContentValues().apply { put("dns_hijack_mode", "tproxy") }
        return db.update("runtime_profile", values, "id = 1", null) > 0
    }


    private fun repairMihomoDnsForward(db: SQLiteDatabase): Boolean {
        val current = db.rawQuery(
            "SELECT mihomo_dns_forward FROM runtime_profile WHERE id = 1 LIMIT 1",
            null
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else return false
        }
        if (current == "enable" || current == "disable") return false
        val values = ContentValues().apply { put("mihomo_dns_forward", "disable") }
        return db.update("runtime_profile", values, "id = 1", null) > 0
    }

    /** boxctl's own monitor: Wi-Fi connected => stop; Wi-Fi disconnected => start Honk. */
    private fun ensureNetworkControl(db: SQLiteDatabase): Boolean {
        val table = when {
            tableExists(db, "network_match_settings") -> "network_match_settings"
            tableExists(db, "wifi_match_settings") -> "wifi_match_settings"
            else -> {
                db.execSQL(
                    """
                    CREATE TABLE network_match_settings (
                        id INTEGER PRIMARY KEY CHECK(id = 1),
                        network_control_enabled INTEGER NOT NULL,
                        use_on_wifi_disconnect INTEGER NOT NULL,
                        use_on_wifi_connect INTEGER NOT NULL,
                        network_enable_on_unmatched INTEGER NOT NULL DEFAULT 1,
                        network_enable_on_matched INTEGER NOT NULL DEFAULT 1,
                        matched_action TEXT NOT NULL DEFAULT 'enable',
                        unmatched_action TEXT NOT NULL DEFAULT 'stop',
                        enable_ssid_matching INTEGER NOT NULL,
                        enable_network_control_log INTEGER NOT NULL,
                        list_mode TEXT NOT NULL,
                        switch_config INTEGER NOT NULL DEFAULT 0,
                        matched_config_name TEXT NOT NULL DEFAULT '',
                        unmatched_config_name TEXT NOT NULL DEFAULT '',
                        matched_script_name TEXT NOT NULL DEFAULT '',
                        unmatched_script_name TEXT NOT NULL DEFAULT ''
                    )
                    """.trimIndent()
                )
                "network_match_settings"
            }
        }
        val defaults = mapOf(
            "id" to 1L,
            "network_control_enabled" to 1L,
            "use_on_wifi_disconnect" to 1L,
            "use_on_wifi_connect" to 0L,
            "enable_ssid_matching" to 0L,
            "enable_network_control_log" to 1L,
            "list_mode" to "blacklist"
        )
        val inserted = insertIfMissing(db, table, defaults)
        val isCorrect = db.rawQuery(
            "SELECT network_control_enabled, use_on_wifi_disconnect, use_on_wifi_connect, enable_ssid_matching, enable_network_control_log, list_mode FROM $table WHERE id = 1 LIMIT 1",
            null
        ).use { cursor ->
            cursor.moveToFirst() &&
                cursor.getInt(0) == 1 &&
                cursor.getInt(1) == 1 &&
                cursor.getInt(2) == 0 &&
                cursor.getInt(3) == 0 &&
                cursor.getInt(4) == 1 &&
                cursor.getString(5) == "blacklist"
        }
        if (isCorrect) return inserted
        val values = ContentValues().apply {
            put("network_control_enabled", 1)
            put("use_on_wifi_disconnect", 1)
            put("use_on_wifi_connect", 0)
            put("enable_ssid_matching", 0)
            put("enable_network_control_log", 1)
            put("list_mode", "blacklist")
        }
        return inserted || db.update(table, values, "id = 1", null) > 0
    }

    private fun tableExists(db: SQLiteDatabase, table: String): Boolean =
        db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(table)
        ).use { it.moveToFirst() }

    private fun insertIfMissing(db: SQLiteDatabase, table: String, defaults: Map<String, Any>): Boolean {
        require(table.matches(Regex("[a-z_]+"))) { "非法数据库表名" }
        db.rawQuery("SELECT 1 FROM $table WHERE id = 1 LIMIT 1", null).use { cursor ->
            if (cursor.moveToFirst()) return false
        }

        val values = ContentValues()
        var foundTable = false
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val typeIndex = cursor.getColumnIndexOrThrow("type")
            val notNullIndex = cursor.getColumnIndexOrThrow("notnull")
            val defaultIndex = cursor.getColumnIndexOrThrow("dflt_value")
            while (cursor.moveToNext()) {
                foundTable = true
                val name = cursor.getString(nameIndex)
                val affinity = cursor.getString(typeIndex).orEmpty()
                val required = cursor.getInt(notNullIndex) != 0 && cursor.isNull(defaultIndex)
                when (val supplied = defaults[name]) {
                    is Long -> values.put(name, supplied)
                    is Int -> values.put(name, supplied)
                    is String -> values.put(name, supplied)
                    null -> when {
                        name == "id" -> values.put(name, 1L)
                        required && affinity.contains("INT", true) -> values.put(name, 0L)
                        required && affinity.contains("REAL", true) -> values.put(name, 0.0)
                        required && affinity.contains("BLOB", true) -> values.put(name, ByteArray(0))
                        required -> values.put(name, "")
                    }
                }
            }
        }
        check(foundTable) { "数据库缺少 $table 表" }
        db.insertOrThrow(table, null, values)
        return true
    }

    private fun cleanup(file: File) {
        file.delete()
        File(file.absolutePath + "-wal").delete()
        File(file.absolutePath + "-shm").delete()
    }

    private fun root(command: String): RootResult = try {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val code = process.waitFor()
        RootResult(code, output.ifBlank { if (code == 0) "执行成功" else "Root 命令失败" })
    } catch (error: Exception) {
        RootResult(1, "无法执行 Root 命令：" + (error.message ?: "unknown"))
    }
}

        val commit = """
            set -eu
            test -s '$home/box.db' || { echo '原 box.db 不存在，拒绝替换'; exit 1; }
            running=0
            for proc in /proc/[0-9]*; do
              [ -r "${D}{d}proc/cmdline" ] || continue
              first="${D}(tr '\000' '\n' < "${D}{d}proc/cmdline" 2>/dev/null | head -n 1 || true)"
              if [ "${D}{d}first" = '$bin/honk' ]; then running=1; break; fi
            done
            if [ "${D}{d}running" -eq 1 ]; then
              echo 'Honk Core 正在运行，拒绝在线替换数据库；请先停止服务再重新打开应用'
              exit 1
            fi
            if [ ! -e '$home/box.db.profile-init.bak' ]; then
              cp -p '$home/box.db' '$home/box.db.profile-init.bak'
            fi
            cp '${stage}' '$home/box.db.new'
            chmod 0600 '$home/box.db.new'
            mv -f '$home/box.db.new' '$home/box.db'
            rm -f '$home/box.db-wal' '$home/box.db-shm'
            echo '已修复 box.db 运行记录；原数据库备份保留为 box.db.profile-init.bak'
        """.trimIndent()
        val committed = root(commit)
        cleanup(staged)
        return committed
    }

    /**
     * boxctl accepts only disable/tproxy/redirect. Earlier bootstrap builds
     * accidentally wrote "fakeip", which is a core DNS enhanced-mode label,
     * not a supported boxctl DNS hijack mode.
     */
    private fun repairDnsHijackMode(db: SQLiteDatabase): Boolean {
        val current = db.rawQuery(
            "SELECT dns_hijack_mode FROM runtime_profile WHERE id = 1 LIMIT 1",
            null
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else return false
        }
        if (current in setOf("disable", "tproxy", "redirect")) return false
        val values = ContentValues().apply { put("dns_hijack_mode", "tproxy") }
        return db.update("runtime_profile", values, "id = 1", null) > 0
    }


    private fun repairMihomoDnsForward(db: SQLiteDatabase): Boolean {
        val current = db.rawQuery(
            "SELECT mihomo_dns_forward FROM runtime_profile WHERE id = 1 LIMIT 1",
            null
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else return false
        }
        if (current == "enable" || current == "disable") return false
        val values = ContentValues().apply { put("mihomo_dns_forward", "disable") }
        return db.update("runtime_profile", values, "id = 1", null) > 0
    }

    /** boxctl's own monitor: Wi-Fi connected => stop; Wi-Fi disconnected => start Honk. */
    private fun ensureNetworkControl(db: SQLiteDatabase): Boolean {
        val table = when {
            tableExists(db, "network_match_settings") -> "network_match_settings"
            tableExists(db, "wifi_match_settings") -> "wifi_match_settings"
            else -> {
                db.execSQL(
                    """
                    CREATE TABLE network_match_settings (
                        id INTEGER PRIMARY KEY CHECK(id = 1),
                        network_control_enabled INTEGER NOT NULL,
                        use_on_wifi_disconnect INTEGER NOT NULL,
                        use_on_wifi_connect INTEGER NOT NULL,
                        network_enable_on_unmatched INTEGER NOT NULL DEFAULT 1,
                        network_enable_on_matched INTEGER NOT NULL DEFAULT 1,
                        matched_action TEXT NOT NULL DEFAULT 'enable',
                        unmatched_action TEXT NOT NULL DEFAULT 'stop',
                        enable_ssid_matching INTEGER NOT NULL,
                        enable_network_control_log INTEGER NOT NULL,
                        list_mode TEXT NOT NULL,
                        switch_config INTEGER NOT NULL DEFAULT 0,
                        matched_config_name TEXT NOT NULL DEFAULT '',
                        unmatched_config_name TEXT NOT NULL DEFAULT '',
                        matched_script_name TEXT NOT NULL DEFAULT '',
                        unmatched_script_name TEXT NOT NULL DEFAULT ''
                    )
                    """.trimIndent()
                )
                "network_match_settings"
            }
        }
        val defaults = mapOf(
            "id" to 1L,
            "network_control_enabled" to 1L,
            "use_on_wifi_disconnect" to 1L,
            "use_on_wifi_connect" to 0L,
            "enable_ssid_matching" to 0L,
            "enable_network_control_log" to 1L,
            "list_mode" to "blacklist"
        )
        val inserted = insertIfMissing(db, table, defaults)
        val isCorrect = db.rawQuery(
            "SELECT network_control_enabled, use_on_wifi_disconnect, use_on_wifi_connect, enable_ssid_matching, enable_network_control_log, list_mode FROM $table WHERE id = 1 LIMIT 1",
            null
        ).use { cursor ->
            cursor.moveToFirst() &&
                cursor.getInt(0) == 1 &&
                cursor.getInt(1) == 1 &&
                cursor.getInt(2) == 0 &&
                cursor.getInt(3) == 0 &&
                cursor.getInt(4) == 1 &&
                cursor.getString(5) == "blacklist"
        }
        if (isCorrect) return inserted
        val values = ContentValues().apply {
            put("network_control_enabled", 1)
            put("use_on_wifi_disconnect", 1)
            put("use_on_wifi_connect", 0)
            put("enable_ssid_matching", 0)
            put("enable_network_control_log", 1)
            put("list_mode", "blacklist")
        }
        return inserted || db.update(table, values, "id = 1", null) > 0
    }

    private fun tableExists(db: SQLiteDatabase, table: String): Boolean =
        db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
            arrayOf(table)
        ).use { it.moveToFirst() }

    private fun insertIfMissing(db: SQLiteDatabase, table: String, defaults: Map<String, Any>): Boolean {
        require(table.matches(Regex("[a-z_]+"))) { "非法数据库表名" }
        db.rawQuery("SELECT 1 FROM $table WHERE id = 1 LIMIT 1", null).use { cursor ->
            if (cursor.moveToFirst()) return false
        }

        val values = ContentValues()
        var foundTable = false
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val typeIndex = cursor.getColumnIndexOrThrow("type")
            val notNullIndex = cursor.getColumnIndexOrThrow("notnull")
            val defaultIndex = cursor.getColumnIndexOrThrow("dflt_value")
            while (cursor.moveToNext()) {
                foundTable = true
                val name = cursor.getString(nameIndex)
                val affinity = cursor.getString(typeIndex).orEmpty()
                val required = cursor.getInt(notNullIndex) != 0 && cursor.isNull(defaultIndex)
                when (val supplied = defaults[name]) {
                    is Long -> values.put(name, supplied)
                    is Int -> values.put(name, supplied)
                    is String -> values.put(name, supplied)
                    null -> when {
                        name == "id" -> values.put(name, 1L)
                        required && affinity.contains("INT", true) -> values.put(name, 0L)
                        required && affinity.contains("REAL", true) -> values.put(name, 0.0)
                        required && affinity.contains("BLOB", true) -> values.put(name, ByteArray(0))
                        required -> values.put(name, "")
                    }
                }
            }
        }
        check(foundTable) { "数据库缺少 $table 表" }
        db.insertOrThrow(table, null, values)
        return true
    }

    private fun cleanup(file: File) {
        file.delete()
        File(file.absolutePath + "-wal").delete()
        File(file.absolutePath + "-shm").delete()
    }

    private fun root(command: String): RootResult = try {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        val code = process.waitFor()
        RootResult(code, output.ifBlank { if (code == 0) "执行成功" else "Root 命令失败" })
    } catch (error: Exception) {
        RootResult(1, "无法执行 Root 命令：" + (error.message ?: "unknown"))
    }
}
