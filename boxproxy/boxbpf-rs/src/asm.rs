//! Hand-assembled eBPF socket-filter bytecode matching BoxProxy v274 `boxbpf` semantics.
//! Supports 3-tier packet read fallback: Direct -> skb_load_bytes -> LD_ABS.

use crate::bpf_abi::*;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PacketReadMode {
    Direct,
    SkbLoadBytes,
    LdAbs,
}

impl PacketReadMode {
    pub const ALL: [Self; 3] = [Self::Direct, Self::SkbLoadBytes, Self::LdAbs];
}

pub fn assemble_cidr4_matcher(lpm_fd: i32, cfg_fd: i32, mode: PacketReadMode) -> Vec<BpfInsn> {
    let mut p = Vec::with_capacity(48);
    p.push(BpfInsn::mov64_reg(BPF_REG_6, BPF_REG_1));
    p.push(BpfInsn::st_mem(BPF_W, BPF_REG_10, -4, 0));
    p.extend_from_slice(&BpfInsn::ld_map_fd(BPF_REG_1, cfg_fd));
    p.push(BpfInsn::mov64_reg(BPF_REG_2, BPF_REG_10));
    p.push(BpfInsn::alu64_imm(BPF_ADD, BPF_REG_2, -4));
    p.push(BpfInsn::call(BPF_FUNC_MAP_LOOKUP_ELEM));
    let j_no_cfg = p.len();
    p.push(BpfInsn::jmp_imm(BPF_JEQ, BPF_REG_0, 0, 0));
    p.push(BpfInsn::ldx_mem(BPF_W, BPF_REG_1, BPF_REG_0, 4));
    let j_cfg_off = p.len();
    p.push(BpfInsn::jmp_imm(BPF_JEQ, BPF_REG_1, 0, 0));

    let mut fail_jumps = vec![j_no_cfg, j_cfg_off];
    match mode {
        PacketReadMode::Direct => {
            p.push(BpfInsn::ldx_mem(BPF_W, BPF_REG_7, BPF_REG_6, SKB_OFF_DATA));
            p.push(BpfInsn::ldx_mem(BPF_W, BPF_REG_8, BPF_REG_6, SKB_OFF_DATA_END));
            p.push(BpfInsn::mov64_reg(BPF_REG_1, BPF_REG_7));
            p.push(BpfInsn::alu64_imm(BPF_ADD, BPF_REG_1, 20));
            fail_jumps.push(p.len());
            p.push(BpfInsn::jmp_reg(BPF_JGT, BPF_REG_1, BPF_REG_8, 0));
            p.push(BpfInsn::ldx_mem(BPF_B, BPF_REG_1, BPF_REG_7, 0));
            p.push(BpfInsn::alu32_imm(BPF_RSH, BPF_REG_1, 4));
            fail_jumps.push(p.len());
            p.push(BpfInsn::jmp_imm(BPF_JNE, BPF_REG_1, 4, 0));
            p.push(BpfInsn::ldx_mem(BPF_W, BPF_REG_1, BPF_REG_7, 16));
            p.push(BpfInsn::stx_mem(BPF_W, BPF_REG_10, BPF_REG_1, -12));
        }
        PacketReadMode::SkbLoadBytes => {
            p.push(BpfInsn::mov64_reg(BPF_REG_1, BPF_REG_6));
            p.push(BpfInsn::mov64_imm(BPF_REG_2, 0));
            p.push(BpfInsn::mov64_reg(BPF_REG_3, BPF_REG_10));
            p.push(BpfInsn::alu64_imm(BPF_ADD, BPF_REG_3, -32));
            p.push(BpfInsn::mov64_imm(BPF_REG_4, 20));
            p.push(BpfInsn::call(BPF_FUNC_SKB_LOAD_BYTES));
            fail_jumps.push(p.len());
            p.push(BpfInsn::jmp_imm(BPF_JNE, BPF_REG_0, 0, 0));
            p.push(BpfInsn::ldx_mem(BPF_B, BPF_REG_1, BPF_REG_10, -32));
            p.push(BpfInsn::alu32_imm(BPF_RSH, BPF_REG_1, 4));
            fail_jumps.push(p.len());
            p.push(BpfInsn::jmp_imm(BPF_JNE, BPF_REG_1, 4, 0));
            p.push(BpfInsn::ldx_mem(BPF_W, BPF_REG_1, BPF_REG_10, -16));
            p.push(BpfInsn::stx_mem(BPF_W, BPF_REG_10, BPF_REG_1, -12));
        }
        PacketReadMode::LdAbs => {
            p.push(BpfInsn::mov64_reg(BPF_REG_6, BPF_REG_6));
            p.push(BpfInsn::ld_abs(BPF_B, 0));
            p.push(BpfInsn::alu32_imm(BPF_RSH, BPF_REG_0, 4));
            fail_jumps.push(p.len());
            p.push(BpfInsn::jmp_imm(BPF_JNE, BPF_REG_0, 4, 0));
            p.push(BpfInsn::ld_abs(BPF_W, 16));
            p.push(BpfInsn::new(0xd4, BPF_REG_0, 0, 0, 32));
            p.push(BpfInsn::stx_mem(BPF_W, BPF_REG_10, BPF_REG_0, -12));
        }
    }

    p.push(BpfInsn::st_mem(BPF_W, BPF_REG_10, -16, 32));
    p.extend_from_slice(&BpfInsn::ld_map_fd(BPF_REG_1, lpm_fd));
    p.push(BpfInsn::mov64_reg(BPF_REG_2, BPF_REG_10));
    p.push(BpfInsn::alu64_imm(BPF_ADD, BPF_REG_2, -16));
    p.push(BpfInsn::call(BPF_FUNC_MAP_LOOKUP_ELEM));
    fail_jumps.push(p.len());
    p.push(BpfInsn::jmp_imm(BPF_JEQ, BPF_REG_0, 0, 0));
    p.push(BpfInsn::mov64_imm(BPF_REG_0, 1));
    p.push(BpfInsn::exit());

    let ret0_idx = p.len();
    p.push(BpfInsn::mov64_imm(BPF_REG_0, 0));
    p.push(BpfInsn::exit());

    for j in fail_jumps {
        p[j].off = (ret0_idx - j - 1) as i16;
    }
    p
}

