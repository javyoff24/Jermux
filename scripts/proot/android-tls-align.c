/*
 * Android Bionic requires PT_TLS alignment of at least 64 bytes on ARM64.
 * PRoot's upstream TLS variables may only request 8-byte alignment, which
 * causes Bionic to abort before main(). This initialized, explicitly aligned
 * TLS anchor raises the executable PT_TLS p_align without changing runtime
 * behavior.
 */
__thread unsigned char jermux_android_tls_alignment
    __attribute__((tls_model("local-exec"), aligned(64))) = 1;
