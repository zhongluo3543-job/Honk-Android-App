//! BoxProxy v274 pure-Rust runtime controller library & CLI (`boxctl`).

pub mod atomic_file;
pub mod clashapi_history;
pub mod cli;
pub mod config;
pub mod control;
pub mod core_config;
pub mod db;
pub mod exec;
pub mod logger;
pub mod monitor;
pub mod platform;
pub mod resource;
pub mod rules;
pub mod service;
pub mod service_control;

pub type Result<T> = std::result::Result<T, String>;

pub fn run_args(args: Vec<String>) -> Result<()> {
    if args.iter().any(|arg| arg == "--version" || arg == "-V") {
        cli::print_version();
        return Ok(());
    }
    let parsed = cli::parse_args(args)?;
    let paths = config::BoxPaths::new(parsed.home, parsed.overrides.db_path.clone())?;
    let cfg = config::Config::load(paths, parsed.overrides)?;
    let runner = exec::Runner::new(parsed.dry_run, parsed.verbose);

    match parsed.command {
        cli::Command::Up => control::up(&cfg, &runner),
        cli::Command::Boot => control::boot(&cfg, &runner),
        cli::Command::Down => control::down(&cfg, &runner),
        cli::Command::Restart => control::restart(&cfg, &runner),
        cli::Command::Status => control::status(&cfg, &runner),
        cli::Command::Service(cli::ServiceCommand::Start) => {
            control::with_operation_lock(&cfg, || service::start(&cfg, &runner))
        }
        cli::Command::Service(cli::ServiceCommand::Stop) => {
            control::with_operation_lock(&cfg, || service::stop(&cfg, &runner))
        }
        cli::Command::Service(cli::ServiceCommand::Restart) => {
            control::with_operation_lock(&cfg, || {
                service::stop(&cfg, &runner)?;
                service::start(&cfg, &runner)
            })
        }
        cli::Command::Service(cli::ServiceCommand::Status) => service::status(&cfg, &runner),
        cli::Command::Mode(cli::ModeCommand::Apply) => {
            control::with_operation_lock(&cfg, || rules::apply(&cfg, &runner))
        }
        cli::Command::Mode(cli::ModeCommand::Clear) => {
            control::with_operation_lock(&cfg, || rules::clear(&cfg, &runner))
        }
        cli::Command::Mode(cli::ModeCommand::Renew) => {
            control::with_operation_lock(&cfg, || rules::renew(&cfg, &runner))
        }
        cli::Command::Config(cli::ConfigCommand::Sync) => {
            control::with_operation_lock(&cfg, || core_config::sync(&cfg))
        }
        cli::Command::Resource(cli::ResourceCommand::Apply) => {
            control::with_operation_lock(&cfg, || resource::apply_current(&cfg, &runner))
        }
        cli::Command::Cnip(cli::CnipCommand::Reload) => {
            control::with_operation_lock(&cfg, || rules::reload_cn_ipset(&cfg, &runner))
        }
        cli::Command::Monitor => monitor::run(&cfg, &runner),
        cli::Command::MonitorStop => monitor::stop(&cfg, &runner),
        cli::Command::MonitorRestart => monitor::restart(&cfg, &runner),
        cli::Command::MonitorStatus => monitor::status(&cfg),
        cli::Command::Wifi(cli::WifiCommand::Apply) => monitor::apply_wifi_policy(&cfg, &runner),
        cli::Command::ServiceControl(cli::ServiceControlCommand::Apply(path)) => {
            let bytes = std::fs::read(&path)
                .map_err(|err| format!("read Service Control settings {} failed: {err}", path.display()))?;
            let settings = serde_json::from_slice::<service_control::ServiceControlSettings>(&bytes)
                .map_err(|err| format!("parse Service Control settings {} failed: {err}", path.display()))?;
            service_control::save_settings(&cfg, &settings)?;
            // Reconcile the current Wi-Fi state against the newly saved policy,
            // even when the connection itself did not change.
            let _ = std::fs::remove_file(cfg.paths.state.join("last_wifi_state"));
            // Start/stop the independent supervisor according to the newly
            // persisted policy; it is intentionally not tied to core state.
            monitor::run(&cfg, &runner)
        }
        cli::Command::ServiceControl(cli::ServiceControlCommand::Event(event)) => {
            let desired = service_control::dispatch_event(&cfg, &runner, event)?;
            println!("service control intent: {desired:?}");
            Ok(())
        }
        cli::Command::ServiceControl(cli::ServiceControlCommand::Status) => {
            service_control::status(&cfg, &runner)?;
            monitor::status(&cfg)
        }
        cli::Command::Clashapi(args) => clashapi_history::handle_cli(&cfg.paths.db, &args),
    }
}
