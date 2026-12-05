//! Pure-Rust `box.db` `runtime_profile`, CNIP, bypass CIDR, interface, port,
//! and per-app/UID rule management — all SQLite access runs via `spawn_blocking`.

use crate::error::ApiError;
use crate::state::{BackendState, RuntimeProfileDto};
use axum::{extract::State, Json};
use ipnet::IpNet;
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::BTreeSet;
use std::path::Path;
use std::sync::Arc;

const VALID_CORES: &[&str] = &[
    "mihomo", "meow", "sing-box", "xray", "v2fly", "hysteria", "honk",
];
const VALID_MODES: &[&str] = &["tun", "tproxy", "redirect", "ebpf", "mixed", "core"];
const VALID_IPV6: &[&str] = &["enable", "disable", "redirect", "tproxy"];

const PROFILE_AND_BYPASS_DDL: &str = r#"
CREATE TABLE IF NOT EXISTS runtime_profile (
    id INTEGER PRIMARY KEY CHECK(id = 1),
    core_name TEXT NOT NULL DEFAULT 'mihomo',
    mode TEXT NOT NULL DEFAULT 'tun',
    proxy_mode TEXT NOT NULL DEFAULT 'core',
    config_name TEXT NOT NULL DEFAULT 'config.yaml',
    auto_sync_config INTEGER NOT NULL DEFAULT 1,
    ipv6_mode TEXT NOT NULL DEFAULT 'enable',
    boot_auto_start INTEGER NOT NULL DEFAULT 0
);
INSERT OR IGNORE INTO runtime_profile (id, core_name, mode, proxy_mode, config_name, auto_sync_config, ipv6_mode, boot_auto_start)
VALUES (1, 'mihomo', 'tun', 'core', 'config.yaml', 1, 'enable', 0);

CREATE TABLE IF NOT EXISTS split_bypass_rules (
    id INTEGER PRIMARY KEY CHECK(id = 1),
    bypass_cnip INTEGER NOT NULL DEFAULT 1,
    cnip_v4_url TEXT NOT NULL DEFAULT '',
    cnip_v6_url TEXT NOT NULL DEFAULT '',
    bypass_cidrs_v4 TEXT NOT NULL DEFAULT '[]',
    bypass_cidrs_v6 TEXT NOT NULL DEFAULT '[]',
    bypass_interfaces TEXT NOT NULL DEFAULT '[]',
    shared_interfaces TEXT NOT NULL DEFAULT '[]',
    ignore_ports TEXT NOT NULL DEFAULT '[]',
    app_proxy_mode TEXT NOT NULL DEFAULT 'blacklist',
    app_packages TEXT NOT NULL DEFAULT '[]',
    app_uids TEXT NOT NULL DEFAULT '[]'
);
"#;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct BypassRulesDto {
    pub bypass_cnip: bool,
    pub cnip_v4_url: String,
    pub cnip_v6_url: String,
    pub bypass_cidrs_v4: Vec<String>,
    pub bypass_cidrs_v6: Vec<String>,
    pub bypass_interfaces: Vec<String>,
    pub shared_interfaces: Vec<String>,
    pub ignore_ports: Vec<String>,
    /// "blacklist" | "whitelist"
    pub app_proxy_mode: String,
    pub app_packages: Vec<String>,
    pub app_uids: Vec<u32>,
}

impl Default for BypassRulesDto {
    fn default() -> Self {
        Self {
            bypass_cnip: true,
            cnip_v4_url: String::new(),
            cnip_v6_url: String::new(),
            bypass_cidrs_v4: vec![
                "0.0.0.0/8".into(),
                "10.0.0.0/8".into(),
                "100.64.0.0/10".into(),
                "127.0.0.0/8".into(),
                "169.254.0.0/16".into(),
                "172.16.0.0/12".into(),
                "192.168.0.0/16".into(),
                "224.0.0.0/4".into(),
                "240.0.0.0/4".into(),
                "255.255.255.255/32".into(),
            ],
            bypass_cidrs_v6: vec![
                "::1/128".into(),
                "fc00::/7".into(),
                "fe80::/10".into(),
                "ff00::/8".into(),
            ],
            bypass_interfaces: vec!["lo".into()],
            shared_interfaces: vec!["wlan2".into(), "rndis0".into(), "ap+".into()],
            ignore_ports: Vec::new(),
            app_proxy_mode: "blacklist".into(),
            app_packages: Vec::new(),
            app_uids: Vec::new(),
        }
    }
}

