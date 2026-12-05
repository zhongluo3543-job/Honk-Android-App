//! BoxProxy Honk Managed Pure-Rust Backend Process (`boxproxyd`).
//!
//! Spawned exclusively by the Android frontend (`com.boxproxy.honk`) as a managed child
//! process from `<nativeLibraryDir>/libboxproxyd.so` (Android 10-17 W^X `apk_data_file`
//! compliant), communicating over an ephemeral loopback port (`127.0.0.1:0`) secured by a
//! per-session CSPRNG Bearer token delivered via the stdout `BOXPROXYD_READY` handshake.

use boxproxy_backend::state::BackendConfig;
use std::env;
use std::io::Write;
use std::net::SocketAddr;
use std::path::PathBuf;

#[tokio::main]
async fn main() {
    let args: Vec<String> = env::args().skip(1).collect();
    if args.iter().any(|a| a == "-h" || a == "--help") {
        println!(
            "boxproxyd — BoxProxy Honk Managed Pure-Rust Backend\n\
             Usage:\n  \
             boxproxyd [--home PATH] [--listen 127.0.0.1:0] [--token SECRET] [--mode embedded-daemon] [--print-ready]"
        );
        return;
    }

    let mut home = PathBuf::from(
        env::var("BOX_HOME").unwrap_or_else(|_| "/data/user/0/com.boxproxy.honk/files/box".into()),
    );
    let mut listen: SocketAddr = "127.0.0.1:0".parse().unwrap();
    let mut token: Option<String> = env::var("BOX_BACKEND_TOKEN").ok();
    let mut mode = String::from("embedded-daemon");
    let mut print_ready = false;

    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--home" => {
                if let Some(v) = args.get(i + 1) {
                    home = PathBuf::from(v);
                    i += 1;
                }
            }
            "--listen" => {
                if let Some(v) = args.get(i + 1) {
                    if let Ok(addr) = v.parse() {
                        listen = addr;
                    }
                    i += 1;
                }
            }
            "--token" => {
                if let Some(v) = args.get(i + 1) {
                    token = Some(v.clone());
                    i += 1;
                }
            }
            "--mode" => {
                if let Some(v) = args.get(i + 1) {
                    mode = v.clone();
                    i += 1;
                }
            }
            "--print-ready" => print_ready = true,
            _ => {}
        }
        i += 1;
    }

    let _ = std::fs::create_dir_all(&home);
    let token = token.unwrap_or_else(BackendConfig::generate_token);
    let cfg = BackendConfig {
        home: home.clone(),
        bind_addr: listen,
        token,
        mode: mode.clone(),
    };

    match boxproxy_backend::start_backend(cfg).await {
        Ok(handle) => {
            let url = format!("http://{}", handle.addr);
            if print_ready {
                println!("BOXPROXYD_READY {url} {}", handle.token);
                let _ = std::io::stdout().flush();
            } else {
                println!(
                    "boxproxyd listening on {url} (BOX_HOME={}, mode={mode})",
                    home.display()
                );
                let _ = std::io::stdout().flush();
            }
            wait_shutdown().await;
        }
        Err(e) => {
            eprintln!("boxproxyd startup failed: {e}");
            std::process::exit(1);
        }
    }
}

async fn wait_shutdown() {
    #[cfg(unix)]
    {
        use tokio::signal::unix::{signal, SignalKind};
        let mut sigterm = signal(SignalKind::terminate()).ok();
        tokio::select! {
            _ = tokio::signal::ctrl_c() => {}
            _ = async {
                if let Some(ref mut s) = sigterm {
                    s.recv().await;
                } else {
                    std::future::pending::<()>().await;
                }
            } => {}
        }
    }
    #[cfg(not(unix))]
    {
        let _ = tokio::signal::ctrl_c().await;
    }
}
