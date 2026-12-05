//! Pure-Rust implementation of BoxProxy v274 `boxbpf` eBPF pin/loader utility.
//! Manages the exact 20 pinned BPF objects under `/sys/fs/bpf/box/`.

pub mod asm;
pub mod bpf_abi;
pub mod config;

use asm::{assemble_cidr4_matcher, assemble_cidr6_matcher, assemble_uid_matcher, PacketReadMode};
use bpf_abi::*;
use config::{parse_config_file, BoxBpfConfig};
use std::fs;
use std::path::{Path, PathBuf};

pub const BPF_ROOT: &str = "/sys/fs/bpf/box";

pub const ALL_20_PINS: [&str; 20] = [
    "box_cidr_out4",
    "box_cidr_pre4",
    "box_cidr_out6",
    "box_cidr_pre6",
    "box_force_out4",
    "box_force_out6",
    "box_uid_out4",
    "box_uid_out6",
    "box_cidr4_lpm",
    "box_cidr6_lpm",
    "box_force_uid_set",
    "box_app_uid_set",
    "box_runtime_cfg",
    "box_probe_cidr4",
    "box_probe_cidr6",
    "box_probe_force4",
    "box_probe_uid4",
    "box_probe_lpm4",
    "box_probe_lpm6",
    "box_probe_cfg",
];

fn pin_path(name: &str) -> PathBuf {
    Path::new(BPF_ROOT).join(name)
}

fn ensure_bpffs_dir() -> Result<(), String> {
    fs::create_dir_all(BPF_ROOT)
        .map_err(|e| format!("failed to prepare bpffs dir {BPF_ROOT}: {e}"))
}

fn load_with_fallback<F>(name: &str, mut builder: F) -> Result<OwnedFd, String>
where
    F: FnMut(PacketReadMode) -> Vec<BpfInsn>,
{
    let mut last_err = String::new();
    for mode in PacketReadMode::ALL {
        let insns = builder(mode);
        match prog_load(BPF_PROG_TYPE_SOCKET_FILTER, &insns, name) {
            Ok(fd) => return Ok(fd),
            Err((e, log)) => {
                last_err = format!("{name} ({mode:?}): {e} | {log}");
            }
        }
    }
    Err(last_err)
}

pub fn probe(ipv6: bool) -> Result<(), String> {
    ensure_bpffs_dir()?;
    let lpm4 = map_create(BPF_MAP_TYPE_LPM_TRIE, 8, 4, 16, BPF_F_NO_PREALLOC, "box_probe_lpm4")
        .map_err(|e| format!("lpm4 probe failed: {e}"))?;
    let cfg = map_create(BPF_MAP_TYPE_ARRAY, 4, 16, 1, 0, "box_probe_cfg")
        .map_err(|e| format!("cfg probe failed: {e}"))?;
    let p4 = load_with_fallback("box_probe_cidr4", |m| {
        assemble_cidr4_matcher(lpm4.raw(), cfg.raw(), m)
    })?;
    obj_pin(p4.raw(), &pin_path("box_probe_cidr4")).map_err(|e| format!("pin probe4 failed: {e}"))?;
    let _ = fs::remove_file(pin_path("box_probe_cidr4"));

    if ipv6 {
        let lpm6 = map_create(BPF_MAP_TYPE_LPM_TRIE, 20, 4, 16, BPF_F_NO_PREALLOC, "box_probe_lpm6")
            .map_err(|e| format!("lpm6 probe failed: {e}"))?;
        let p6 = load_with_fallback("box_probe_cidr6", |m| {
            assemble_cidr6_matcher(lpm6.raw(), cfg.raw(), m)
        })?;
        obj_pin(p6.raw(), &pin_path("box_probe_cidr6"))
            .map_err(|e| format!("pin probe6 failed: {e}"))?;
        let _ = fs::remove_file(pin_path("box_probe_cidr6"));
    }
    Ok(())
}

pub fn apply_config(path: &Path) -> Result<(), String> {
    let cfg = parse_config_file(path)?;
    apply_runtime(&cfg)
}

