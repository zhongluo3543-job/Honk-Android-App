//! BoxProxy v274 6-table Clash API history store & snapshot query engine.
//! Produces exact JSON matching `yt0.java` (`applySocketSnapshot`) and `wu0.a()` requests.

use crate::Result;
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

pub const DDL: &str = r#"
CREATE TABLE IF NOT EXISTS traffic_samples (
    ts_ms INTEGER PRIMARY KEY,
    upload_bytes INTEGER NOT NULL,
    download_bytes INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS traffic_collector_state (
    id INTEGER PRIMARY KEY CHECK(id = 1),
    last_ts_ms INTEGER NOT NULL DEFAULT 0,
    total_upload INTEGER NOT NULL DEFAULT 0,
    total_download INTEGER NOT NULL DEFAULT 0,
    total_connections INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS traffic_dimension_buckets (
    bucket_start_ms INTEGER NOT NULL,
    dimension TEXT NOT NULL,
    dim_value TEXT NOT NULL,
    upload_bytes INTEGER NOT NULL DEFAULT 0,
    download_bytes INTEGER NOT NULL DEFAULT 0,
    connections INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (bucket_start_ms, dimension, dim_value)
);
CREATE TABLE IF NOT EXISTS connection_activity_buckets (
    bucket_start_ms INTEGER PRIMARY KEY,
    connections INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS connection_traffic_cursors (
    conn_id TEXT PRIMARY KEY,
    last_upload INTEGER NOT NULL DEFAULT 0,
    last_download INTEGER NOT NULL DEFAULT 0,
    last_seen_ms INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS connection_close_markers (
    conn_id TEXT PRIMARY KEY,
    closed_at_ms INTEGER NOT NULL
);
INSERT OR IGNORE INTO traffic_collector_state (id, last_ts_ms, total_upload, total_download, total_connections)
VALUES (1, 0, 0, 0, 0);
"#;

#[derive(Debug, Clone, Deserialize)]
pub struct SnapshotRequest {
    #[serde(default = "default_dim")]
    pub dimension: String,
    #[serde(default = "default_window")]
    pub window: String,
    #[serde(default = "default_limit")]
    pub limit: usize,
    #[serde(default = "default_sort")]
    pub sort: String,
    #[serde(default = "default_desc")]
    pub descending: bool,
}

fn default_dim() -> String {
    "outbound".to_string()
}
fn default_window() -> String {
    "30m".to_string()
}
fn default_limit() -> usize {
    10
}
fn default_sort() -> String {
    "download".to_string()
}
fn default_desc() -> bool {
    true
}

impl Default for SnapshotRequest {
    fn default() -> Self {
        Self {
            dimension: default_dim(),
            window: default_window(),
            limit: default_limit(),
            sort: default_sort(),
            descending: default_desc(),
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TopItem {
    pub value: String,
    pub upload: i64,
    pub download: i64,
    pub connections: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TopSection {
    pub data: Vec<TopItem>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TrafficBucket {
    pub start: i64,
    pub end: i64,
    pub upload: i64,
    pub download: i64,
    pub samples: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TrafficSection {
    pub upload: i64,
    pub download: i64,
    pub range_start: i64,
    pub range_end: i64,
    pub bucket_millis: i64,
    pub sample_count: i64,
    pub buckets: Vec<TrafficBucket>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SummarySection {
    pub total_connections: i64,
    pub window_connections: i64,
    pub total_upload: i64,
    pub total_download: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct HistorySnapshot {
    pub top: TopSection,
    pub traffic: TrafficSection,
    pub summary: SummarySection,
}

pub fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

pub fn open_history_db(path: &Path) -> Result<Connection> {
    if let Some(parent) = path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }
    let conn = Connection::open(path)
        .map_err(|e| format!("open history db {} failed: {e}", path.display()))?;
    let _ = conn.pragma_update(None, "journal_mode", "WAL");
    let _ = conn.pragma_update(None, "busy_timeout", 5000);
    conn.execute_batch(DDL)
        .map_err(|e| format!("init clashapi history schema failed: {e}"))?;
    Ok(conn)
}

pub fn init_tables(db_path: &Path) -> Result<()> {
    let _ = open_history_db(db_path)?;
    Ok(())
}

pub fn clear_tables(db_path: &Path) -> Result<()> {
    let conn = open_history_db(db_path)?;
    conn.execute_batch(
        "DELETE FROM traffic_samples;
         DELETE FROM traffic_dimension_buckets;
         DELETE FROM connection_activity_buckets;
         DELETE FROM connection_traffic_cursors;
         DELETE FROM connection_close_markers;
         UPDATE traffic_collector_state
         SET last_ts_ms = 0, total_upload = 0, total_download = 0, total_connections = 0
         WHERE id = 1;",
    )
    .map_err(|e| format!("clear clashapi history failed: {e}"))?;
    Ok(())
}

#[derive(Debug, Clone, Serialize, Deserialize, Default)]
pub struct PruneStats {
    pub deleted_samples: usize,
    pub deleted_dimension_buckets: usize,
    pub deleted_activity_buckets: usize,
    pub deleted_cursors: usize,
    pub deleted_close_markers: usize,
}

pub fn record_sample(
    db_path: &Path,
    ts_ms: i64,
    upload_delta: i64,
    download_delta: i64,
    active_connections: i64,
    dimensions: &[(&str, &str, i64, i64, i64)],
) -> Result<()> {
    let mut conn = open_history_db(db_path)?;
    let tx = conn
        .transaction()
        .map_err(|e| format!("begin history tx failed: {e}"))?;
    let up = upload_delta.max(0);
    let down = download_delta.max(0);
    let conns = active_connections.max(0);
    let bucket = (ts_ms / 60_000) * 60_000;

    tx.execute(
        "INSERT OR REPLACE INTO traffic_samples (ts_ms, upload_bytes, download_bytes) VALUES (?1, ?2, ?3)",
        params![ts_ms, up, down],
    )
    .map_err(|e| format!("insert traffic_sample failed: {e}"))?;

    tx.execute(
        "UPDATE traffic_collector_state
         SET last_ts_ms = ?1,
             total_upload = total_upload + ?2,
             total_download = total_download + ?3,
             total_connections = MAX(total_connections, ?4)
         WHERE id = 1",
        params![ts_ms, up, down, conns],
    )
    .map_err(|e| format!("update traffic_collector_state failed: {e}"))?;

    tx.execute(
        "INSERT INTO connection_activity_buckets (bucket_start_ms, connections)
         VALUES (?1, ?2)
         ON CONFLICT(bucket_start_ms) DO UPDATE SET connections = MAX(connections, excluded.connections)",
        params![bucket, conns],
    )
    .map_err(|e| format!("upsert connection_activity_buckets failed: {e}"))?;

    for (dim, val, d_up, d_down, d_conn) in dimensions {
        let label = if val.trim().is_empty() { "--" } else { val.trim() };
        tx.execute(
            "INSERT INTO traffic_dimension_buckets (bucket_start_ms, dimension, dim_value, upload_bytes, download_bytes, connections)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(bucket_start_ms, dimension, dim_value) DO UPDATE SET
               upload_bytes = upload_bytes + excluded.upload_bytes,
               download_bytes = download_bytes + excluded.download_bytes,
               connections = MAX(connections, excluded.connections)",
            params![bucket, dim, label, (*d_up).max(0), (*d_down).max(0), (*d_conn).max(0)],
        )
        .map_err(|e| format!("upsert traffic_dimension_buckets failed: {e}"))?;
    }
    tx.commit()
        .map_err(|e| format!("commit history tx failed: {e}"))?;
    Ok(())
}

pub fn prune_older_than(db_path: &Path, max_age_ms: i64) -> Result<PruneStats> {
    let mut conn = open_history_db(db_path)?;
    let cutoff = now_ms().saturating_sub(max_age_ms.max(60_000));
    let tx = conn
        .transaction()
        .map_err(|e| format!("begin prune tx failed: {e}"))?;
    let deleted_samples = tx
        .execute("DELETE FROM traffic_samples WHERE ts_ms < ?1", params![cutoff])
        .map_err(|e| format!("prune traffic_samples failed: {e}"))?;
    let deleted_dimension_buckets = tx
        .execute(
            "DELETE FROM traffic_dimension_buckets WHERE bucket_start_ms < ?1",
            params![cutoff],
        )
        .map_err(|e| format!("prune traffic_dimension_buckets failed: {e}"))?;
    let deleted_activity_buckets = tx
        .execute(
            "DELETE FROM connection_activity_buckets WHERE bucket_start_ms < ?1",
            params![cutoff],
        )
        .map_err(|e| format!("prune connection_activity_buckets failed: {e}"))?;
    let deleted_cursors = tx
        .execute(
            "DELETE FROM connection_traffic_cursors WHERE last_seen_ms < ?1",
            params![cutoff],
        )
        .map_err(|e| format!("prune connection_traffic_cursors failed: {e}"))?;
    let deleted_close_markers = tx
        .execute(
            "DELETE FROM connection_close_markers WHERE closed_at_ms < ?1",
            params![cutoff],
        )
        .map_err(|e| format!("prune connection_close_markers failed: {e}"))?;
    tx.commit()
        .map_err(|e| format!("commit prune tx failed: {e}"))?;
    Ok(PruneStats {
        deleted_samples,
        deleted_dimension_buckets,
        deleted_activity_buckets,
        deleted_cursors,
        deleted_close_markers,
    })
}

pub fn parse_window_ms(window: &str) -> (i64, i64) {
    match window.trim().to_ascii_lowercase().as_str() {
        "5m" => (5 * 60_000, 10_000),
        "15m" => (15 * 60_000, 30_000),
        "30m" => (30 * 60_000, 60_000),
        "1h" => (3_600_000, 120_000),
        "6h" => (6 * 3_600_000, 600_000),
        "12h" => (12 * 3_600_000, 1_800_000),
        "24h" | "1d" => (24 * 3_600_000, 3_600_000),
        "7d" => (7 * 24 * 3_600_000, 6 * 3_600_000),
        "30d" => (30 * 24 * 3_600_000, 24 * 3_600_000),
        _ => (30 * 60_000, 60_000),
    }
}

pub fn query_snapshot(db_path: &Path, req: &SnapshotRequest) -> Result<HistorySnapshot> {
    let conn = open_history_db(db_path)?;
    let now = now_ms();
    let (span_ms, bucket_ms) = parse_window_ms(&req.window);
    let range_end = now;
    let range_start = (now - span_ms).max(0);
    let limit = req.limit.clamp(1, 100) as i64;

    let (total_upload, total_download, total_connections): (i64, i64, i64) = conn
        .query_row(
            "SELECT total_upload, total_download, total_connections FROM traffic_collector_state WHERE id = 1",
            [],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        )
        .optional()
        .map_err(|e| format!("query summary state failed: {e}"))?
        .unwrap_or((0, 0, 0));

    let window_connections: i64 = conn
        .query_row(
            "SELECT COALESCE(SUM(connections), 0) FROM connection_activity_buckets WHERE bucket_start_ms >= ?1",
            params![range_start],
            |r| r.get(0),
        )
        .unwrap_or(0);

    let mut stmt = conn
        .prepare(
            "SELECT (ts_ms / ?2) * ?2 AS bstart,
                    COALESCE(SUM(upload_bytes), 0),
                    COALESCE(SUM(download_bytes), 0),
                    COUNT(*)
             FROM traffic_samples
             WHERE ts_ms >= ?1 AND ts_ms <= ?3
             GROUP BY bstart
             ORDER BY bstart ASC",
        )
        .map_err(|e| format!("prepare buckets query failed: {e}"))?;

    let mut buckets = Vec::new();
    let mut win_up = 0i64;
    let mut win_down = 0i64;
    let mut sample_count = 0i64;
    let rows = stmt
        .query_map(params![range_start, bucket_ms, range_end], |r| {
            let start: i64 = r.get(0)?;
            let upload: i64 = r.get(1)?;
            let download: i64 = r.get(2)?;
            let samples: i64 = r.get(3)?;
            Ok(TrafficBucket {
                start,
                end: start + bucket_ms,
                upload,
                download,
                samples,
            })
        })
        .map_err(|e| format!("query buckets failed: {e}"))?;
    for row in rows.flatten() {
        win_up += row.upload;
        win_down += row.download;
        sample_count += row.samples;
        buckets.push(row);
    }

    let order_col = match req.sort.trim().to_ascii_lowercase().as_str() {
        "upload" => "up_sum",
        "total" | "traffic" => "(up_sum + down_sum)",
        "connections" => "conn_sum",
        _ => "down_sum",
    };
    let dir = if req.descending { "DESC" } else { "ASC" };
    let sql = format!(
        "SELECT dim_value,
                COALESCE(SUM(upload_bytes), 0) AS up_sum,
                COALESCE(SUM(download_bytes), 0) AS down_sum,
                COALESCE(SUM(connections), 0) AS conn_sum
         FROM traffic_dimension_buckets
         WHERE dimension = ?1 AND bucket_start_ms >= ?2
         GROUP BY dim_value
         ORDER BY {order_col} {dir}
         LIMIT ?3"
    );
    let mut top_stmt = conn
        .prepare(&sql)
        .map_err(|e| format!("prepare top query failed: {e}"))?;
    let mut top_data = Vec::new();
    let top_rows = top_stmt
        .query_map(params![req.dimension, range_start, limit], |r| {
            Ok(TopItem {
                value: r.get(0)?,
                upload: r.get(1)?,
                download: r.get(2)?,
                connections: r.get(3)?,
            })
        })
        .map_err(|e| format!("query top failed: {e}"))?;
    for row in top_rows.flatten() {
        top_data.push(row);
    }

    Ok(HistorySnapshot {
        top: TopSection { data: top_data },
        traffic: TrafficSection {
            upload: win_up,
            download: win_down,
            range_start,
            range_end,
            bucket_millis: bucket_ms,
            sample_count,
            buckets,
        },
        summary: SummarySection {
            total_connections,
            window_connections,
            total_upload,
            total_download,
        },
    })
}

pub fn handle_cli(db_path: &Path, args: &[String]) -> Result<()> {
    let sub = args.first().map(|s| s.as_str()).unwrap_or("init");
    match sub {
        "init" => init_tables(db_path),
        "clear" => clear_tables(db_path),
        "summary" | "history" | "top" | "snapshot" => {
            let req = SnapshotRequest {
                dimension: args.get(1).cloned().unwrap_or_else(default_dim),
                window: args.get(2).cloned().unwrap_or_else(default_window),
                ..SnapshotRequest::default()
            };
            let snap = query_snapshot(db_path, &req)?;
            let out = serde_json::to_string(&snap)
                .map_err(|e| format!("serialize snapshot failed: {e}"))?;
            println!("{out}");
            Ok(())
        }
        _ => init_tables(db_path),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn records_and_queries_v274_history_snapshot() {
        let path = std::env::temp_dir().join(format!("boxctl-hist-{}.db", now_ms()));
        let ts = now_ms();
        record_sample(
            &path,
            ts,
            1024,
            4096,
            12,
            &[("outbound", "PROXY-HK", 1024, 4096, 5)],
        )
        .unwrap();
        let snap = query_snapshot(&path, &SnapshotRequest::default()).unwrap();
        assert_eq!(snap.summary.total_upload, 1024);
        assert_eq!(snap.summary.total_download, 4096);
        assert_eq!(snap.top.data.len(), 1);
        assert_eq!(snap.top.data[0].value, "PROXY-HK");
        clear_tables(&path).unwrap();
        let cleared = query_snapshot(&path, &SnapshotRequest::default()).unwrap();
        assert_eq!(cleared.summary.total_download, 0);
        let _ = std::fs::remove_file(&path);
    }

    #[test]
    fn prunes_expired_history_rows_preserving_recent() {
        let path = std::env::temp_dir().join(format!("boxctl-prune-{}.db", now_ms()));
        let now = now_ms();
        let old_ts = now - 10 * 24 * 3_600_000;
        record_sample(
            &path,
            old_ts,
            500,
            1500,
            2,
            &[("outbound", "OLD-NODE", 500, 1500, 2)],
        )
        .unwrap();
        record_sample(
            &path,
            now,
            800,
            2400,
            4,
            &[("outbound", "NEW-NODE", 800, 2400, 4)],
        )
        .unwrap();
        let stats = prune_older_than(&path, 7 * 24 * 3_600_000).unwrap();
        assert_eq!(stats.deleted_samples, 1);
        assert_eq!(stats.deleted_dimension_buckets, 1);
        let snap = query_snapshot(&path, &SnapshotRequest::default()).unwrap();
        assert_eq!(snap.top.data.len(), 1);
        assert_eq!(snap.top.data[0].value, "NEW-NODE");
        let _ = std::fs::remove_file(&path);
    }
}
