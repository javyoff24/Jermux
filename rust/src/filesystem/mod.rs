use crate::security::is_safe_relative;
use std::path::{Path, PathBuf};

pub fn join_safe(base: &Path, relative: &str) -> Result<PathBuf, &'static str> {
    is_safe_relative(relative)?;
    Ok(base.join(relative))
}
