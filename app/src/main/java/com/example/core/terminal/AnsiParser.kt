package com.example.core.terminal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import com.example.ui.theme.TerminalColorPalette

/**
 * Rich ANSI / VT100 / xterm escape sequence parser producing Compose [AnnotatedString]s.
 *
 * Supports:
 * - 16-color, 256-color, and 24-bit RGB (`38;5;n`, `38;2;r;g;b`, and modern colon syntax `38:2::r:g:b`)
 * - Bold, dim (for any fg color), italic, underline, double underline, strikethrough, reverse, hidden
 * - Default base color preservation (e.g., for STDERR / SYSTEM lines containing resets)
 * - OSC 8 terminal hyperlinks and auto-linked plain `https://` / `http://` URLs
 */
object AnsiParser {
    private val escRegex = Regex(
        "\u001B\\[([0-9;:?]*)([A-Za-z])|" +
            "\u001B\\]8;[^;\u0007\u001B]*;([^\u0007\u001B]*)(?:\u0007|\u001B\\\\)|" +
            "\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)"
    )
    private val urlRegex = Regex("https?://[\\w\\-._~:/?#\\[\\]@!$&'()*+,;=%]+")

    fun parse(
        input: String,
        palette: TerminalColorPalette,
        defaultColor: Color = palette.foreground
    ): AnnotatedString {
        if (!input.contains('\u001B') && !input.contains("http://") && !input.contains("https://")) {
            return AnnotatedString(input)
        }

        val built = buildAnnotatedString {
            var fg: Color? = null
            var bg: Color? = null
            var bold = false
            var italic = false
            var underline = false
            var strike = false
            var dim = false
            var reverse = false
            var hidden = false
            var activeLink: String? = null
            var linkStart = -1

            fun currentStyle(): SpanStyle {
                val baseFg = fg ?: defaultColor
                val effectiveFg = when {
                    hidden -> Color.Transparent
                    reverse -> bg ?: palette.background
                    dim -> baseFg.copy(alpha = 0.6f)
                    else -> baseFg
                }
                val effectiveBg = if (reverse) baseFg else bg
                val isLink = activeLink != null
                return SpanStyle(
                    color = if (isLink && fg == null) palette.ansi16[6] else effectiveFg,
                    background = effectiveBg ?: Color.Unspecified,
                    fontWeight = if (bold) FontWeight.Bold else null,
                    fontStyle = if (italic) FontStyle.Italic else null,
                    textDecoration = when {
                        (underline || isLink) && strike ->
                            TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                        underline || isLink -> TextDecoration.Underline
                        strike -> TextDecoration.LineThrough
                        else -> null
                    }
                )
            }

            fun flushText(chunk: String) {
                if (chunk.isEmpty()) return
                val start = length
                append(chunk)
                addStyle(currentStyle(), start, length)
            }

            var cursor = 0
            for (match in escRegex.findAll(input)) {
                if (match.range.first > cursor) {
                    flushText(input.substring(cursor, match.range.first))
                }
                val rawOsc8Url = match.groupValues.getOrNull(3)
                if (match.value.startsWith("\u001B]8;")) {
                    if (activeLink != null && linkStart in 0 until length) {
                        addLink(
                            LinkAnnotation.Url(
                                url = activeLink!!,
                                styles = TextLinkStyles(
                                    style = SpanStyle(
                                        color = palette.ansi16[6],
                                        textDecoration = TextDecoration.Underline
                                    )
                                )
                            ),
                            start = linkStart,
                            end = length
                        )
                    }
                    if (!rawOsc8Url.isNullOrBlank() &&
                        (rawOsc8Url.startsWith("https://") || rawOsc8Url.startsWith("http://"))
                    ) {
                        activeLink = rawOsc8Url
                        linkStart = length
                    } else {
                        activeLink = null
                        linkStart = -1
                    }
                } else {
                    val cmd = match.groupValues.getOrNull(2).orEmpty()
                    if (cmd == "m") {
                        val rawParams = match.groupValues.getOrNull(1).orEmpty()
                        val codes = parseSgrCodes(rawParams)
                        var i = 0
                        while (i < codes.size) {
                            when (val c = codes[i]) {
                                0 -> {
                                    fg = null; bg = null; bold = false; italic = false
                                    underline = false; strike = false; dim = false; reverse = false; hidden = false
                                }
                                1 -> bold = true
                                2 -> dim = true
                                3 -> italic = true
                                4, 21 -> underline = true
                                7 -> reverse = true
                                8 -> hidden = true
                                9 -> strike = true
                                22 -> { bold = false; dim = false }
                                23 -> italic = false
                                24 -> underline = false
                                27 -> reverse = false
                                28 -> hidden = false
                                29 -> strike = false
                                in 30..37 -> fg = palette.ansi16[c - 30]
                                39 -> fg = null
                                in 40..47 -> bg = palette.ansi16[c - 40]
                                49 -> bg = null
                                in 90..97 -> fg = palette.ansi16[c - 90 + 8]
                                in 100..107 -> bg = palette.ansi16[c - 100 + 8]
                                38 -> {
                                    val next = codes.getOrNull(i + 1)
                                    if (next == 5 && i + 2 < codes.size) {
                                        fg = xterm256Color(codes[i + 2], palette)
                                        i += 2
                                    } else if (next == 2 && i + 4 < codes.size) {
                                        fg = Color(
                                            codes[i + 2].coerceIn(0, 255),
                                            codes[i + 3].coerceIn(0, 255),
                                            codes[i + 4].coerceIn(0, 255)
                                        )
                                        i += 4
                                    }
                                }
                                48 -> {
                                    val next = codes.getOrNull(i + 1)
                                    if (next == 5 && i + 2 < codes.size) {
                                        bg = xterm256Color(codes[i + 2], palette)
                                        i += 2
                                    } else if (next == 2 && i + 4 < codes.size) {
                                        bg = Color(
                                            codes[i + 2].coerceIn(0, 255),
                                            codes[i + 3].coerceIn(0, 255),
                                            codes[i + 4].coerceIn(0, 255)
                                        )
                                        i += 4
                                    }
                                }
                            }
                            i++
                        }
                    }
                }
                cursor = match.range.last + 1
            }

            if (cursor < input.length) {
                flushText(input.substring(cursor))
            }
            if (activeLink != null && linkStart in 0 until length) {
                addLink(
                    LinkAnnotation.Url(
                        url = activeLink!!,
                        styles = TextLinkStyles(
                            style = SpanStyle(
                                color = palette.ansi16[6],
                                textDecoration = TextDecoration.Underline
                            )
                        )
                    ),
                    start = linkStart,
                    end = length
                )
            }
        }

        // Auto-link plain URLs that aren't already wrapped in OSC 8 links
        val plain = built.text
        if (!plain.contains("http://") && !plain.contains("https://")) return built
        return buildAnnotatedString {
            append(built)
            for (m in urlRegex.findAll(plain)) {
                val url = m.value.trimEnd('.', ',', ')', ';', ']')
                if (url.length <= 8) continue
                val existing = built.getLinkAnnotations(m.range.first, m.range.first + url.length)
                if (existing.isEmpty()) {
                    addLink(
                        LinkAnnotation.Url(
                            url = url,
                            styles = TextLinkStyles(
                                style = SpanStyle(
                                    color = palette.ansi16[6],
                                    textDecoration = TextDecoration.Underline
                                )
                            )
                        ),
                        start = m.range.first,
                        end = m.range.first + url.length
                    )
                }
            }
        }
    }

