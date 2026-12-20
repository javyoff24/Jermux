use std::ffi::CString;
use std::io;

pub struct PtyHandle {
    pub master_fd: i32,
    pub child_pid: i32,
}

#[cfg(unix)]
pub fn spawn_pty(shell: &str, working_dir: &str, rows: u16, cols: u16) -> io::Result<PtyHandle> {
    let ws = libc::winsize {
        ws_row: rows,
        ws_col: cols,
        ws_xpixel: 0,
        ws_ypixel: 0,
    };

    // Portable POSIX PTY setup works on Android Bionic API 24+ (forkpty is missing before API 30).
    let master_fd = unsafe { libc::posix_openpt(libc::O_RDWR | libc::O_NOCTTY | libc::O_CLOEXEC) };
    if master_fd < 0 {
        return Err(io::Error::last_os_error());
    }
    if unsafe { libc::grantpt(master_fd) } != 0 || unsafe { libc::unlockpt(master_fd) } != 0 {
        let err = io::Error::last_os_error();
        unsafe { libc::close(master_fd) };
        return Err(err);
    }

    let mut slave_path_buf = [0 as libc::c_char; 128];
    if unsafe { libc::ptsname_r(master_fd, slave_path_buf.as_mut_ptr(), slave_path_buf.len()) } != 0 {
        let err = io::Error::last_os_error();
        unsafe { libc::close(master_fd) };
        return Err(err);
    }

    let pid = unsafe { libc::fork() };
    if pid < 0 {
        let err = io::Error::last_os_error();
        unsafe { libc::close(master_fd) };
        return Err(err);
    }
    if pid == 0 {
        unsafe {
            libc::close(master_fd);
            libc::setsid();
        }
        let slave_fd = unsafe { libc::open(slave_path_buf.as_ptr(), libc::O_RDWR) };
        if slave_fd < 0 {
            unsafe { libc::_exit(126) };
        }
        unsafe {
            libc::ioctl(slave_fd, libc::TIOCSCTTY as _, 0);
            libc::ioctl(slave_fd, libc::TIOCSWINSZ as _, &ws);
            libc::dup2(slave_fd, 0);
            libc::dup2(slave_fd, 1);
            libc::dup2(slave_fd, 2);
            if slave_fd > 2 {
                libc::close(slave_fd);
            }
        }
        if let Ok(cdir) = CString::new(working_dir) {
            unsafe { libc::chdir(cdir.as_ptr()) };
        }
        if let (Ok(k), Ok(v)) = (CString::new("TERM"), CString::new("xterm-256color")) {
            unsafe { libc::setenv(k.as_ptr(), v.as_ptr(), 1) };
        }
        let cshell = CString::new(shell).unwrap_or_else(|_| CString::new("/system/bin/sh").unwrap());
        let args = [cshell.as_ptr(), std::ptr::null()];
        unsafe {
            libc::execv(cshell.as_ptr(), args.as_ptr());
            libc::_exit(127);
        }
    }
    let _ = unsafe { libc::ioctl(master_fd, libc::TIOCSWINSZ as _, &ws) };
    Ok(PtyHandle { master_fd, child_pid: pid })
}

#[cfg(unix)]
pub fn resize_pty(master_fd: i32, rows: u16, cols: u16) -> io::Result<()> {
    let ws = libc::winsize {
        ws_row: rows,
        ws_col: cols,
        ws_xpixel: 0,
        ws_ypixel: 0,
    };
    let rc = unsafe { libc::ioctl(master_fd, libc::TIOCSWINSZ as _, &ws) };
    if rc == 0 { Ok(()) } else { Err(io::Error::last_os_error()) }
}

#[cfg(unix)]
pub fn close_pty(master_fd: i32) -> io::Result<()> {
    let rc = unsafe { libc::close(master_fd) };
    if rc == 0 { Ok(()) } else { Err(io::Error::last_os_error()) }
}
