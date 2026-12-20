use crate::{process, pty, security, VERSION};
use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jstring, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

#[no_mangle]
pub extern "system" fn Java_com_example_core_process_NativeBridge_nativeGetVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    env.new_string(format!("jermux_core {VERSION}"))
        .expect("Failed to allocate JNI string")
        .into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_example_core_process_NativeBridge_nativeCreatePty(
    mut env: JNIEnv,
    _class: JClass,
    shell_path: JString,
    working_dir: JString,
    rows: jint,
    cols: jint,
) -> jint {
    let shell: String = match env.get_string(&shell_path) {
        Ok(s) => s.into(),
        Err(_) => return -1,
    };
    let cwd: String = match env.get_string(&working_dir) {
        Ok(s) => s.into(),
        Err(_) => return -1,
    };
    match pty::spawn_pty(&shell, &cwd, rows.max(1) as u16, cols.max(1) as u16) {
        Ok(handle) => handle.master_fd,
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_core_process_NativeBridge_nativeResizePty(
    _env: JNIEnv,
    _class: JClass,
    master_fd: jint,
    rows: jint,
    cols: jint,
) -> jboolean {
    if pty::resize_pty(master_fd, rows.max(1) as u16, cols.max(1) as u16).is_ok() {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_core_process_NativeBridge_nativeClosePty(
    _env: JNIEnv,
    _class: JClass,
    master_fd: jint,
) -> jboolean {
    if pty::close_pty(master_fd).is_ok() {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_core_process_NativeBridge_nativeSendSignal(
    _env: JNIEnv,
    _class: JClass,
    pid: jint,
    signal: jint,
) -> jboolean {
    if process::send_signal(pid, signal).is_ok() {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_com_example_core_process_NativeBridge_nativeVerifySha256(
    mut env: JNIEnv,
    _class: JClass,
    file_path: JString,
    expected_hex: JString,
) -> jboolean {
    let path: String = match env.get_string(&file_path) {
        Ok(s) => s.into(),
        Err(_) => return JNI_FALSE,
    };
    let expected: String = match env.get_string(&expected_hex) {
        Ok(s) => s.into(),
        Err(_) => return JNI_FALSE,
    };
    match security::verify_file_sha256(&path, &expected) {
        Ok(true) => JNI_TRUE,
        _ => JNI_FALSE,
    }
}
