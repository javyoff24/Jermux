# Jermux

A minimal, Termux-style Android terminal emulator running real `/system/bin/sh` shell sessions.

## Features
- Pure full-screen terminal viewport with inline prompt & blinking cursor
- Real multi-session execution via `/system/bin/sh` with live streaming output and interactive stdin
- Classic 2-row Termux extra-keys toolbar (`ESC`, `/`, `-`, `|`, `↑`, `~`, `^C`, `TAB`, `CTRL`, `ALT`, `←`, `↓`, `→`, `↵`)
- Sticky `CTRL` (`^C`, `^L`, `^D`, `^U`, `^W`) and `ALT` modifiers
- Tab completion for real files and common shell commands
- ANSI 16 / 256 / truecolor escape rendering
- Left swipe drawer for session switching, font size, themes (`Black`, `Obsidian`, `Tokyo`, `Dracula`, `Light`), copy/paste, and clear

## Native Core (Optional)
A minimal Rust PTY/JNI crate is kept under `rust/` and built via `.github/workflows/ci.yml`. Without the bundled `.so`, Jermux runs directly on `/system/bin/sh`.
