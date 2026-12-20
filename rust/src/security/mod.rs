use sha2::{Digest, Sha256};
use std::fs::File;
use std::io::{self, Read};

pub fn is_safe_relative(entry: &str) -> Result<(), &'static str> {
    if entry.contains('\0') {
        return Err("null byte in path");
    }
    if entry.starts_with('/') || entry.starts_with('\\') {
        return Err("absolute paths not permitted");
    }
    for segment in entry.split(['/', '\\']) {
        if segment == ".." {
            return Err("parent directory traversal blocked");
        }
    }
    Ok(())
}

pub fn sha256_bytes(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    hex::encode(hasher.finalize())
}

pub fn verify_file_sha256(path: &str, expected_hex: &str) -> io::Result<bool> {
    let mut file = File::open(path)?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 16 * 1024];
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 { break; }
        hasher.update(&buf[..n]);
    }
    let actual = hex::encode(hasher.finalize());
    Ok(constant_time_eq(&actual, &expected_hex.trim().to_ascii_lowercase()))
}

pub fn constant_time_eq(a: &str, b: &str) -> bool {
    if a.len() != b.len() { return false; }
    let mut diff = 0u8;
    for (x, y) in a.bytes().zip(b.bytes()) {
        diff |= x ^ y;
    }
    diff == 0
}
