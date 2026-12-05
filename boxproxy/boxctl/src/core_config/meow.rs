//! Meow (meow-rs) core runtime config sync (Mihomo-compatible YAML format).

use super::util::write_atomic_runtime_config;
use crate::config::Config;
use crate::Result;
use std::fs;

pub(super) fn sync_meow(config: &Config) -> Result<()> {
    let source = config.source_config_path();
    let content = fs::read_to_string(source)
        .map_err(|e| format!("read meow config {} failed: {e}", source.display()))?;
    write_atomic_runtime_config(source, config.runtime_config_path(), &content)?;
    Ok(())
}