    /**
     * Parses both semicolon (`38;2;r;g;b`) and modern colon (`38:2::r:g:b`) SGR parameter lists.
     */
    private fun parseSgrCodes(rawParams: String): List<Int> {
        if (rawParams.isEmpty()) return listOf(0)
        val out = mutableListOf<Int>()
        for (part in rawParams.split(';')) {
            if (part.contains(':')) {
                val sub = part.split(':')
                val head = sub.firstOrNull()?.toIntOrNull() ?: continue
                if ((head == 38 || head == 48) && sub.getOrNull(1) == "2") {
                    // Handles both 38:2:r:g:b and 38:2::r:g:b (colorspace id omitted)
                    val offset = if (sub.size >= 6) 3 else 2
                    val r = sub.getOrNull(offset)?.toIntOrNull()
                    val g = sub.getOrNull(offset + 1)?.toIntOrNull()
                    val b = sub.getOrNull(offset + 2)?.toIntOrNull()
                    if (r != null && g != null && b != null) {
                        out.add(head); out.add(2); out.add(r); out.add(g); out.add(b)
                    }
                } else if ((head == 38 || head == 48) && sub.getOrNull(1) == "5") {
                    val idx = sub.getOrNull(2)?.toIntOrNull()
                    if (idx != null) { out.add(head); out.add(5); out.add(idx) }
                } else {
                    out.add(head)
                }
            } else {
                part.toIntOrNull()?.let { out.add(it) }
            }
        }
        return if (out.isEmpty()) listOf(0) else out
    }

