package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.terminal.AnsiParser
import com.example.core.terminal.CommandSyntaxTransformation
import com.example.core.terminal.LineKind
import com.example.core.terminal.TerminalSession
import com.example.ui.TerminalViewModel
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.TerminalColorPalette
import com.example.ui.theme.TerminalThemes
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun TermuxShellScreen(viewModel: TerminalViewModel) {
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val activeSessionId by viewModel.activeSessionId.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val themeId by viewModel.themeId.collectAsStateWithLifecycle()
    val fontSizeSp by viewModel.fontSizeSp.collectAsStateWithLifecycle()
    val editorRequest by viewModel.editorRequest.collectAsStateWithLifecycle()
    val storagePickerRequest by viewModel.storagePickerRequest.collectAsStateWithLifecycle()

    val storagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        viewModel.onStorageFolderSelected(uri)
    }

    LaunchedEffect(storagePickerRequest) {
        if (storagePickerRequest) {
            storagePicker.launch(null)
        }
    }

    val palette = remember(themeId) { TerminalThemes.byId(themeId) }
    val activeSession = sessions.firstOrNull { it.id == activeSessionId } ?: sessions.firstOrNull()
    val syntaxVisual = remember(palette.id) { CommandSyntaxTransformation(palette) }

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val clipboard = LocalClipboardManager.current

    var input by remember { mutableStateOf(TextFieldValue("")) }
    var ctrlArmed by remember { mutableStateOf(false) }
    var altArmed by remember { mutableStateOf(false) }
    var symBarOpen by remember { mutableStateOf(false) }
    var historyIndex by remember { mutableIntStateOf(-1) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var revSearchOpen by remember { mutableStateOf(false) }
    var revSearchQuery by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<TerminalSession?>(null) }
    val density = LocalDensity.current

    val revMatches = remember(history, revSearchQuery) {
        if (revSearchQuery.isBlank()) history.take(6)
        else history.filter { it.contains(revSearchQuery, ignoreCase = true) }.take(6)
    }

    val blinkTransition = rememberInfiniteTransition(label = "cursor")
    val cursorAlpha by blinkTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(520), RepeatMode.Reverse),
        label = "cursorAlpha"
    )

    val spinnerFrames = remember { listOf("⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏") }
    var spinnerIdx by remember { mutableIntStateOf(0) }
    LaunchedEffect(activeSession?.isRunning) {
        while (activeSession?.isRunning == true) {
            delay(85)
            spinnerIdx = (spinnerIdx + 1) % spinnerFrames.size
        }
    }

    val displayedLines = remember(activeSession?.lines, searchQuery) {
        val all = activeSession?.lines.orEmpty()
        if (searchQuery.isBlank()) all
        else all.filter { AnsiParser.stripAnsi(it.text).contains(searchQuery, ignoreCase = true) }
    }

    fun setLineEnd(text: String) {
        input = TextFieldValue(text, selection = TextRange(text.length))
    }

    fun insertAtCursor(snippet: String) {
        val t = input.text
        val s = input.selection.start.coerceIn(0, t.length)
        val e = input.selection.end.coerceIn(0, t.length)
        val updated = t.replaceRange(s, e, snippet)
        input = TextFieldValue(updated, selection = TextRange(s + snippet.length))
    }

    fun moveCursor(delta: Int) {
        val p = (input.selection.start + delta).coerceIn(0, input.text.length)
        input = input.copy(selection = TextRange(p))
    }

    fun submitLine() {
        val sid = activeSession?.id ?: return
        val cmd = input.text
        viewModel.submit(sid, cmd)
        setLineEnd("")
        historyIndex = -1
        ctrlArmed = false
        altArmed = false
    }

    fun handleCtrlCombo(ch: Char) {
        val sid = activeSession?.id ?: return
        val lower = ch.lowercaseChar()
        if (activeSession.altScreenActive && lower in 'a'..'z') {
            val code = (lower.code - 'a'.code + 1).toByte()
            viewModel.sendRawBytes(sid, byteArrayOf(code))
            ctrlArmed = false
            return
        }
        when (lower) {
            'a' -> input = input.copy(selection = TextRange(0))
            'e' -> input = input.copy(selection = TextRange(input.text.length))
            'r' -> {
                revSearchOpen = !revSearchOpen
                if (revSearchOpen) revSearchQuery = ""
            }
            'c' -> {
                viewModel.interrupt(sid)
                setLineEnd("")
            }
            'l' -> viewModel.clearSession(sid)
            'd' -> viewModel.closeSession(sid)
            'f' -> searchOpen = !searchOpen
            'n' -> viewModel.newSession()
            'u' -> setLineEnd("")
            'w' -> {
                val trimmed = input.text.trimEnd()
                val cut = if (trimmed.contains(' ')) trimmed.substringBeforeLast(' ') + " " else ""
                setLineEnd(cut)
            }
        }
        ctrlArmed = false
    }

    LaunchedEffect(displayedLines.size, activeSession?.partialOutput, activeSession?.id, searchQuery) {
        if (searchQuery.isBlank() && activeSession?.altScreenActive != true) {
            val totalItems = displayedLines.size + 1
            if (totalItems > 0) {
                runCatching { listState.animateScrollToItem(totalItems - 1) }
            }
        }
    }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = true,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = palette.barBackground,
                drawerContentColor = palette.foreground,
                modifier = Modifier.width(284.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(horizontal = 12.dp, vertical = 12.dp)
                ) {
                    Text(
                        text = "JERMUX",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp
                        ),
                        color = palette.promptAccent,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    HorizontalDivider(color = palette.muted.copy(alpha = 0.2f))
                    Spacer(modifier = Modifier.height(8.dp))

                    // Sessions List with Rename & Close
                    sessions.forEach { session ->
                        val selected = session.id == activeSession?.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) palette.keyBackground else Color.Transparent)
                                .clickable {
                                    viewModel.selectSession(session.id)
                                    scope.launch { drawerState.close() }
                                }
                                .padding(start = 12.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (session.isRunning) palette.ansi16[3] else palette.promptAccent)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = session.title,
                                    style = TextStyle(
                                        fontFamily = JetBrainsMonoFontFamily,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                    ),
                                    color = palette.foreground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = session.promptDir,
                                    style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 11.sp),
                                    color = palette.muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { renameTarget = session }) {
                                Icon(Icons.Outlined.Edit, contentDescription = "Rename ${session.title}", tint = palette.muted, modifier = Modifier.size(16.dp))
                            }
                            if (sessions.size > 1) {
                                IconButton(onClick = { viewModel.closeSession(session.id) }) {
                                    Icon(Icons.Outlined.Close, contentDescription = "Close ${session.title}", tint = palette.muted, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        onClick = {
                            viewModel.newSession()
                            scope.launch { drawerState.close() }
                        },
                        shape = RoundedCornerShape(8.dp),
                        color = palette.keyBackground,
                        modifier = Modifier.fillMaxWidth().testTag("drawer_new_session")
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = null, tint = palette.promptAccent, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "NEW SESSION",
                                style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 12.sp, fontWeight = FontWeight.Bold),
                                color = palette.foreground
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    HorizontalDivider(color = palette.muted.copy(alpha = 0.2f))
                    Spacer(modifier = Modifier.height(12.dp))

                    // Font Size
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Font", style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 12.sp), color = palette.muted)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { viewModel.adjustFontSize(-1f) }) {
                                Icon(Icons.Outlined.Remove, contentDescription = "Decrease font size", tint = palette.foreground, modifier = Modifier.size(18.dp))
                            }
                            Text(
                                "${fontSizeSp.toInt()}sp",
                                style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 12.sp),
                                color = palette.foreground
                            )
                            IconButton(onClick = { viewModel.adjustFontSize(1f) }) {
                                Icon(Icons.Outlined.Add, contentDescription = "Increase font size", tint = palette.foreground, modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Theme", style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 12.sp), color = palette.muted, modifier = Modifier.padding(horizontal = 4.dp))
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TerminalThemes.all.forEach { pal ->
                            val selected = pal.id == palette.id
                            Surface(
                                onClick = { viewModel.setTheme(pal.id) },
                                shape = RoundedCornerShape(6.dp),
                                color = if (selected) pal.promptAccent.copy(alpha = 0.2f) else palette.keyBackground
                            ) {
                                Text(
                                    text = pal.name,
                                    style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 11.sp),
                                    color = if (selected) pal.promptAccent else palette.foreground,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))
                    HorizontalDivider(color = palette.muted.copy(alpha = 0.2f))
                    Spacer(modifier = Modifier.height(6.dp))

                    DrawerActionRow("Search (^F)", Icons.Outlined.Search, palette) {
                        searchOpen = true
                        scope.launch { drawerState.close() }
                    }
                    DrawerActionRow("Copy output", Icons.Outlined.ContentCopy, palette) {
                        val text = activeSession?.lines?.joinToString("\n") { AnsiParser.stripAnsi(it.text) }.orEmpty()
                        clipboard.setText(AnnotatedString(text))
                        scope.launch { drawerState.close() }
                    }
                    DrawerActionRow("Paste", Icons.Outlined.ContentPaste, palette) {
                        clipboard.getText()?.text?.let { insertAtCursor(it) }
                        scope.launch { drawerState.close() }
                    }
                    DrawerActionRow("Clear screen", Icons.Outlined.DeleteSweep, palette) {
                        activeSession?.let { viewModel.clearSession(it.id) }
                        scope.launch { drawerState.close() }
                    }
                    DrawerActionRow("Clear history", Icons.Outlined.Close, palette) {
                        viewModel.clearHistory()
                        scope.launch { drawerState.close() }
                    }
                }
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background)
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .imePadding()
        ) {
            // Minimal Termux top strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.background)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { scope.launch { drawerState.open() } }, modifier = Modifier.testTag("menu_button")) {
                    Icon(Icons.Outlined.Menu, contentDescription = "Open sessions menu", tint = palette.muted, modifier = Modifier.size(20.dp))
                }
                Text(
                    text = "${activeSession?.promptDir ?: "~"} — ${activeSession?.title ?: "Session 1"}",
                    style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 12.sp),
                    color = palette.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { searchOpen = !searchOpen }, modifier = Modifier.testTag("top_search_button")) {
                    Icon(
                        Icons.Outlined.Search,
                        contentDescription = "Search scrollback",
                        tint = if (searchOpen) palette.promptAccent else palette.muted,
                        modifier = Modifier.size(19.dp)
                    )
                }
                IconButton(onClick = { viewModel.newSession() }, modifier = Modifier.testTag("top_new_session")) {
                    Icon(Icons.Outlined.Add, contentDescription = "New session", tint = palette.muted, modifier = Modifier.size(20.dp))
                }
            }

            // Inline Scrollback Search Bar (^F)
            AnimatedVisibility(
                visible = searchOpen,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.barBackground)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.Search, contentDescription = null, tint = palette.muted, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 13.sp, color = palette.foreground),
                        cursorBrush = SolidColor(palette.cursor),
                        modifier = Modifier.weight(1f).testTag("scrollback_search_input"),
                        decorationBox = { inner ->
                            if (searchQuery.isEmpty()) {
                                Text("Search output…", style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 12.sp), color = palette.muted)
                            }
                            inner()
                        }
                    )
                    Text(
                        text = "${displayedLines.size}",
                        style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 11.sp),
                        color = palette.muted
                    )
                    IconButton(onClick = { searchQuery = ""; searchOpen = false }) {
                        Icon(Icons.Outlined.Close, contentDescription = "Close search", tint = palette.muted, modifier = Modifier.size(16.dp))
                    }
                }
            }

            // Full-screen Terminal Viewport with Pinch-to-Zoom & dynamic PTY resize
            val tapInteraction = remember { MutableInteractionSource() }
            SelectionContainer(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onSizeChanged { size ->
                        val sid = activeSession?.id ?: return@onSizeChanged
                        with(density) {
                            val charW = (fontSizeSp * 0.6f).sp.toPx().coerceAtLeast(1f)
                            val lineH = (fontSizeSp * 1.32f).sp.toPx().coerceAtLeast(1f)
                            val cols = ((size.width - 20.dp.toPx()) / charW).toInt().coerceIn(20, 240)
                            val rows = ((size.height - 16.dp.toPx()) / lineH).toInt().coerceIn(10, 120)
                            viewModel.resizeTerminal(sid, rows, cols)
                        }
                    }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoom, _ ->
                            if (zoom != 1f) {
                                viewModel.setFontSize(fontSizeSp * zoom)
                            }
                        }
                    }
                    .clickable(interactionSource = tapInteraction, indication = null) {
                        focusRequester.requestFocus()
                        keyboard?.show()
                    }
            ) {
                if (activeSession?.altScreenActive == true) {
                    // 2D Alternate Screen Buffer viewport (vim/htop/less/top under PTY/PRoot)
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        activeSession.altScreenLines.forEach { row ->
                            val rowStyled = remember(row, palette.id) { AnsiParser.parse(row, palette) }
                            Text(
                                text = rowStyled,
                                softWrap = true,
                                style = TextStyle(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = (fontSizeSp * 0.9f).sp,
                                    lineHeight = (fontSizeSp * 1.18f).sp,
                                    color = palette.foreground
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 10.dp),
                        contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp)
                    ) {
                        items(items = displayedLines, key = { it.id }) { line ->
                            val baseColor = when (line.kind) {
                                LineKind.STDERR -> palette.ansi16[1]
                                LineKind.SYSTEM -> palette.promptAccent
                                LineKind.PROMPT -> palette.foreground
                                LineKind.STDOUT -> palette.foreground
                            }
                            val annotated = remember(line.text, palette.id, baseColor) {
                                AnsiParser.parse(line.text, palette, defaultColor = baseColor)
                            }
                            Text(
                                text = annotated,
                                style = TextStyle(
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = fontSizeSp.sp,
                                    lineHeight = (fontSizeSp * 1.32f).sp,
                                    color = baseColor
                                ),
                                softWrap = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        // Active Inline Prompt / Stdin Line
                        if (searchQuery.isBlank()) {
                            item(key = "active_prompt") {
                                val isRunning = activeSession?.isRunning == true
                                val partial = activeSession?.partialOutput.orEmpty()

                                if (isRunning && partial.isNotEmpty()) {
                                    Text(
                                        text = AnsiParser.parse(partial, palette),
                                        style = TextStyle(
                                            fontFamily = JetBrainsMonoFontFamily,
                                            fontSize = fontSizeSp.sp,
                                            lineHeight = (fontSizeSp * 1.32f).sp,
                                            color = palette.foreground
                                        )
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (!isRunning) {
                                        Text(
                                            text = "${activeSession?.promptDir ?: "~"} $ ",
                                            style = TextStyle(
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = fontSizeSp.sp,
                                                lineHeight = (fontSizeSp * 1.32f).sp,
                                                fontWeight = FontWeight.Bold,
                                                color = palette.promptAccent
                                            )
                                        )
                                    } else {
                                        Text(
                                            text = "${spinnerFrames[spinnerIdx]} ",
                                            style = TextStyle(
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = fontSizeSp.sp,
                                                color = palette.ansi16[3]
                                            )
                                        )
                                    }
                                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                        BasicTextField(
                                            value = input,
                                            onValueChange = { updated ->
                                                if (ctrlArmed && updated.text.length == input.text.length + 1) {
                                                    handleCtrlCombo(updated.text.last())
                                                } else {
                                                    input = updated
                                                    if (altArmed) altArmed = false
                                                }
                                            },
                                            singleLine = false,
                                            maxLines = 5,
                                            visualTransformation = syntaxVisual,
                                            textStyle = TextStyle(
                                                fontFamily = JetBrainsMonoFontFamily,
                                                fontSize = fontSizeSp.sp,
                                                lineHeight = (fontSizeSp * 1.32f).sp,
                                                color = palette.foreground
                                            ),
                                            cursorBrush = SolidColor(palette.cursor),
                                            keyboardOptions = KeyboardOptions(
                                                capitalization = KeyboardCapitalization.None,
                                                autoCorrectEnabled = false,
                                                keyboardType = KeyboardType.Text,
                                                imeAction = ImeAction.Done
                                            ),
                                            keyboardActions = KeyboardActions(onDone = { submitLine() }),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .focusRequester(focusRequester)
                                                .onPreviewKeyEvent { event ->
                                                    if (event.type == KeyEventType.KeyDown) {
                                                        when {
                                                            event.key == Key.Enter || event.key == Key.NumPadEnter -> {
                                                                submitLine(); true
                                                            }
                                                            event.isCtrlPressed && event.key == Key.A -> { handleCtrlCombo('a'); true }
                                                            event.isCtrlPressed && event.key == Key.E -> { handleCtrlCombo('e'); true }
                                                            event.isCtrlPressed && event.key == Key.R -> { handleCtrlCombo('r'); true }
                                                            event.isCtrlPressed && event.key == Key.C -> { handleCtrlCombo('c'); true }
                                                            event.isCtrlPressed && event.key == Key.L -> { handleCtrlCombo('l'); true }
                                                            event.isCtrlPressed && event.key == Key.D -> { handleCtrlCombo('d'); true }
                                                            event.isCtrlPressed && event.key == Key.F -> { handleCtrlCombo('f'); true }
                                                            event.isCtrlPressed && event.key == Key.N -> { handleCtrlCombo('n'); true }
                                                            else -> false
                                                        }
                                                    } else false
                                                }
                                                .testTag("terminal_input")
                                        )
                                        if (input.text.isEmpty()) {
                                            Box(
                                                modifier = Modifier
                                                    .width(7.dp)
                                                    .height((fontSizeSp + 2f).dp)
                                                    .alpha(cursorAlpha)
                                                    .background(palette.cursor)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Live animated download progress bar (`pkg install`, `jermux distro install`)
            val dlPct = activeSession?.downloadProgress
            AnimatedVisibility(
                visible = dlPct != null,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.barBackground)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = activeSession?.downloadLabel.orEmpty(),
                            style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 11.sp),
                            color = palette.promptAccent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${((dlPct ?: 0f) * 100).toInt()}%",
                            style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 11.sp, fontWeight = FontWeight.Bold),
                            color = palette.foreground
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { (dlPct ?: 0f).coerceIn(0f, 1f) },
                        color = palette.promptAccent,
                        trackColor = palette.muted.copy(alpha = 0.2f),
                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp))
                    )
                }
            }

            // Expandable Full Shell Symbols Strip (every symbol easy to tap on mobile)
            AnimatedVisibility(
                visible = symBarOpen,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                val allSymbols = remember {
                    listOf("~", "$", "&", ">", "<", "'", "\"", "`", "\\", "_", "=", "*", ":", ";", "{", "}", "[", "]", "(", ")", "!", "#", "%", "@", "?")
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.barBackground)
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    allSymbols.forEach { sym ->
                        TermuxKey(sym, palette, Modifier.width(48.dp)) { insertAtCursor(sym) }
                    }
                }
            }

            // Reverse History Search Bar (^R)
            AnimatedVisibility(
                visible = revSearchOpen,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.barBackground)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "(reverse-i-search): ",
                            style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 11.sp),
                            color = palette.promptAccent
                        )
                        BasicTextField(
                            value = revSearchQuery,
                            onValueChange = { revSearchQuery = it },
                            singleLine = true,
                            textStyle = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 12.sp, color = palette.foreground),
                            cursorBrush = SolidColor(palette.cursor),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = {
                                revMatches.firstOrNull()?.let { setLineEnd(it) }
                                revSearchOpen = false
                            }),
                            modifier = Modifier.weight(1f).testTag("reverse_search_input")
                        )
                        IconButton(onClick = { revSearchOpen = false }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Close history search", tint = palette.muted, modifier = Modifier.size(16.dp))
                        }
                    }
                    if (revMatches.isNotEmpty()) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            revMatches.forEach { hit ->
                                Surface(
                                    onClick = {
                                        setLineEnd(hit)
                                        revSearchOpen = false
                                    },
                                    shape = RoundedCornerShape(6.dp),
                                    color = palette.keyBackground
                                ) {
                                    Text(
                                        text = hit.take(28),
                                        style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 11.sp),
                                        color = palette.foreground,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2-row Termux Extra-Keys Toolbar (raw VT100 bytes forwarded automatically in alt-screen mode)
            val isAlt = activeSession?.altScreenActive == true
            Column(modifier = Modifier.fillMaxWidth().background(palette.barBackground)) {
                HorizontalDivider(color = palette.muted.copy(alpha = 0.2f))
                Row(modifier = Modifier.fillMaxWidth()) {
                    TermuxKey("ESC", palette, Modifier.weight(1f)) {
                        if (isAlt) activeSession?.let { viewModel.sendRawBytes(it.id, byteArrayOf(0x1B)) }
                        else { ctrlArmed = false; altArmed = false; searchOpen = false; revSearchOpen = false; symBarOpen = false }
                    }
                    TermuxKey("/", palette, Modifier.weight(1f)) {
                        if (isAlt) activeSession?.let { viewModel.sendRawBytes(it.id, "/".toByteArray()) }
                        else insertAtCursor("/")
                    }
                    TermuxKey("-", palette, Modifier.weight(1f)) {
                        if (isAlt) activeSession?.let { viewModel.sendRawBytes(it.id, "-".toByteArray()) }
                        else insertAtCursor("-")
                    }
                    TermuxKey("|", palette, Modifier.weight(1f)) {
                        if (isAlt) activeSession?.let { viewModel.sendRawBytes(it.id, "|".toByteArray()) }
                        else insertAtCursor("|")
                    }
                    TermuxKey("↑", palette, Modifier.weight(1f)) {
                        if (isAlt) {
                            activeSession?.let { viewModel.sendRawBytes(it.id, "\u001B[A".toByteArray()) }
                        } else if (history.isNotEmpty()) {
                            val next = (historyIndex + 1).coerceAtMost(history.lastIndex)
                            historyIndex = next
                            setLineEnd(history[next])
                        }
                    }
                    TermuxKey("SYM", palette, Modifier.weight(1f), active = symBarOpen) { symBarOpen = !symBarOpen }
                    TermuxKey("^C", palette, Modifier.weight(1f), tint = palette.ansi16[1]) {
                        if (isAlt) activeSession?.let { viewModel.sendRawBytes(it.id, byteArrayOf(3)) }
                        else {
                            activeSession?.let { viewModel.interrupt(it.id) }
                            setLineEnd("")
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    TermuxKey("TAB", palette, Modifier.weight(1f)) {
                        val sid = activeSession?.id ?: return@TermuxKey
                        if (isAlt) {
                            viewModel.sendRawBytes(sid, byteArrayOf(9))
                        } else {
                            viewModel.completeDetailed(sid, input.text).updatedInput?.let { setLineEnd(it) }
                        }
                    }
                    TermuxKey("CTRL", palette, Modifier.weight(1f), active = ctrlArmed) { ctrlArmed = !ctrlArmed }
                    TermuxKey("ALT", palette, Modifier.weight(1f), active = altArmed) { altArmed = !altArmed }
                    TermuxKey("←", palette, Modifier.weight(1f)) {
                        if (isAlt) activeSession?.let { viewModel.sendRawBytes(it.id, "\u001B[D".toByteArray()) }
                        else moveCursor(-1)
                    }
                    TermuxKey("↓", palette, Modifier.weight(1f)) {
                        if (isAlt) {
                            activeSession?.let { viewModel.sendRawBytes(it.id, "\u001B[B".toByteArray()) }
                        } else {
                            val next = historyIndex - 1
                            if (next >= 0) {
                                historyIndex = next
                                setLineEnd(history[next])
                            } else {
                                historyIndex = -1
                                setLineEnd("")
                            }
                        }
                    }
                    TermuxKey("→", palette, Modifier.weight(1f)) {
                        if (isAlt) activeSession?.let { viewModel.sendRawBytes(it.id, "\u001B[C".toByteArray()) }
                        else moveCursor(1)
                    }
                    TermuxKey("↵", palette, Modifier.weight(1f), tint = palette.promptAccent) {
                        if (isAlt) activeSession?.let { viewModel.sendRawBytes(it.id, "\r".toByteArray()) }
                        else submitLine()
                    }
                }
            }
        }
    }

    // Rename Session Dialog
    renameTarget?.let { session ->
        var name by remember(session.id) { mutableStateOf(session.title) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            containerColor = palette.barBackground,
            titleContentColor = palette.foreground,
            title = { Text("Rename session", fontFamily = JetBrainsMonoFontFamily) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    textStyle = TextStyle(fontFamily = JetBrainsMonoFontFamily, color = palette.foreground)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.renameSession(session.id, name)
                    renameTarget = null
                }) { Text("Save", color = palette.promptAccent) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel", color = palette.muted) }
            }
        )
    }

    // Full-screen Termux-style inline file editor (`edit <file>` / `nano <file>`)
    editorRequest?.let { req ->
        var buffer by remember(req.file.absolutePath) { mutableStateOf(req.initialContent) }
        val dirty = buffer != req.initialContent
        Dialog(
            onDismissRequest = { viewModel.closeEditor() },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(palette.background)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .imePadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.barBackground)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${req.file.name}${if (dirty) " *" else ""}",
                        style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 13.sp, fontWeight = FontWeight.Bold),
                        color = palette.foreground,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { viewModel.closeEditor() }) {
                        Text("Exit", fontFamily = JetBrainsMonoFontFamily, color = palette.muted)
                    }
                    TextButton(onClick = { viewModel.saveEditor(req.file, buffer) }) {
                        Text("Save", fontFamily = JetBrainsMonoFontFamily, fontWeight = FontWeight.Bold, color = palette.promptAccent)
                    }
                }
                HorizontalDivider(color = palette.muted.copy(alpha = 0.2f))
                BasicTextField(
                    value = buffer,
                    onValueChange = { buffer = it },
                    textStyle = TextStyle(
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = fontSizeSp.sp,
                        lineHeight = (fontSizeSp * 1.38f).sp,
                        color = palette.foreground
                    ),
                    cursorBrush = SolidColor(palette.cursor),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(12.dp)
                        .testTag("inline_file_editor")
                )
            }
        }
    }
}

@Composable
private fun TermuxKey(
    label: String,
    palette: TerminalColorPalette,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    tint: Color = palette.foreground,
    onClick: () -> Unit
) {
    val bgColor by animateColorAsState(
        targetValue = if (active) palette.promptAccent.copy(alpha = 0.24f) else Color.Transparent,
        animationSpec = tween(160),
        label = "keyBg"
    )
    val fgColor by animateColorAsState(
        targetValue = if (active) palette.promptAccent else tint,
        animationSpec = tween(160),
        label = "keyFg"
    )
    Box(
        modifier = modifier
            .height(48.dp)
            .background(bgColor)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = TextStyle(
                fontFamily = JetBrainsMonoFontFamily,
                fontSize = 12.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
            ),
            color = fgColor,
            maxLines = 1
        )
    }
}

@Composable
private fun DrawerActionRow(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    palette: TerminalColorPalette,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = palette.muted, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(12.dp))
        Text(label, style = TextStyle(fontFamily = JetBrainsMonoFontFamily, fontSize = 13.sp), color = palette.foreground)
    }
}