pub fn apply_runtime(cfg: &BoxBpfConfig) -> Result<(), String> {
    ensure_bpffs_dir()?;
    let lpm4_max = (cfg.cidr4.len() as u32).clamp(64, 65536);
    let lpm6_max = (cfg.cidr6.len() as u32).clamp(64, 65536);
    let force_max = (cfg.force_uids.len() as u32).clamp(64, 8192);
    let app_max = (cfg.app_uids.len() as u32).clamp(64, 8192);

    let lpm4 = map_create(BPF_MAP_TYPE_LPM_TRIE, 8, 4, lpm4_max, BPF_F_NO_PREALLOC, "box_cidr4_lpm")
        .map_err(|e| format!("create box_cidr4_lpm: {e}"))?;
    let lpm6 = map_create(BPF_MAP_TYPE_LPM_TRIE, 20, 4, lpm6_max, BPF_F_NO_PREALLOC, "box_cidr6_lpm")
        .map_err(|e| format!("create box_cidr6_lpm: {e}"))?;
    let force_map = map_create(BPF_MAP_TYPE_HASH, 4, 4, force_max, BPF_F_NO_PREALLOC, "box_force_uid_set")
        .map_err(|e| format!("create box_force_uid_set: {e}"))?;
    let app_map = map_create(BPF_MAP_TYPE_HASH, 4, 4, app_max, BPF_F_NO_PREALLOC, "box_app_uid_set")
        .map_err(|e| format!("create box_app_uid_set: {e}"))?;
    let cfg_map = map_create(BPF_MAP_TYPE_ARRAY, 4, 16, 1, 0, "box_runtime_cfg")
        .map_err(|e| format!("create box_runtime_cfg: {e}"))?;

    let one: u32 = 1;
    for k in &cfg.cidr4 {
        let _ = map_update_elem(lpm4.raw(), k, &one);
    }
    for k in &cfg.cidr6 {
        let _ = map_update_elem(lpm6.raw(), k, &one);
    }
    for u in &cfg.force_uids {
        let _ = map_update_elem(force_map.raw(), u, &one);
    }
    for u in &cfg.app_uids {
        let _ = map_update_elem(app_map.raw(), u, &one);
    }

    let zero: u32 = 0;
    let runtime = RuntimeCfg {
        app_mode: cfg.app_mode,
        cidr4_enabled: if cfg.cidr4.is_empty() { 0 } else { 1 },
        cidr6_enabled: if cfg.ipv6 && !cfg.cidr6.is_empty() { 1 } else { 0 },
        force_enabled: if cfg.force_uids.is_empty() { 0 } else { 1 },
    };
    map_update_elem(cfg_map.raw(), &zero, &runtime)
        .map_err(|e| format!("update box_runtime_cfg: {e}"))?;

    for (name, fd) in [
        ("box_cidr4_lpm", lpm4.raw()),
        ("box_cidr6_lpm", lpm6.raw()),
        ("box_force_uid_set", force_map.raw()),
        ("box_app_uid_set", app_map.raw()),
        ("box_runtime_cfg", cfg_map.raw()),
    ] {
        obj_pin(fd, &pin_path(name)).map_err(|e| format!("pin {name}: {e}"))?;
    }

    let cidr_out4 = load_with_fallback("box_cidr_out4", |m| {
        assemble_cidr4_matcher(lpm4.raw(), cfg_map.raw(), m)
    })?;
    let cidr_pre4 = load_with_fallback("box_cidr_pre4", |m| {
        assemble_cidr4_matcher(lpm4.raw(), cfg_map.raw(), m)
    })?;
    let force_out4 = prog_load(
        BPF_PROG_TYPE_SOCKET_FILTER,
        &assemble_uid_matcher(force_map.raw(), cfg_map.raw(), true),
        "box_force_out4",
    )
    .map_err(|(e, log)| format!("box_force_out4: {e} | {log}"))?;
    let uid_out4 = prog_load(
        BPF_PROG_TYPE_SOCKET_FILTER,
        &assemble_uid_matcher(app_map.raw(), cfg_map.raw(), false),
        "box_uid_out4",
    )
    .map_err(|(e, log)| format!("box_uid_out4: {e} | {log}"))?;

    for (name, fd) in [
        ("box_cidr_out4", cidr_out4.raw()),
        ("box_cidr_pre4", cidr_pre4.raw()),
        ("box_force_out4", force_out4.raw()),
        ("box_uid_out4", uid_out4.raw()),
    ] {
        obj_pin(fd, &pin_path(name)).map_err(|e| format!("pin {name}: {e}"))?;
    }

    if cfg.ipv6 {
        let cidr_out6 = load_with_fallback("box_cidr_out6", |m| {
            assemble_cidr6_matcher(lpm6.raw(), cfg_map.raw(), m)
        })?;
        let cidr_pre6 = load_with_fallback("box_cidr_pre6", |m| {
            assemble_cidr6_matcher(lpm6.raw(), cfg_map.raw(), m)
        })?;
        let force_out6 = prog_load(
            BPF_PROG_TYPE_SOCKET_FILTER,
            &assemble_uid_matcher(force_map.raw(), cfg_map.raw(), true),
            "box_force_out6",
        )
        .map_err(|(e, log)| format!("box_force_out6: {e} | {log}"))?;
        let uid_out6 = prog_load(
            BPF_PROG_TYPE_SOCKET_FILTER,
            &assemble_uid_matcher(app_map.raw(), cfg_map.raw(), false),
            "box_uid_out6",
        )
        .map_err(|(e, log)| format!("box_uid_out6: {e} | {log}"))?;

        for (name, fd) in [
            ("box_cidr_out6", cidr_out6.raw()),
            ("box_cidr_pre6", cidr_pre6.raw()),
            ("box_force_out6", force_out6.raw()),
            ("box_uid_out6", uid_out6.raw()),
        ] {
            obj_pin(fd, &pin_path(name)).map_err(|e| format!("pin {name}: {e}"))?;
        }
    }
    Ok(())
}

pub fn clear_pins() -> Result<(), String> {
    for name in ALL_20_PINS {
        let _ = fs::remove_file(pin_path(name));
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exact_20_pins_registered() {
        assert_eq!(ALL_20_PINS.len(), 20);
        assert!(ALL_20_PINS.contains(&"box_runtime_cfg"));
        assert!(ALL_20_PINS.contains(&"box_cidr6_lpm"));
    }
}
