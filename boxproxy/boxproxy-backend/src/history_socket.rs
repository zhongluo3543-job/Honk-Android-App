//! Unix Domain Socket (`clashapi-history.sock`) + WebSocket (`/api/v1/ws/clash-history`)
//! streaming server matching BoxProxy v274 `xu0.java` / `zu0.java` / `wu0.a()` / `yt0.java`.

use crate::state::BackendState;
use axum::{
    extract::{
        ws::{Message, WebSocket, WebSocketUpgrade},
        Query, State,
    },
    response::IntoResponse,
};
use boxctl::clashapi_history::{query_snapshot, SnapshotRequest};
use serde::Deserialize;
use std::sync::Arc;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::UnixListener;

pub fn spawn_history_unix_socket(state: Arc<BackendState>) {
    tokio::spawn(async move {
        let sock_path = state.history_sock_path();
        if let Some(parent) = sock_path.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let _ = std::fs::remove_file(&sock_path);
        let Ok(listener) = UnixListener::bind(&sock_path) else {
            return;
        };
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(&sock_path, std::fs::Permissions::from_mode(0o666));
        }

        loop {
            let Ok((stream, _)) = listener.accept().await else {
                tokio::time::sleep(std::time::Duration::from_millis(200)).await;
                continue;
            };
            let st = state.clone();
            tokio::spawn(async move {
                let (read_half, mut write_half) = stream.into_split();
                let mut reader = BufReader::new(read_half);
                let mut first_line = String::new();
                if reader.read_line(&mut first_line).await.is_err() {
                    return;
                }
                let req: SnapshotRequest =
                    serde_json::from_str(first_line.trim()).unwrap_or_default();

                let mut interval = tokio::time::interval(std::time::Duration::from_secs(2));
                loop {
                    interval.tick().await;
                    let db = st.db_path();
                    let req_cl = req.clone();
                    let payload = tokio::task::spawn_blocking(move || match query_snapshot(&db, &req_cl) {
                        Ok(snap) => serde_json::to_string(&snap).unwrap_or_else(|_| "{}".into()),
                        Err(err) => serde_json::json!({ "error": err }).to_string(),
                    })
                    .await
                    .unwrap_or_else(|e| serde_json::json!({ "error": format!("query task failed: {e}") }).to_string());
                    if write_half.write_all(payload.as_bytes()).await.is_err()
                        || write_half.write_all(b"\n").await.is_err()
                        || write_half.flush().await.is_err()
                    {
                        break;
                    }
                }
            });
        }
    });
}

#[derive(Debug, Deserialize)]
pub struct HistoryWsQuery {
    pub dimension: Option<String>,
    pub window: Option<String>,
    pub limit: Option<usize>,
    pub sort: Option<String>,
    pub descending: Option<bool>,
}

pub async fn ws_clash_history(
    State(state): State<Arc<BackendState>>,
    Query(q): Query<HistoryWsQuery>,
    ws: WebSocketUpgrade,
) -> impl IntoResponse {
    let req = SnapshotRequest {
        dimension: q.dimension.unwrap_or_else(|| "outbound".into()),
        window: q.window.unwrap_or_else(|| "30m".into()),
        limit: q.limit.unwrap_or(10),
        sort: q.sort.unwrap_or_else(|| "download".into()),
        descending: q.descending.unwrap_or(true),
    };
    ws.on_upgrade(move |socket| serve_history_ws(socket, state, req))
}

async fn serve_history_ws(mut socket: WebSocket, state: Arc<BackendState>, req: SnapshotRequest) {
    let mut interval = tokio::time::interval(std::time::Duration::from_secs(2));
    loop {
        interval.tick().await;
        let db = state.db_path();
        let req_cl = req.clone();
        let payload = tokio::task::spawn_blocking(move || match query_snapshot(&db, &req_cl) {
            Ok(snap) => serde_json::to_string(&snap).unwrap_or_else(|_| "{}".into()),
            Err(err) => serde_json::json!({ "error": err }).to_string(),
        })
        .await
        .unwrap_or_else(|e| serde_json::json!({ "error": format!("query task failed: {e}") }).to_string());
        if socket.send(Message::Text(payload.into())).await.is_err() {
            break;
        }
    }
}