    fun stripAnsi(input: String): String = escRegex.replace(input, "")

    private fun xterm256Color(index: Int, palette: TerminalColorPalette): Color {
        return when (index) {
            in 0..15 -> palette.ansi16[index]
            in 16..231 -> {
                val n = index - 16
                val r = n / 36
                val g = (n % 36) / 6
                val b = n % 6
                val levels = intArrayOf(0, 95, 135, 175, 215, 255)
                Color(levels[r], levels[g], levels[b])
            }
            in 232..255 -> {
                val v = 8 + (index - 232) * 10
                Color(v, v, v)
            }
            else -> palette.foreground
        }
    }
}

/**
 * Rich live syntax highlighting for the terminal command input line without altering cursor offsets.
 */
class CommandSyntaxTransformation(
    private val palette: TerminalColorPalette
) : VisualTransformation {
    private val operatorTokens = setOf("|", "||", "&&", ">", ">>", "<", ";")

    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        if (raw.isEmpty()) return TransformedText(text, OffsetMapping.Identity)

        val highlighted = buildAnnotatedString {
            append(raw)
            var i = 0
            var expectCommand = true
            while (i < raw.length) {
                while (i < raw.length && raw[i].isWhitespace()) i++
                if (i >= raw.length) break

                val start = i
                val c = raw[i]
                when {
                    c == '\'' || c == '"' -> {
                        i++
                        while (i < raw.length && raw[i] != c) {
                            if (raw[i] == '\\' && c == '"' && i + 1 < raw.length) i++
                            i++
                        }
                        if (i < raw.length) i++
                        addStyle(SpanStyle(color = palette.ansi16[3]), start, i)
                        expectCommand = false
                    }
                    c == '|' || c == '&' || c == '>' || c == '<' || c == ';' -> {
                        if (i + 1 < raw.length && raw[i + 1] == c && (c == '|' || c == '&' || c == '>')) i++
                        i++
                        addStyle(SpanStyle(color = palette.ansi16[5], fontWeight = FontWeight.Bold), start, i)
                        expectCommand = raw.substring(start, i) in operatorTokens && raw.substring(start, i) != ">" && raw.substring(start, i) != ">>"
                    }
                    else -> {
                        while (i < raw.length && !raw[i].isWhitespace() && raw[i] !in setOf('|', '&', '>', '<', ';', '\'', '"')) {
                            i++
                        }
                        val token = raw.substring(start, i)
                        val style = when {
                            expectCommand -> SpanStyle(color = palette.promptAccent, fontWeight = FontWeight.SemiBold)
                            token.startsWith("-") -> SpanStyle(color = palette.ansi16[6])
                            token.startsWith("$") -> SpanStyle(color = palette.ansi16[4])
                            token.startsWith("http://") || token.startsWith("https://") ->
                                SpanStyle(color = palette.ansi16[6], textDecoration = TextDecoration.Underline)
                            else -> SpanStyle(color = palette.foreground)
                        }
                        addStyle(style, start, i)
                        expectCommand = false
                    }
                }
            }
        }
        return TransformedText(highlighted, OffsetMapping.Identity)
    }
}