pub fn assemble_cidr6_matcher(lpm_fd: i32, cfg_fd: i32, mode: PacketReadMode) -> Vec<BpfInsn> {
    let mut p = Vec::with_capacity(64);
    p.push(BpfInsn::mov64_reg(BPF_REG_6, BPF_REG_1));
    p.push(BpfInsn::st_mem(BPF_W, BPF_REG_10, -4, 0));
    p.extend_from_slice(&BpfInsn::ld_map_fd(BPF_REG_1, cfg_fd));
    p.push(BpfInsn::mov64_reg(BPF_REG_2, BPF_REG_10));
    p.push(BpfInsn::alu64_imm(BPF_ADD, BPF_REG_2, -4));
    p.push(BpfInsn::call(BPF_FUNC_MAP_LOOKUP_ELEM));
    let mut fail_jumps = vec![p.len()];
    p.push(BpfInsn::jmp_imm(BPF_JEQ, BPF_REG_0, 0, 0));
    p.push(BpfInsn::ldx_mem(BPF_W, BPF_REG_1, BPF_REG_0, 8));
    fail_jumps.push(p.len());
    p.push(BpfInsn::jmp_imm(BPF_JEQ, BPF_REG_1, 0, 0));

    match mode {
        PacketReadMode::Direct => {
            p.push(BpfInsn::ldx_mem(BPF_W, BPF_REG_7, BPF_REG_6, SKB_OFF_DATA));
            p.push(BpfInsn::ldx_mem(BPF_W, BPF_REG_8, BPF_REG_6, SKB_OFF_DATA_END));
            p.push(BpfInsn::mov64_reg(BPF_REG_1, BPF_REG_7));
            p.push(BpfInsn::alu64_imm(BPF_ADD, BPF_REG_1, 40));
            fail_jumps.push(p.len());
            p.push(BpfInsn::jmp_reg(BPF_JGT, BPF_REG_1, BPF_REG_8, 0));
            p.push(BpfInsn::ldx_mem(BPF_B, BPF_REG_1, BPF_REG_7, 0));
            p.push(BpfInsn::alu32_imm(BPF_RSH, BPF_REG_1, 4));
            fail_jumps.push(p.len());
            p.push(BpfInsn::jmp_imm(BPF_JNE, BPF_REG_1, 6, 0));
            for i in 0..4 {
                let off = 24 + (i * 4) as i16;
                p.push(BpfInsn::ldx_mem(BPF_W, BPF_REG_1, BPF_REG_7, off));
                p.push(BpfInsn::stx_mem(BPF_W, BPF_REG_10, BPF_REG_1, -24 + (i * 4) as i16));
            }
        }
        PacketReadMode::SkbLoadBytes => {
            p.push(BpfInsn::mov64_reg(BPF_REG_1, BPF_REG_6));
            p.push(BpfInsn::mov64_imm(BPF_REG_2, 0));
            p.push(BpfInsn::mov64_reg(BPF_REG_3, BPF_REG_10));
            p.push(BpfInsn::alu64_imm(BPF_ADD, BPF_REG_3, -64));
            p.push(BpfInsn::mov64_imm(BPF_REG_4, 40));
            p.push(BpfInsn::call(BPF_FUNC_SKB_LOAD_BYTES));
            fail_jumps.push(p.len());
            p.push(BpfInsn::jmp_imm(BPF_JNE, BPF_REG_0, 0, 0));
            p.push(BpfInsn::ldx_mem(BPF_B, BPF_REG_1, BPF_REG_10, -64));
            p.push(BpfInsn::alu32_imm(BPF_RSH, BPF_REG_1, 4));
            fail_jumps.push(p.len());
            p.push(BpfInsn::jmp_imm(BPF_JNE, BPF_REG_1, 6, 0));
            for i in 0..4 {
                p.push(BpfInsn::ldx_mem(BPF_W, BPF_REG_1, BPF_REG_10, -40 + (i * 4) as i16));
                p.push(BpfInsn::stx_mem(BPF_W, BPF_REG_10, BPF_REG_1, -24 + (i * 4) as i16));
            }
        }
        PacketReadMode::LdAbs => {
            p.push(BpfInsn::ld_abs(BPF_B, 0));
            p.push(BpfInsn::alu32_imm(BPF_RSH, BPF_REG_0, 4));
            fail_jumps.push(p.len());
            p.push(BpfInsn::jmp_imm(BPF_JNE, BPF_REG_0, 6, 0));
            for i in 0..4 {
                p.push(BpfInsn::ld_abs(BPF_W, 24 + i * 4));
                p.push(BpfInsn::new(0xd4, BPF_REG_0, 0, 0, 32));
                p.push(BpfInsn::stx_mem(BPF_W, BPF_REG_10, BPF_REG_0, -24 + (i * 4) as i16));
            }
        }
    }

    p.push(BpfInsn::st_mem(BPF_W, BPF_REG_10, -28, 128));
    p.extend_from_slice(&BpfInsn::ld_map_fd(BPF_REG_1, lpm_fd));
    p.push(BpfInsn::mov64_reg(BPF_REG_2, BPF_REG_10));
    p.push(BpfInsn::alu64_imm(BPF_ADD, BPF_REG_2, -28));
    p.push(BpfInsn::call(BPF_FUNC_MAP_LOOKUP_ELEM));
    fail_jumps.push(p.len());
    p.push(BpfInsn::jmp_imm(BPF_JEQ, BPF_REG_0, 0, 0));
    p.push(BpfInsn::mov64_imm(BPF_REG_0, 1));
    p.push(BpfInsn::exit());

    let ret0_idx = p.len();
    p.push(BpfInsn::mov64_imm(BPF_REG_0, 0));
    p.push(BpfInsn::exit());

    for j in fail_jumps {
        p[j].off = (ret0_idx - j - 1) as i16;
    }
    p
}

