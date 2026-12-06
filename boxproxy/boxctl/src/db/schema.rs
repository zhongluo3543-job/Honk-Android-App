use super::*;

const SCHEMA_VERSION: i64 = 5;

pub(super) fn ensure_schema(conn: &Connection) -> Result<()> {
    let current: i64 = conn
        .query_row("PRAGMA user_version", [], |row| row.get(0))
        .map_err(|err| format!("read database schema version failed: {err}"))?;
    if current >= SCHEMA_VERSION {
        return ensure_runtime_profile(conn);
    }

    conn.execute_batch("BEGIN IMMEDIATE")
        .map_err(|err| format!("begin database schema migration failed: {err}"))?;
    let migration = migrate_schema(conn, current)
        .and_then(|()| ensure_runtime_profile(conn))
        .and_then(|()| {
            conn.execute_batch(&format!("PRAGMA user_version = {SCHEMA_VERSION}"))
                .map_err(|err| format!("update database schema version failed: {err}"))
        });
    match migration {
        Ok(()) => conn
            .execute_batch("COMMIT")
            .map_err(|err| format!("commit database schema migration failed: {err}")),
        Err(err) => {
            let _ = conn.execute_batch("ROLLBACK");
            Err(err)
        }
    }
}

fn migrate_schema(conn: &Connection, current: i64) -> Result<()> {
    if current < 1 {
        initialize_schema(conn)?;
    }
    if current < 2 {
        migrate_v2(conn)?;
    }
    if current < 4 {
        migrate_v4(conn)?;
    }
    Ok(())
}

