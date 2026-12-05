//! Parser for BoxProxy `boxbpf` runtime config file (`--config FILE`).

use crate::bpf_abi::{Lpm4Key, Lpm6Key};
use std::fs;
use std::net::{Ipv4Addr, Ipv6Addr};
use std::path::Path;

#[derive(Debug, Default, Clone)]
pub struct BoxBpfConfig {
    pub ipv6: bool,
    pub app_mode: u32,
    pub cidr4: Vec<Lpm4Key>,
    pub cidr6: Vec<Lpm6Key>,
    pub force_uids: Vec<u32>,
    pub app_uids: Vec<u32>,
}

pub fn parse_config_file(path: &Path) -> Result<BoxBpfConfig, String> {
    let raw = fs::read_to_string(path)
        .map_err(|e| format!("failed to read boxbpf config {}: {e}", path.display()))?;
    parse_config_str(&raw)
}

pub fn parse_config_str(raw: &str) -> Result<BoxBpfConfig, String> {
    let mut cfg = BoxBpfConfig::default();
    for line in raw.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        let mut parts = trimmed.splitn(2, |c: char| c == '=' || c.is_whitespace());
        let key = parts.next().unwrap_or("").trim().to_ascii_lowercase();
        let val = parts.next().unwrap_or("").trim();
        match key.as_str() {
            "ipv6" => cfg.ipv6 = matches!(val, "1" | "true" | "yes" | "enable"),
            "app_mode" | "mode" => {
                cfg.app_mode = match val.to_ascii_lowercase().as_str() {
                    "blacklist" | "black" | "1" => 1,
                    "whitelist" | "white" | "2" => 2,
                    _ => 0,
                };
            }
            "cidr4" | "v4" => {
                if let Some(k) = parse_cidr4(val) {
                    cfg.cidr4.push(k);
                }
            }
            "cidr6" | "v6" => {
                if let Some(k) = parse_cidr6(val) {
                    cfg.cidr6.push(k);
                }
            }
            "force_uid" | "force" => {
                if let Ok(uid) = val.parse::<u32>() {
                    cfg.force_uids.push(uid);
                }
            }
            "app_uid" | "uid" => {
                if let Ok(uid) = val.parse::<u32>() {
                    cfg.app_uids.push(uid);
                }
            }
            _ => {}
        }
    }
    Ok(cfg)
}

pub fn parse_cidr4(s: &str) -> Option<Lpm4Key> {
    let (ip_s, plen_s) = match s.split_once('/') {
        Some((a, b)) => (a.trim(), b.trim()),
        None => (s.trim(), "32"),
    };
    let ip: Ipv4Addr = ip_s.parse().ok()?;
    let plen: u32 = plen_s.parse().ok()?;
    if plen > 32 {
        return None;
    }
    let mask = if plen == 0 { 0u32 } else { !0u32 << (32 - plen) };
    let masked = u32::from(ip) & mask;
    Some(Lpm4Key {
        prefixlen: plen,
        data: masked.to_be_bytes(),
    })
}

pub fn parse_cidr6(s: &str) -> Option<Lpm6Key> {
    let (ip_s, plen_s) = match s.split_once('/') {
        Some((a, b)) => (a.trim(), b.trim()),
        None => (s.trim(), "128"),
    };
    let ip: Ipv6Addr = ip_s.parse().ok()?;
    let plen: u32 = plen_s.parse().ok()?;
    if plen > 128 {
        return None;
    }
    let mask = if plen == 0 {
        0u128
    } else {
        !0u128 << (128 - plen)
    };
    let masked = u128::from(ip) & mask;
    Some(Lpm6Key {
        prefixlen: plen,
        data: masked.to_be_bytes(),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_cidr_and_uid_config() {
        let cfg = parse_config_str(
            r#"
            ipv6=1
            app_mode=blacklist
            cidr4=10.1.2.3/8
            cidr6=fe80::1/10
            force_uid=10240
            app_uid=10123
            "#,
        )
        .unwrap();
        assert!(cfg.ipv6);
        assert_eq!(cfg.app_mode, 1);
        assert_eq!(cfg.cidr4[0].data, [10, 0, 0, 0]);
        assert_eq!(cfg.cidr4[0].prefixlen, 8);
        assert_eq!(cfg.cidr6[0].prefixlen, 10);
        assert_eq!(cfg.force_uids, vec![10240]);
        assert_eq!(cfg.app_uids, vec![10123]);
    }
}
