//! Jermux native core library (Rust).
//!
//! Provides POSIX PTY management, signal delivery, path-traversal guards,
//! SHA-256 verification, and JNI bindings for the Android Kotlin host.

pub mod ffi;
pub mod filesystem;
pub mod linux;
pub mod networking;
pub mod package;
pub mod process;
pub mod pty;
pub mod security;
pub mod terminal;

pub const VERSION: &str = env!("CARGO_PKG_VERSION");

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::Path;

    #[test]
    fn blocks_path_traversal() {
        let base = Path::new("/tmp/jermux_root");
        assert!(security::is_safe_relative("../../etc/passwd").is_err());
        assert!(security::is_safe_relative("usr/bin/python3").is_ok());
        assert!(filesystem::join_safe(base, "../escape").is_err());
    }

    #[test]
    fn verifies_sha256_digest() {
        let digest = security::sha256_bytes(b"jermux");
        assert_eq!(digest.len(), 64);
        assert!(security::constant_time_eq(&digest, &digest));
    }

    #[test]
    fn validates_terminal_dimensions() {
        assert_eq!(terminal::clamp_dimensions(0, 0), (24, 80));
        assert_eq!(terminal::clamp_dimensions(40, 120), (40, 120));
    }
}