fn initialize_schema(conn: &Connection) -> Result<()> {
    conn.execute_batch(
        r#"
        CREATE TABLE IF NOT EXISTS runtime_profile (
            id INTEGER PRIMARY KEY CHECK(id = 1),
            core_name TEXT NOT NULL,
            mode TEXT NOT NULL,
            proxy_mode TEXT NOT NULL,
            auto_sync_config INTEGER NOT NULL,
            performance_mode INTEGER NOT NULL,
            clean_vendor_firewall INTEGER NOT NULL DEFAULT 0,
            ipv6_mode TEXT NOT NULL DEFAULT 'enable',
            config_name TEXT NOT NULL,
            tproxy_port TEXT NOT NULL,
            redir_port TEXT NOT NULL,
            quic TEXT NOT NULL,
            mihomo_dns_forward TEXT NOT NULL,
            mihomo_dns_port TEXT NOT NULL,
            proxy_tcp INTEGER NOT NULL,
            proxy_udp INTEGER NOT NULL,
            dns_hijack_tcp INTEGER NOT NULL,
            dns_hijack_udp INTEGER NOT NULL,
            dns_hijack_mode TEXT NOT NULL,
            cgroup_memcg INTEGER NOT NULL,
            memcg_limit TEXT NOT NULL,
            taskset_cpu INTEGER NOT NULL DEFAULT 0,
            allow_cpu TEXT NOT NULL,
            cgroup_blkio INTEGER NOT NULL,
            weight TEXT NOT NULL,
            bypass_cn INTEGER NOT NULL,
            tun_device TEXT NOT NULL,
            fake_ip_range TEXT NOT NULL,
            fake_ip6_range TEXT NOT NULL,
            boot_auto_start INTEGER NOT NULL DEFAULT 0
        );
        CREATE TABLE IF NOT EXISTS app_selection (
            uid INTEGER PRIMARY KEY
        );
        CREATE TABLE IF NOT EXISTS app_settings (
            key TEXT PRIMARY KEY,
            value TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS app_gid_list (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            value TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS cnip_force_uids (
            uid INTEGER PRIMARY KEY
        );
        CREATE TABLE IF NOT EXISTS cnip_settings (
            id INTEGER PRIMARY KEY CHECK(id = 1),
            bypass_cnip INTEGER NOT NULL,
            cnip_mode TEXT NOT NULL DEFAULT 'ipset',
            bypass_ipv4 INTEGER NOT NULL,
            bypass_ipv6 INTEGER NOT NULL,
            ipv4_file TEXT NOT NULL,
            ipv4_url TEXT NOT NULL,
            ipv6_file TEXT NOT NULL,
            ipv6_url TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS wifi_match_settings (
            id INTEGER PRIMARY KEY CHECK(id = 1),
            network_control_enabled INTEGER NOT NULL,
            use_on_wifi_disconnect INTEGER NOT NULL,
            use_on_wifi_connect INTEGER NOT NULL,
            enable_ssid_matching INTEGER NOT NULL,
            enable_network_control_log INTEGER NOT NULL,
            list_mode TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS wifi_match_ssids (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            value TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS wifi_match_bssids (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            value TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS hotspot_settings (
            id INTEGER PRIMARY KEY CHECK(id = 1),
            mac_filter INTEGER NOT NULL,
            mac_mode TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS hotspot_ap_interfaces (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            value TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS blocked_interfaces (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            value TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS hotspot_macs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            value TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS intranet_bypass_settings (
            id INTEGER PRIMARY KEY CHECK(id = 1),
            initialized INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS intranet_ipv4_cidrs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            value TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS intranet_ipv6_cidrs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            value TEXT NOT NULL
        );
        "#,
    )
    .map_err(|err| format!("initialize database schema failed: {err}"))?;
    Ok(())
}

fn migrate_v2(conn: &Connection) -> Result<()> {
    ensure_columns(
        conn,
        "runtime_profile",
        &[
            ("boot_auto_start", "INTEGER NOT NULL DEFAULT 0"),
            ("clean_vendor_firewall", "INTEGER NOT NULL DEFAULT 0"),
            ("ipv6_mode", "TEXT NOT NULL DEFAULT 'enable'"),
            ("taskset_cpu", "INTEGER NOT NULL DEFAULT 0"),
        ],
    )?;
    ensure_columns(
        conn,
        "cnip_settings",
        &[("cnip_mode", "TEXT NOT NULL DEFAULT 'ipset'")],
    )?;
    Ok(())
}

fn migrate_v4(conn: &Connection) -> Result<()> {
    ensure_columns(
        conn,
        "cnip_settings",
        &[
            ("ipv4_source", "TEXT NOT NULL DEFAULT 'url'"),
            ("ipv6_source", "TEXT NOT NULL DEFAULT 'url'"),
            ("ipv4_additions", "TEXT NOT NULL DEFAULT ''"),
            ("ipv6_additions", "TEXT NOT NULL DEFAULT ''"),
        ],
    )?;
    conn.execute_batch(
        r#"
        CREATE TABLE IF NOT EXISTS network_match_settings (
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
        );
        CREATE TABLE IF NOT EXISTS network_match_ssids (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            value TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS network_match_bssids (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            value TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS network_match_conditions (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            type TEXT NOT NULL,
            value TEXT NOT NULL DEFAULT '',
            enabled INTEGER NOT NULL DEFAULT 1,
            sort_order INTEGER NOT NULL DEFAULT 0
        );
        CREATE TABLE IF NOT EXISTS network_rule_groups (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            name TEXT NOT NULL DEFAULT '',
            enabled INTEGER NOT NULL DEFAULT 1,
            priority INTEGER NOT NULL DEFAULT 0,
            expression TEXT NOT NULL DEFAULT ''
        );
        CREATE TABLE IF NOT EXISTS network_rule_actions (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            group_id INTEGER NOT NULL,
            sort_order INTEGER NOT NULL DEFAULT 0,
            type TEXT NOT NULL,
            target TEXT NOT NULL DEFAULT '',
            continue_on_error INTEGER NOT NULL DEFAULT 0
        );
        CREATE INDEX IF NOT EXISTS idx_network_rule_actions_group
            ON network_rule_actions(group_id, sort_order);
        CREATE TABLE IF NOT EXISTS shared_network_interface_settings (
            id INTEGER PRIMARY KEY CHECK(id = 1),
            initialized INTEGER NOT NULL
        );
        CREATE TABLE IF NOT EXISTS shared_network_interfaces (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            value TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS shared_network_macs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            value TEXT NOT NULL
        );
        CREATE TABLE IF NOT EXISTS shared_network_settings (
            id INTEGER PRIMARY KEY CHECK(id = 1),
            mac_filter INTEGER NOT NULL,
            mac_mode TEXT NOT NULL
        );
        "#,
    )
    .map_err(|err| format!("migrate v4 database schema failed: {err}"))?;
    Ok(())
}

fn ensure_runtime_profile(conn: &Connection) -> Result<()> {
    // Honk Only can ship with a valid database schema but no App-created
    // runtime_profile row. Seed a conservative Honk profile exactly once.
    // INSERT OR IGNORE is deliberate: never overwrite a user's existing row.
    conn.execute(
        r#"
        INSERT OR IGNORE INTO runtime_profile (
            id, core_name, mode, proxy_mode, auto_sync_config, performance_mode,
            clean_vendor_firewall, ipv6_mode, config_name, tproxy_port, redir_port,
            quic, mihomo_dns_forward, mihomo_dns_port, proxy_tcp, proxy_udp,
            dns_hijack_tcp, dns_hijack_udp, dns_hijack_mode, cgroup_memcg,
            memcg_limit, taskset_cpu, allow_cpu, cgroup_blkio, weight, bypass_cn,
            tun_device, fake_ip_range, fake_ip6_range, boot_auto_start
        ) VALUES (
            1, 'honk', 'tproxy', 'core', 0, 0,
            0, 'enable', 'config.dae', '12345', '12346',
            'disable', 'disable', '', 1, 1,
            0, 0, 'disable', 0,
            '', 0, '', 0, '100', 0,
            '', '', '', 0
        )
        "#,
        [],
    )
    .map_err(|err| format!("initialize default runtime profile failed: {err}"))?;
    Ok(())
}

fn ensure_columns(conn: &Connection, table: &str, columns: &[(&str, &str)]) -> Result<()> {
    let existing = table_columns(conn, table)?;
    for (column, definition) in columns {
        if existing
            .iter()
            .any(|existing| existing.eq_ignore_ascii_case(column))
        {
            continue;
        }
        let sql = format!("ALTER TABLE {table} ADD COLUMN {column} {definition}");
        conn.execute(&sql, [])
            .map_err(|err| format!("update {table}.{column} failed: {err}"))?;
    }
    Ok(())
}

fn table_columns(conn: &Connection, table: &str) -> Result<Vec<String>> {
    let pragma = format!("PRAGMA table_info({table})");
    let mut stmt = conn
        .prepare(&pragma)
        .map_err(|err| format!("read {table} schema failed: {err}"))?;
    let columns = stmt
        .query_map([], |row| row.get::<_, String>(1))
        .map_err(|err| format!("read {table} schema failed: {err}"))?;

    columns
        .collect::<std::result::Result<Vec<_>, _>>()
        .map_err(|err| format!("read {table} schema failed: {err}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn creates_missing_honk_profile_for_fresh_database_and_preserves_it() {
        let conn = Connection::open_in_memory().unwrap();

        ensure_schema(&conn).unwrap();

        let (core, config, port): (String, String, String) = conn
            .query_row(
                "SELECT core_name, config_name, tproxy_port FROM runtime_profile WHERE id = 1",
                [],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .unwrap();
        assert_eq!(core, "honk");
        assert_eq!(config, "config.dae");
        assert_eq!(port, "12345");

        conn.execute(
            "UPDATE runtime_profile SET core_name = 'sing-box' WHERE id = 1",
            [],
        )
        .unwrap();
        ensure_schema(&conn).unwrap();

        let core: String = conn
            .query_row("SELECT core_name FROM runtime_profile WHERE id = 1", [], |row| row.get(0))
            .unwrap();
        assert_eq!(core, "sing-box");
    }

    #[test]
    fn backfills_profile_in_existing_version_four_database() {
        let conn = Connection::open_in_memory().unwrap();
        initialize_schema(&conn).unwrap();
        conn.execute_batch("PRAGMA user_version = 4").unwrap();

        ensure_schema(&conn).unwrap();

        let count: i64 = conn
            .query_row("SELECT COUNT(*) FROM runtime_profile WHERE id = 1", [], |row| row.get(0))
            .unwrap();
        assert_eq!(count, 1);
        let version: i64 = conn
            .query_row("PRAGMA user_version", [], |row| row.get(0))
            .unwrap();
        assert_eq!(version, 5);
    }

    #[test]
    fn migrates_version_one_schema_once_and_updates_user_version() {
        let conn = Connection::open_in_memory().unwrap();
        conn.execute_batch(
            "
            CREATE TABLE runtime_profile (id INTEGER PRIMARY KEY);
            CREATE TABLE cnip_settings (id INTEGER PRIMARY KEY);
            PRAGMA user_version = 1;
            ",
        )
        .unwrap();

        ensure_schema(&conn).unwrap();

        let version: i64 = conn
            .query_row("PRAGMA user_version", [], |row| row.get(0))
            .unwrap();
        assert_eq!(version, SCHEMA_VERSION);
        let profile_columns = table_columns(&conn, "runtime_profile").unwrap();
        assert!(profile_columns.iter().any(|column| column == "taskset_cpu"));
        let cnip_columns = table_columns(&conn, "cnip_settings").unwrap();
        assert!(cnip_columns.iter().any(|column| column == "cnip_mode"));
    }
}
