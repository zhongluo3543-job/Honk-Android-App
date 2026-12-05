//! Raw Linux `<linux/bpf.h>` UAPI definitions and `SYS_bpf` syscall wrappers.
//! Pure Rust — zero C files, zero libbpf dependency.

#![allow(dead_code)]

use std::ffi::CString;
use std::io;
use std::mem;
use std::path::Path;

pub const BPF_MAP_CREATE: libc::c_int = 0;
pub const BPF_MAP_LOOKUP_ELEM: libc::c_int = 1;
pub const BPF_MAP_UPDATE_ELEM: libc::c_int = 2;
pub const BPF_MAP_DELETE_ELEM: libc::c_int = 3;
pub const BPF_PROG_LOAD: libc::c_int = 5;
pub const BPF_OBJ_PIN: libc::c_int = 6;
pub const BPF_OBJ_GET: libc::c_int = 7;

pub const BPF_MAP_TYPE_HASH: u32 = 1;
pub const BPF_MAP_TYPE_ARRAY: u32 = 2;
pub const BPF_MAP_TYPE_LPM_TRIE: u32 = 11;

pub const BPF_PROG_TYPE_SOCKET_FILTER: u32 = 1;

pub const BPF_F_NO_PREALLOC: u32 = 1 << 0;
pub const BPF_ANY: u64 = 0;

pub const BPF_LD: u8 = 0x00;
pub const BPF_LDX: u8 = 0x01;
pub const BPF_ST: u8 = 0x02;
pub const BPF_STX: u8 = 0x03;
pub const BPF_ALU: u8 = 0x04;
pub const BPF_JMP: u8 = 0x05;
pub const BPF_ALU64: u8 = 0x07;

pub const BPF_W: u8 = 0x00;
pub const BPF_H: u8 = 0x08;
pub const BPF_B: u8 = 0x10;
pub const BPF_DW: u8 = 0x18;

pub const BPF_IMM: u8 = 0x00;
pub const BPF_ABS: u8 = 0x20;
pub const BPF_MEM: u8 = 0x60;

pub const BPF_K: u8 = 0x00;
pub const BPF_X: u8 = 0x08;

pub const BPF_ADD: u8 = 0x00;
pub const BPF_AND: u8 = 0x50;
pub const BPF_RSH: u8 = 0x70;
pub const BPF_MOV: u8 = 0xb0;
pub const BPF_JA: u8 = 0x00;
pub const BPF_JEQ: u8 = 0x10;
pub const BPF_JGT: u8 = 0x20;
pub const BPF_JNE: u8 = 0x50;
pub const BPF_CALL: u8 = 0x80;
pub const BPF_EXIT: u8 = 0x90;

pub const BPF_PSEUDO_MAP_FD: u8 = 1;

pub const BPF_FUNC_MAP_LOOKUP_ELEM: i32 = 1;
pub const BPF_FUNC_SKB_LOAD_BYTES: i32 = 26;
pub const BPF_FUNC_GET_SOCKET_UID: i32 = 47;

pub const SKB_OFF_DATA: i16 = 76;
pub const SKB_OFF_DATA_END: i16 = 80;

pub const BPF_REG_0: u8 = 0;
pub const BPF_REG_1: u8 = 1;
pub const BPF_REG_2: u8 = 2;
pub const BPF_REG_3: u8 = 3;
pub const BPF_REG_4: u8 = 4;
pub const BPF_REG_6: u8 = 6;
pub const BPF_REG_7: u8 = 7;
pub const BPF_REG_8: u8 = 8;
pub const BPF_REG_10: u8 = 10;

#[repr(C)]
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct BpfInsn {
    pub code: u8,
    pub dst_src: u8,
    pub off: i16,
    pub imm: i32,
}