pub fn assemble_uid_matcher(uid_map_fd: i32, cfg_fd: i32, force_mode: bool) -> Vec<BpfInsn> {
    let mut p = Vec::with_capacity(32);
    p.push(BpfInsn::mov64_reg(BPF_REG_6, BPF_REG_1));
    p.push(BpfInsn::st_mem(BPF_W, BPF_REG_10, -4, 0));
    p.extend_from_slice(&BpfInsn::ld_map_fd(BPF_REG_1, cfg_fd));
    p.push(BpfInsn::mov64_reg(BPF_REG_2, BPF_REG_10));
    p.push(BpfInsn::alu64_imm(BPF_ADD, BPF_REG_2, -4));
    p.push(BpfInsn::call(BPF_FUNC_MAP_LOOKUP_ELEM));
    let j_no_cfg = p.len();
    p.push(BpfInsn::jmp_imm(BPF_JEQ, BPF_REG_0, 0, 0));
    let cfg_off = if force_mode { 12 } else { 0 };
    p.push(BpfInsn::ldx_mem(BPF_W, BPF_REG_7, BPF_REG_0, cfg_off));
    let j_disabled = p.len();
    p.push(BpfInsn::jmp_imm(BPF_JEQ, BPF_REG_7, 0, 0));

    p.push(BpfInsn::mov64_reg(BPF_REG_1, BPF_REG_6));
    p.push(BpfInsn::call(BPF_FUNC_GET_SOCKET_UID));
    p.push(BpfInsn::stx_mem(BPF_W, BPF_REG_10, BPF_REG_0, -8));
    p.extend_from_slice(&BpfInsn::ld_map_fd(BPF_REG_1, uid_map_fd));
    p.push(BpfInsn::mov64_reg(BPF_REG_2, BPF_REG_10));
    p.push(BpfInsn::alu64_imm(BPF_ADD, BPF_REG_2, -8));
    p.push(BpfInsn::call(BPF_FUNC_MAP_LOOKUP_ELEM));

    if force_mode {
        let j_miss = p.len();
        p.push(BpfInsn::jmp_imm(BPF_JEQ, BPF_REG_0, 0, 0));
        p.push(BpfInsn::mov64_imm(BPF_REG_0, 1));
        p.push(BpfInsn::exit());
        let ret0 = p.len();
        p.push(BpfInsn::mov64_imm(BPF_REG_0, 0));
        p.push(BpfInsn::exit());
        for j in [j_no_cfg, j_disabled, j_miss] {
            p[j].off = (ret0 - j - 1) as i16;
        }
    } else {
        let j_whitelist = p.len();
        p.push(BpfInsn::jmp_imm(BPF_JEQ, BPF_REG_7, 2, 0));
        let j_bl_miss = p.len();
        p.push(BpfInsn::jmp_imm(BPF_JEQ, BPF_REG_0, 0, 0));
        p.push(BpfInsn::mov64_imm(BPF_REG_0, 1));
        p.push(BpfInsn::exit());

        let wl_idx = p.len();
        let j_wl_hit = p.len();
        p.push(BpfInsn::jmp_imm(BPF_JNE, BPF_REG_0, 0, 0));
        p.push(BpfInsn::mov64_imm(BPF_REG_0, 1));
        p.push(BpfInsn::exit());

        let ret0 = p.len();
        p.push(BpfInsn::mov64_imm(BPF_REG_0, 0));
        p.push(BpfInsn::exit());

        p[j_whitelist].off = (wl_idx - j_whitelist - 1) as i16;
        for j in [j_no_cfg, j_disabled, j_bl_miss, j_wl_hit] {
            p[j].off = (ret0 - j - 1) as i16;
        }
    }
    p
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cidr4_all_three_fallback_modes_assemble_valid_exits() {
        for mode in PacketReadMode::ALL {
            let insns = assemble_cidr4_matcher(3, 4, mode);
            assert!(insns.len() >= 18);
            assert_eq!(insns.last().unwrap().code, BPF_JMP | BPF_EXIT);
        }
    }

    #[test]
    fn cidr6_all_three_fallback_modes_assemble_valid_exits() {
        for mode in PacketReadMode::ALL {
            let insns = assemble_cidr6_matcher(3, 4, mode);
            assert!(insns.len() >= 24);
            assert_eq!(insns.last().unwrap().code, BPF_JMP | BPF_EXIT);
        }
    }

    #[test]
    fn uid_matchers_assemble_cleanly() {
        let force = assemble_uid_matcher(5, 6, true);
        let app = assemble_uid_matcher(5, 6, false);
        assert!(force.len() >= 16);
        assert!(app.len() > force.len());
    }
}
