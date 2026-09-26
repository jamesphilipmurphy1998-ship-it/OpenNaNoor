package com.example.opennanoor.keyboard

import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * OpenNaNoor's own keyboard (IME), separate from any store-downloaded one.
 *
 * Deliberately the ONLY input method this app ships or ever will ship, kept
 * this simple on purpose: it never requests the INTERNET permission (see
 * AndroidManifest.xml - this service has none), so no matter what a future
 * change to this file does, it is physically incapable of sending anything
 * it sees off the device. That's the actual guarantee against keylogging
 * risk here, not a promise in a comment - a keyboard app's code could always
 * be changed later, but it can't network without the OS granting that
 * permission, and this one never asks.
 */
class NanoorKeyboardService : InputMethodService() {

    override fun onCreateInputView(): View {
        val composeView = ComposeView(this)
        // An IME's window is never a normal Activity, so nothing up its view
        // tree carries a lifecycle/viewmodel/saved-state owner by default -
        // Compose's window-level Recomposer setup walks up to the WINDOW'S
        // OWN decor view (not just this ComposeView) looking for one, so
        // tagging only the ComposeView itself still throws. The decor view
        // has to carry the tags instead.
        val lifecycleOwner = KeyboardLifecycleOwner()
        lifecycleOwner.performRestore()
        window.window?.decorView?.let { decor ->
            decor.setViewTreeLifecycleOwner(lifecycleOwner)
            decor.setViewTreeViewModelStoreOwner(lifecycleOwner)
            decor.setViewTreeSavedStateRegistryOwner(lifecycleOwner)
        }
        composeView.setContent {
            NanoorKeyboard(
                actionLabel = enterKeyLabel(currentInputEditorInfo),
                onKey = { char -> currentInputConnection?.commitText(char, 1) },
                onBackspace = { currentInputConnection?.deleteSurroundingText(1, 0) },
                onEnter = { sendDefaultEditorAction(true) },
                onSpace = { currentInputConnection?.commitText(" ", 1) }
            )
        }
        return composeView
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
    }

    /** Mirrors what a real IME shows on its return key - "Go", "Search", "Send", "Next", "Done", or plain "return". */
    private fun enterKeyLabel(info: EditorInfo?): String {
        if (info == null) return "return"
        info.actionLabel?.let { return it.toString() }
        return when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> "Go"
            EditorInfo.IME_ACTION_SEARCH -> "Search"
            EditorInfo.IME_ACTION_SEND -> "Send"
            EditorInfo.IME_ACTION_NEXT -> "Next"
            EditorInfo.IME_ACTION_DONE -> "Done"
            else -> "return"
        }
    }
}

private enum class NanoorKeyboardPage { LETTERS, SYMBOLS, EMOJI }

private val LETTER_ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
private val SYMBOL_ROWS = listOf(
    "1234567890",
    "-/:;()\$&@\"",
    ".,?!'"
)
private val EMOJIS = listOf(
    "😀", "😃", "😄", "😁", "😆", "😅", "😂", "🤣", "🙂", "😊",
    "😇", "😍", "🥰", "😘", "😎", "🤩", "🤔", "🤨", "😐", "😴",
    "🥱", "😭", "😢", "😡", "🤬", "😱", "😨", "🙄", "😬", "🥴",
    "😷", "🤒", "🥳", "😏", "🤗", "🤫", "🫡", "🤝", "👍", "👎",
    "👏", "🙏", "💪", "👋", "✌️", "🤞", "🤙", "👌", "🫶", "❤️",
    "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍", "🔥", "✨", "⭐",
    "🎉", "💯", "😹", "😻", "🐶", "🐱", "🐼", "🦊", "🍕", "🍔",
    "🍟", "🍎", "☕", "🍺", "⚽", "🏀", "🎮", "🎵", "📱", "✈️"
)

private val KEYBOARD_BG = Color(0xFFD1D3D9)
private val KEY_BG = Color(0xFFFFFFFF)
private val KEY_ACCENT_BG = Color(0xFFACAFB8)
private val KEY_TEXT = Color(0xFF000000)