impl BpfInsn {
    #[inline]
    pub const fn new(code: u8, dst: u8, src: u8, off: i16, imm: i32) -> Self {
        Self {
            code,
            dst_src: (dst & 0x0f) | ((src & 0x0f) << 4),
            off,
            imm,
        }
    }
    #[inline]
    pub const fn mov64_imm(dst: u8, imm: i32) -> Self {
        Self::new(BPF_ALU64 | BPF_MOV | BPF_K, dst, 0, 0, imm)
    }
    #[inline]
    pub const fn mov64_reg(dst: u8, src: u8) -> Self {
        Self::new(BPF_ALU64 | BPF_MOV | BPF_X, dst, src, 0, 0)
    }
    #[inline]
    pub const fn alu64_imm(op: u8, dst: u8, imm: i32) -> Self {
        Self::new(BPF_ALU64 | op | BPF_K, dst, 0, 0, imm)
    }
    #[inline]
    pub const fn alu32_imm(op: u8, dst: u8, imm: i32) -> Self {
        Self::new(BPF_ALU | op | BPF_K, dst, 0, 0, imm)
    }
    #[inline]
    pub const fn ldx_mem(size: u8, dst: u8, src: u8, off: i16) -> Self {
        Self::new(BPF_LDX | size | BPF_MEM, dst, src, off, 0)
    }
    #[inline]
    pub const fn stx_mem(size: u8, dst: u8, src: u8, off: i16) -> Self {
        Self::new(BPF_STX | size | BPF_MEM, dst, src, off, 0)
    }
    #[inline]
    pub const fn st_mem(size: u8, dst: u8, off: i16, imm: i32) -> Self {
        Self::new(BPF_ST | size | BPF_MEM, dst, 0, off, imm)
    }
    #[inline]
    pub const fn ld_abs(size: u8, imm: i32) -> Self {
        Self::new(BPF_LD | size | BPF_ABS, 0, 0, 0, imm)
    }
    #[inline]
    pub const fn jmp_imm(op: u8, dst: u8, imm: i32, off: i16) -> Self {
        Self::new(BPF_JMP | op | BPF_K, dst, 0, off, imm)
    }
    #[inline]
    pub const fn jmp_reg(op: u8, dst: u8, src: u8, off: i16) -> Self {
        Self::new(BPF_JMP | op | BPF_X, dst, src, off, 0)
    }
    #[inline]
    pub const fn jmp_a(off: i16) -> Self {
        Self::new(BPF_JMP | BPF_JA, 0, 0, off, 0)
    }
    #[inline]
    pub const fn call(func_id: i32) -> Self {
        Self::new(BPF_JMP | BPF_CALL, 0, 0, 0, func_id)
    }
    #[inline]
    pub const fn exit() -> Self {
        Self::new(BPF_JMP | BPF_EXIT, 0, 0, 0, 0)
    }
    #[inline]
    pub const fn ld_map_fd(dst: u8, fd: i32) -> [Self; 2] {
        [
            Self::new(BPF_LD | BPF_DW | BPF_IMM, dst, BPF_PSEUDO_MAP_FD, 0, fd),
            Self::new(0, 0, 0, 0, 0),
        ]
    }
}

#[repr(C)]
#[derive(Clone, Copy)]
pub struct BpfMapCreateAttr {
    pub map_type: u32,
    pub key_size: u32,
    pub value_size: u32,
    pub max_entries: u32,
    pub map_flags: u32,
    pub inner_map_fd: u32,
    pub numa_node: u32,
    pub map_name: [u8; 16],
}

#[repr(C)]
#[derive(Clone, Copy)]
pub struct BpfMapElemAttr {
    pub map_fd: u32,
    pub _pad: u32,
    pub key: u64,
    pub value_or_next: u64,
    pub flags: u64,
}

#[repr(C)]
#[derive(Clone, Copy)]
pub struct BpfProgLoadAttr {
    pub prog_type: u32,
    pub insn_cnt: u32,
    pub insns: u64,
    pub license: u64,
    pub log_level: u32,
    pub log_size: u32,
    pub log_buf: u64,
    pub kern_version: u32,
    pub prog_flags: u32,
    pub prog_name: [u8; 16],
    pub prog_ifindex: u32,
    pub expected_attach_type: u32,
}

#[repr(C)]
#[derive(Clone, Copy)]
pub struct BpfObjAttr {
    pub pathname: u64,
    pub bpf_fd: u32,
    pub file_flags: u32,
}

#[repr(C)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Lpm4Key {
    pub prefixlen: u32,
    pub data: [u8; 4],
}

#[repr(C)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Lpm6Key {
    pub prefixlen: u32,
    pub data: [u8; 16],
}

#[repr(C)]
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct RuntimeCfg {
    pub app_mode: u32,
    pub cidr4_enabled: u32,
    pub cidr6_enabled: u32,
    pub force_enabled: u32,
}