fn open_db(db_path: &Path) -> Result<Connection, ApiError> {
    if let Some(parent) = db_path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let conn = Connection::open(db_path)
        .map_err(|e| ApiError::storage(format!("open box.db failed: {e}")))?;
    let _ = conn.pragma_update(None, "journal_mode", "WAL");
    let _ = conn.pragma_update(None, "busy_timeout", 3000);
    conn.execute_batch(PROFILE_AND_BYPASS_DDL)
        .map_err(|e| ApiError::storage(format!("init profile/bypass tables failed: {e}")))?;
    Ok(conn)
}

fn normalize_cidrs(items: &[String], expect_v6: bool) -> Result<Vec<String>, ApiError> {
    let mut set = BTreeSet::new();
    for raw in items {
        let s = raw.trim();
        if s.is_empty() {
            continue;
        }
        let parsed: IpNet = s
            .parse()
            .map_err(|e| ApiError::bad_request(format!("invalid CIDR '{s}': {e}")))?;
        match (&parsed, expect_v6) {
            (IpNet::V4(_), false) | (IpNet::V6(_), true) => {
                set.insert(parsed.trunc().to_string());
            }
            _ => {
                return Err(ApiError::bad_request(format!(
                    "CIDR '{s}' address family mismatch (expect_v6={expect_v6})"
                )));
            }
        }
    }
    Ok(set.into_iter().collect())
}

fn normalize_ports(items: &[String]) -> Result<Vec<String>, ApiError> {
    let mut set = BTreeSet::new();
    for raw in items {
        let s = raw.trim();
        if s.is_empty() {
            continue;
        }
        if let Some((a, b)) = s.split_once('-') {
            let lo: u16 = a
                .trim()
                .parse()
                .map_err(|_| ApiError::bad_request(format!("invalid port range '{s}'")))?;
            let hi: u16 = b
                .trim()
                .parse()
                .map_err(|_| ApiError::bad_request(format!("invalid port range '{s}'")))?;
            if lo == 0 || hi == 0 || lo > hi {
                return Err(ApiError::bad_request(format!("invalid port range '{s}'")));
            }
            set.insert(format!("{lo}-{hi}"));
        } else {
            let p: u16 = s
                .parse()
                .map_err(|_| ApiError::bad_request(format!("invalid port '{s}'")))?;
            if p == 0 {
                return Err(ApiError::bad_request("port 0 is invalid"));
            }
            set.insert(p.to_string());
        }
    }
    Ok(set.into_iter().collect())
}

fn normalize_tokens(items: &[String]) -> Vec<String> {
    let mut set = BTreeSet::new();
    for raw in items {
        let s = raw.trim();
        if !s.is_empty() {
            set.insert(s.to_string());
        }
    }
    set.into_iter().collect()
}

pub fn update_runtime_profile(
    db_path: &Path,
    dto: &RuntimeProfileDto,
) -> Result<RuntimeProfileDto, ApiError> {
    let core = dto.core_name.trim().to_ascii_lowercase();
    if !VALID_CORES.contains(&core.as_str()) {
        return Err(ApiError::bad_request(format!(
            "unsupported core_name '{core}', expected one of {VALID_CORES:?}"
        )));
    }
    let mode = dto.mode.trim().to_ascii_lowercase();
    if !VALID_MODES.contains(&mode.as_str()) {
        return Err(ApiError::bad_request(format!(
            "unsupported mode '{mode}', expected one of {VALID_MODES:?}"
        )));
    }
    let ipv6 = dto.ipv6_mode.trim().to_ascii_lowercase();
    if !VALID_IPV6.contains(&ipv6.as_str()) {
        return Err(ApiError::bad_request(format!(
            "unsupported ipv6_mode '{ipv6}', expected one of {VALID_IPV6:?}"
        )));
    }
    let cleaned = RuntimeProfileDto {
        core_name: core,
        mode,
        proxy_mode: dto.proxy_mode.trim().to_string(),
        config_name: dto.config_name.trim().to_string(),
        auto_sync_config: dto.auto_sync_config,
        ipv6_mode: ipv6,
        boot_auto_start: dto.boot_auto_start,
    };

    let conn = open_db(db_path)?;
    conn.execute(
        "UPDATE runtime_profile
         SET core_name = ?1,
             mode = ?2,
             proxy_mode = ?3,
             config_name = ?4,
             auto_sync_config = ?5,
             ipv6_mode = ?6,
             boot_auto_start = ?7
         WHERE id = 1",
        params![
            cleaned.core_name,
            cleaned.mode,
            cleaned.proxy_mode,
            cleaned.config_name,
            if cleaned.auto_sync_config { 1i64 } else { 0i64 },
            cleaned.ipv6_mode,
            if cleaned.boot_auto_start { 1i64 } else { 0i64 },
        ],
    )
    .map_err(|e| ApiError::storage(format!("update runtime_profile failed: {e}")))?;

    Ok(cleaned)
}

