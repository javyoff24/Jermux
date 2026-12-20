pub fn is_valid_unprivileged_port(port: u16) -> bool {
    port >= 1024
}