#[inline]
unsafe fn sys_bpf(cmd: libc::c_int, attr: *mut libc::c_void, size: u32) -> io::Result<i32> {
    let rc = libc::syscall(libc::SYS_bpf, cmd, attr, size as libc::c_uint);
    if rc < 0 {
        Err(io::Error::last_os_error())
    } else {
        Ok(rc as i32)
    }
}

pub fn make_obj_name(name: &str) -> [u8; 16] {
    let mut out = [0u8; 16];
    let bytes = name.as_bytes();
    let n = bytes.len().min(15);
    out[..n].copy_from_slice(&bytes[..n]);
    out
}

pub fn map_create(
    map_type: u32,
    key_size: u32,
    value_size: u32,
    max_entries: u32,
    map_flags: u32,
    name: &str,
) -> io::Result<OwnedFd> {
    let mut attr = BpfMapCreateAttr {
        map_type,
        key_size,
        value_size,
        max_entries,
        map_flags,
        inner_map_fd: 0,
        numa_node: 0,
        map_name: make_obj_name(name),
    };
    let fd = unsafe {
        sys_bpf(
            BPF_MAP_CREATE,
            (&mut attr as *mut BpfMapCreateAttr).cast(),
            mem::size_of::<BpfMapCreateAttr>() as u32,
        )?
    };
    Ok(OwnedFd(fd))
}

pub fn map_update_elem<K, V>(map_fd: i32, key: &K, val: &V) -> io::Result<()> {
    let mut attr = BpfMapElemAttr {
        map_fd: map_fd as u32,
        _pad: 0,
        key: (key as *const K) as u64,
        value_or_next: (val as *const V) as u64,
        flags: BPF_ANY,
    };
    unsafe {
        sys_bpf(
            BPF_MAP_UPDATE_ELEM,
            (&mut attr as *mut BpfMapElemAttr).cast(),
            mem::size_of::<BpfMapElemAttr>() as u32,
        )?;
    }
    Ok(())
}

pub fn prog_load(
    prog_type: u32,
    insns: &[BpfInsn],
    name: &str,
) -> Result<OwnedFd, (io::Error, String)> {
    let license = CString::new("GPL").unwrap();
    let mut log_buf = vec![0u8; 65536];
    let mut attr = BpfProgLoadAttr {
        prog_type,
        insn_cnt: insns.len() as u32,
        insns: insns.as_ptr() as u64,
        license: license.as_ptr() as u64,
        log_level: 1,
        log_size: log_buf.len() as u32,
        log_buf: log_buf.as_mut_ptr() as u64,
        kern_version: 0,
        prog_flags: 0,
        prog_name: make_obj_name(name),
        prog_ifindex: 0,
        expected_attach_type: 0,
    };
    let res = unsafe {
        sys_bpf(
            BPF_PROG_LOAD,
            (&mut attr as *mut BpfProgLoadAttr).cast(),
            mem::size_of::<BpfProgLoadAttr>() as u32,
        )
    };
    match res {
        Ok(fd) => Ok(OwnedFd(fd)),
        Err(err) => {
            let nul = log_buf.iter().position(|&b| b == 0).unwrap_or(log_buf.len());
            let log = String::from_utf8_lossy(&log_buf[..nul]).trim().to_string();
            Err((err, log))
        }
    }
}

pub fn obj_pin(fd: i32, path: &Path) -> io::Result<()> {
    let _ = std::fs::remove_file(path);
    let cpath = CString::new(path.to_string_lossy().as_bytes())
        .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "invalid pin path"))?;
    let mut attr = BpfObjAttr {
        pathname: cpath.as_ptr() as u64,
        bpf_fd: fd as u32,
        file_flags: 0,
    };
    unsafe {
        sys_bpf(
            BPF_OBJ_PIN,
            (&mut attr as *mut BpfObjAttr).cast(),
            mem::size_of::<BpfObjAttr>() as u32,
        )?;
    }
    Ok(())
}

pub struct OwnedFd(pub i32);

impl OwnedFd {
    pub fn raw(&self) -> i32 {
        self.0
    }
}

impl Drop for OwnedFd {
    fn drop(&mut self) {
        if self.0 >= 0 {
            unsafe {
                libc::close(self.0);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn uapi_struct_sizes_match_linux_kernel() {
        assert_eq!(mem::size_of::<BpfInsn>(), 8);
        assert_eq!(mem::size_of::<Lpm4Key>(), 8);
        assert_eq!(mem::size_of::<Lpm6Key>(), 20);
        assert_eq!(mem::size_of::<RuntimeCfg>(), 16);
    }
}