pub fn read_bypass_rules(db_path: &Path) -> Result<BypassRulesDto, ApiError> {
    let conn = open_db(db_path)?;
    let row = conn
        .query_row(
            "SELECT bypass_cnip, cnip_v4_url, cnip_v6_url, bypass_cidrs_v4, bypass_cidrs_v6,
                    bypass_interfaces, shared_interfaces, ignore_ports, app_proxy_mode,
                    app_packages, app_uids
             FROM split_bypass_rules WHERE id = 1",
            [],
            |r| {
                let c4: String = r.get(3)?;
                let c6: String = r.get(4)?;
                let bi: String = r.get(5)?;
                let si: String = r.get(6)?;
                let ip: String = r.get(7)?;
                let ap: String = r.get(9)?;
                let au: String = r.get(10)?;
                Ok(BypassRulesDto {
                    bypass_cnip: r.get::<_, i64>(0)? != 0,
                    cnip_v4_url: r.get(1)?,
                    cnip_v6_url: r.get(2)?,
                    bypass_cidrs_v4: serde_json::from_str(&c4).unwrap_or_default(),
                    bypass_cidrs_v6: serde_json::from_str(&c6).unwrap_or_default(),
                    bypass_interfaces: serde_json::from_str(&bi).unwrap_or_default(),
                    shared_interfaces: serde_json::from_str(&si).unwrap_or_default(),
                    ignore_ports: serde_json::from_str(&ip).unwrap_or_default(),
                    app_proxy_mode: r.get(8)?,
                    app_packages: serde_json::from_str(&ap).unwrap_or_default(),
                    app_uids: serde_json::from_str(&au).unwrap_or_default(),
                })
            },
        )
        .optional()
        .map_err(|e| ApiError::storage(format!("query split_bypass_rules failed: {e}")))?;

    if let Some(dto) = row {
        return Ok(dto);
    }

    // Fall back to reading legacy `cnip_settings.bypass_cnip` if present in existing box.db
    let mut def = BypassRulesDto::default();
    if let Ok(Some(flag)) = conn
        .query_row("SELECT bypass_cnip FROM cnip_settings WHERE id = 1", [], |r| {
            r.get::<_, i64>(0)
        })
        .optional()
    {
        def.bypass_cnip = flag != 0;
    }
    Ok(def)
}

pub fn save_bypass_rules(
    db_path: &Path,
    input: &BypassRulesDto,
) -> Result<BypassRulesDto, ApiError> {
    let app_mode = input.app_proxy_mode.trim().to_ascii_lowercase();
    if app_mode != "blacklist" && app_mode != "whitelist" {
        return Err(ApiError::bad_request(
            "app_proxy_mode must be 'blacklist' or 'whitelist'",
        ));
    }
    let normalized = BypassRulesDto {
        bypass_cnip: input.bypass_cnip,
        cnip_v4_url: input.cnip_v4_url.trim().to_string(),
        cnip_v6_url: input.cnip_v6_url.trim().to_string(),
        bypass_cidrs_v4: normalize_cidrs(&input.bypass_cidrs_v4, false)?,
        bypass_cidrs_v6: normalize_cidrs(&input.bypass_cidrs_v6, true)?,
        bypass_interfaces: normalize_tokens(&input.bypass_interfaces),
        shared_interfaces: normalize_tokens(&input.shared_interfaces),
        ignore_ports: normalize_ports(&input.ignore_ports)?,
        app_proxy_mode: app_mode,
        app_packages: normalize_tokens(&input.app_packages),
        app_uids: {
            let set: BTreeSet<u32> = input.app_uids.iter().copied().collect();
            set.into_iter().collect()
        },
    };

    let conn = open_db(db_path)?;
    conn.execute(
        "INSERT INTO split_bypass_rules (
            id, bypass_cnip, cnip_v4_url, cnip_v6_url, bypass_cidrs_v4, bypass_cidrs_v6,
            bypass_interfaces, shared_interfaces, ignore_ports, app_proxy_mode, app_packages, app_uids
         ) VALUES (1, ?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11)
         ON CONFLICT(id) DO UPDATE SET
            bypass_cnip = excluded.bypass_cnip,
            cnip_v4_url = excluded.cnip_v4_url,
            cnip_v6_url = excluded.cnip_v6_url,
            bypass_cidrs_v4 = excluded.bypass_cidrs_v4,
            bypass_cidrs_v6 = excluded.bypass_cidrs_v6,
            bypass_interfaces = excluded.bypass_interfaces,
            shared_interfaces = excluded.shared_interfaces,
            ignore_ports = excluded.ignore_ports,
            app_proxy_mode = excluded.app_proxy_mode,
            app_packages = excluded.app_packages,
            app_uids = excluded.app_uids",
        params![
            if normalized.bypass_cnip { 1i64 } else { 0i64 },
            normalized.cnip_v4_url,
            normalized.cnip_v6_url,
            serde_json::to_string(&normalized.bypass_cidrs_v4).unwrap_or_else(|_| "[]".into()),
            serde_json::to_string(&normalized.bypass_cidrs_v6).unwrap_or_else(|_| "[]".into()),
            serde_json::to_string(&normalized.bypass_interfaces).unwrap_or_else(|_| "[]".into()),
            serde_json::to_string(&normalized.shared_interfaces).unwrap_or_else(|_| "[]".into()),
            serde_json::to_string(&normalized.ignore_ports).unwrap_or_else(|_| "[]".into()),
            normalized.app_proxy_mode,
            serde_json::to_string(&normalized.app_packages).unwrap_or_else(|_| "[]".into()),
            serde_json::to_string(&normalized.app_uids).unwrap_or_else(|_| "[]".into()),
        ],
    )
    .map_err(|e| ApiError::storage(format!("upsert split_bypass_rules failed: {e}")))?;

    // Sync bypass_cnip to legacy `cnip_settings` table when present in box.db
    let _ = conn.execute(
        "UPDATE cnip_settings SET bypass_cnip = ?1 WHERE id = 1",
        params![if normalized.bypass_cnip { 1i64 } else { 0i64 }],
    );

    Ok(normalized)
}