@Composable
private fun NanoorKeyboard(
    actionLabel: String,
    onKey: (String) -> Unit,
    onBackspace: () -> Unit,
    onEnter: () -> Unit,
    onSpace: () -> Unit
) {
    var shift by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(NanoorKeyboardPage.LETTERS) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(KEYBOARD_BG)
            .padding(8.dp)
    ) {
        when (page) {
            NanoorKeyboardPage.LETTERS -> LETTER_ROWS.forEachIndexed { rowIndex, row ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (rowIndex == 2) {
                        KeyboardKey(
                            label = "⇧",
                            weight = 1.5f,
                            accent = true,
                            highlighted = shift,
                            onClick = { shift = !shift }
                        )
                    }
                    row.forEach { c ->
                        val label = if (shift) c.uppercase() else c.toString()
                        KeyboardKey(label = label, weight = 1f, onClick = {
                            onKey(label)
                            if (shift) shift = false
                        })
                    }
                    if (rowIndex == 2) {
                        KeyboardKey(label = "⌫", weight = 1.5f, accent = true, onClick = onBackspace)
                    }
                }
            }
            NanoorKeyboardPage.SYMBOLS -> SYMBOL_ROWS.forEachIndexed { rowIndex, row ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (rowIndex == 2) {
                        KeyboardKey(label = "#+=", weight = 1.5f, accent = true, onClick = {})
                    }
                    row.forEach { c ->
                        KeyboardKey(label = c.toString(), weight = 1f, onClick = { onKey(c.toString()) })
                    }
                    if (rowIndex == 2) {
                        KeyboardKey(label = "⌫", weight = 1.5f, accent = true, onClick = onBackspace)
                    }
                }
            }
            NanoorKeyboardPage.EMOJI -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(8),
                    modifier = Modifier.fillMaxWidth().height(190.dp)
                ) {
                    items(EMOJIS) { emoji ->
                        Column(
                            modifier = Modifier
                                .padding(4.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { onKey(emoji) }
                                ),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(text = emoji, fontSize = 24.sp)
                        }
                    }
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            KeyboardKey(
                label = if (page == NanoorKeyboardPage.LETTERS) "123" else "ABC",
                weight = 1.2f,
                accent = true,
                onClick = {
                    page = when (page) {
                        NanoorKeyboardPage.LETTERS -> NanoorKeyboardPage.SYMBOLS
                        else -> NanoorKeyboardPage.LETTERS
                    }
                }
            )
            KeyboardKey(
                label = "🙂",
                weight = 1f,
                accent = true,
                onClick = {
                    page = if (page == NanoorKeyboardPage.EMOJI) {
                        NanoorKeyboardPage.LETTERS
                    } else {
                        NanoorKeyboardPage.EMOJI
                    }
                }
            )
            KeyboardKey(label = "space", weight = 5f, onClick = onSpace)
            KeyboardKey(label = actionLabel, weight = 1.5f, accent = true, onClick = onEnter)
        }
    }
}

@Composable
private fun RowScope.KeyboardKey(
    label: String,
    weight: Float,
    accent: Boolean = false,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val keyColor = when {
        highlighted -> Color(0xFF7D8087)
        accent -> KEY_ACCENT_BG
        else -> KEY_BG
    }

    Box(
        modifier = Modifier.weight(weight),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .shadow(1.dp, RoundedCornerShape(5.dp))
                .clip(RoundedCornerShape(5.dp))
                .background(keyColor)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onClick
                )
                .padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = label,
                color = if (highlighted) Color.White else KEY_TEXT,
                fontSize = 19.sp,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center
            )
        }

        // The classic "key pops up above your finger" preview every stock
        // keyboard shows on press - without it a press only reads as a flat
        // colour change, not a physical key actually lifting toward you.
        if (pressed && !accent) {
            Column(
                modifier = Modifier
                    .zIndex(1f)
                    .offset(y = (-48).dp)
                    .width(46.dp)
                    .height(64.dp)
                    .shadow(4.dp, RoundedCornerShape(8.dp))
                    .clip(RoundedCornerShape(8.dp))
                    .background(KEY_BG)
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = label,
                    color = KEY_TEXT,
                    fontSize = 28.sp,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
