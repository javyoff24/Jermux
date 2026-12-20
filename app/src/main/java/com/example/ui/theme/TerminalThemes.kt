package com.example.ui.theme

import androidx.compose.ui.graphics.Color

data class TerminalColorPalette(
    val id: String,
    val name: String,
    val background: Color,
    val barBackground: Color,
    val keyBackground: Color,
    val foreground: Color,
    val muted: Color,
    val cursor: Color,
    val promptAccent: Color,
    val ansi16: List<Color>
)

object TerminalThemes {
    val TermuxBlack = TerminalColorPalette(
        id = "termux_black",
        name = "Black",
        background = Color(0xFF000000),
        barBackground = Color(0xFF0C0C0C),
        keyBackground = Color(0xFF181818),
        foreground = Color(0xFFECECEC),
        muted = Color(0xFF7D8590),
        cursor = Color(0xFF39D98A),
        promptAccent = Color(0xFF39D98A),
        ansi16 = listOf(
            Color(0xFF1C1C1C), Color(0xFFFF5F56), Color(0xFF39D98A), Color(0xFFFFBD2E),
            Color(0xFF56A8F5), Color(0xFFC678DD), Color(0xFF56B6C2), Color(0xFFDCDCDC),
            Color(0xFF666666), Color(0xFFFF7B72), Color(0xFF69F0AE), Color(0xFFFFD866),
            Color(0xFF79C0FF), Color(0xFFD8A0FF), Color(0xFF76E4F7), Color(0xFFFFFFFF)
        )
    )

    val JermuxDark = TerminalColorPalette(
        id = "jermux_dark",
        name = "Obsidian",
        background = Color(0xFF0A0E14),
        barBackground = Color(0xFF111722),
        keyBackground = Color(0xFF18202E),
        foreground = Color(0xFFE3ECF5),
        muted = Color(0xFF8191A6),
        cursor = Color(0xFF39D98A),
        promptAccent = Color(0xFF39D98A),
        ansi16 = listOf(
            Color(0xFF1A2230), Color(0xFFF25F5C), Color(0xFF39D98A), Color(0xFFF4B860),
            Color(0xFF56A8F5), Color(0xFFB48EFF), Color(0xFF4CC9F0), Color(0xFFCFD8E3),
            Color(0xFF5B6B82), Color(0xFFFF7B79), Color(0xFF66F2AA), Color(0xFFFFD085),
            Color(0xFF82C4FF), Color(0xFFD0B3FF), Color(0xFF7CE0FF), Color(0xFFFFFFFF)
        )
    )

    val TokyoNight = TerminalColorPalette(
        id = "tokyo_night",
        name = "Tokyo",
        background = Color(0xFF1A1B26),
        barBackground = Color(0xFF16161E),
        keyBackground = Color(0xFF24283B),
        foreground = Color(0xFFC0CAF5),
        muted = Color(0xFF6E779C),
        cursor = Color(0xFF7AA2F7),
        promptAccent = Color(0xFF7AA2F7),
        ansi16 = listOf(
            Color(0xFF15161E), Color(0xFFF7768E), Color(0xFF9ECE6A), Color(0xFFE0AF68),
            Color(0xFF7AA2F7), Color(0xFFBB9AF7), Color(0xFF7DCFFF), Color(0xFFA9B1D6),
            Color(0xFF414868), Color(0xFFF7768E), Color(0xFF9ECE6A), Color(0xFFE0AF68),
            Color(0xFF7AA2F7), Color(0xFFBB9AF7), Color(0xFF7DCFFF), Color(0xFFC0CAF5)
        )
    )

    val Dracula = TerminalColorPalette(
        id = "dracula",
        name = "Dracula",
        background = Color(0xFF282A36),
        barBackground = Color(0xFF21222C),
        keyBackground = Color(0xFF343746),
        foreground = Color(0xFFF8F8F2),
        muted = Color(0xFF8D96B5),
        cursor = Color(0xFF50FA7B),
        promptAccent = Color(0xFF50FA7B),
        ansi16 = listOf(
            Color(0xFF21222C), Color(0xFFFF5555), Color(0xFF50FA7B), Color(0xFFF1FA8C),
            Color(0xFFBD93F9), Color(0xFFFF79C6), Color(0xFF8BE9FD), Color(0xFFF8F8F2),
            Color(0xFF6272A4), Color(0xFFFF6E6E), Color(0xFF69FF94), Color(0xFFFFFFA5),
            Color(0xFFD6ACFF), Color(0xFFFF92DF), Color(0xFFA4FFFF), Color(0xFFFFFFFF)
        )
    )

    val SolarizedLight = TerminalColorPalette(
        id = "solarized_light",
        name = "Light",
        background = Color(0xFFFDF6E3),
        barBackground = Color(0xFFEEE8D5),
        keyBackground = Color(0xFFE4DDC8),
        foreground = Color(0xFF586E75),
        muted = Color(0xFF839496),
        cursor = Color(0xFF268BD2),
        promptAccent = Color(0xFF2AA198),
        ansi16 = listOf(
            Color(0xFF073642), Color(0xFFDC322F), Color(0xFF859900), Color(0xFFB58900),
            Color(0xFF268BD2), Color(0xFFD33682), Color(0xFF2AA198), Color(0xFFEEE8D5),
            Color(0xFF657B83), Color(0xFFCB4B16), Color(0xFF586E75), Color(0xFF657B83),
            Color(0xFF839496), Color(0xFF6C71C4), Color(0xFF93A1A1), Color(0xFFFDF6E3)
        )
    )

    val all: List<TerminalColorPalette> = listOf(
        TermuxBlack, JermuxDark, TokyoNight, Dracula, SolarizedLight
    )

    fun byId(id: String): TerminalColorPalette = all.firstOrNull { it.id == id } ?: TermuxBlack
}
