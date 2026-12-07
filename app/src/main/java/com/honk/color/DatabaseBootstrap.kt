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