pub async fn put_profile(
    State(state): State<Arc<BackendState>>,
    Json(dto): Json<RuntimeProfileDto>,
) -> Result<Json<Value>, ApiError> {
    let db = state.db_path();
    let updated = tokio::task::spawn_blocking(move || update_runtime_profile(&db, &dto))
        .await
        .map_err(|e| ApiError::internal(format!("update profile task failed: {e}")))??;
    Ok(Json(json!({ "ok": true, "profile": updated })))
}

pub async fn get_bypass_rules(
    State(state): State<Arc<BackendState>>,
) -> Result<Json<Value>, ApiError> {
    let db = state.db_path();
    let rules = tokio::task::spawn_blocking(move || read_bypass_rules(&db))
        .await
        .map_err(|e| ApiError::internal(format!("read bypass rules task failed: {e}")))??;
    Ok(Json(json!({ "ok": true, "rules": rules })))
}

pub async fn put_bypass_rules(
    State(state): State<Arc<BackendState>>,
    Json(dto): Json<BypassRulesDto>,
) -> Result<Json<Value>, ApiError> {
    let db = state.db_path();
    let saved = tokio::task::spawn_blocking(move || save_bypass_rules(&db, &dto))
        .await
        .map_err(|e| ApiError::internal(format!("save bypass rules task failed: {e}")))??;
    Ok(Json(json!({ "ok": true, "rules": saved })))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn validates_and_persists_profile_and_bypass_rules() {
        let db = std::env::temp_dir().join(format!(
            "boxproxy-profile-test-{}.db",
            boxctl::clashapi_history::now_ms()
        ));
        let prof = update_runtime_profile(
            &db,
            &RuntimeProfileDto {
                core_name: "honk".into(),
                mode: "ebpf".into(),
                proxy_mode: "core".into(),
                config_name: "config.dae".into(),
                auto_sync_config: false,
                ipv6_mode: "disable".into(),
                boot_auto_start: true,
            },
        )
        .unwrap();
        assert_eq!(prof.core_name, "honk");

        let rules = BypassRulesDto {
            bypass_cidrs_v4: vec!["192.168.1.5/24".into(), "10.0.0.1/8".into()],
            ignore_ports: vec!["53".into(), "8000-8080".into()],
            app_uids: vec![10100, 1000, 10100],
            ..Default::default()
        };
        let saved = save_bypass_rules(&db, &rules).unwrap();
        assert_eq!(saved.bypass_cidrs_v4, vec!["10.0.0.0/8", "192.168.1.0/24"]);
        assert_eq!(saved.ignore_ports, vec!["53", "8000-8080"]);
        assert_eq!(saved.app_uids, vec![1000, 10100]);

        let reloaded = read_bypass_rules(&db).unwrap();
        assert_eq!(reloaded.bypass_cidrs_v4, saved.bypass_cidrs_v4);

        assert!(save_bypass_rules(
            &db,
            &BypassRulesDto {
                bypass_cidrs_v4: vec!["not-a-cidr".into()],
                ..Default::default()
            }
        )
        .is_err());

        let _ = std::fs::remove_file(&db);
    }
}
