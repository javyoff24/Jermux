pub fn clamp_dimensions(rows: u16, cols: u16) -> (u16, u16) {
    let r = if rows == 0 { 24 } else { rows.clamp(4, 240) };
    let c = if cols == 0 { 80 } else { cols.clamp(16, 400) };
    (r, c)
}
