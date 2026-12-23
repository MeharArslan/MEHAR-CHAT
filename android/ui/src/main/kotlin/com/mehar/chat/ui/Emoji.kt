package com.mehar.chat.ui

import android.content.Context
import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


internal class Emoji(val text: String, val words: String, val skins: List<String>)
internal class EmojiGroup(val name: String, val list: List<Emoji>)

/** All standard emoji this phone's font can draw, from emojibase (MIT). */
internal object EmojiBook {
    private var groups: List<EmojiGroup>? = null
    suspend fun load(c: Context): List<EmojiGroup> = groups ?: withContext(Dispatchers.IO) {
        val p = Paint(); val out = ArrayList<EmojiGroup>(); var name = ""; var l = ArrayList<Emoji>()
        fun close() { if (l.isNotEmpty()) out += EmojiGroup(name, l) }
        c.assets.open("emoji.txt").bufferedReader().useLines { lines ->
            for (x in lines) if (x.startsWith("#") && !x.contains('\t')) { close(); name = x.drop(1); l = ArrayList() }
                else x.split('\t').let { f -> if (f.size > 1 && p.hasGlyph(f[0])) l += Emoji(f[0], f[1], f.getOrNull(2)?.split(' ').orEmpty()) }
        }
        close(); out.also { groups = it }
    }
    private fun prefs(c: Context) = c.getSharedPreferences("mehar_emoji", Context.MODE_PRIVATE)
    fun recent(c: Context) = prefs(c).getString("recent", "").orEmpty().split(' ').filter { it.isNotEmpty() }
    fun frequent(c: Context) = prefs(c).getString("count", "").orEmpty().split(' ').mapNotNull { x -> x.substringAfter('=', "").toIntOrNull()?.let { x.substringBefore('=') to it } }.filter { it.second > 1 }.sortedByDescending { it.second }.map { it.first }
    fun used(c: Context, e: String) {
        val counts = prefs(c).getString("count", "").orEmpty().split(' ').mapNotNull { x -> x.substringAfter('=', "").toIntOrNull()?.let { x.substringBefore('=') to it } }.toMap().toMutableMap()
        counts[e] = (counts[e] ?: 0) + 1
        prefs(c).edit().putString("recent", (listOf(e) + recent(c).filter { it != e }).take(24).joinToString(" ")).putString("count", counts.entries.sortedByDescending { it.value }.take(200).joinToString(" ") { "${it.key}=${it.value}" }).apply()
    }
}

/**
 * One long list with small headings, the groups as icons at the bottom, search on demand. The pictures are the phone's own emoji.
 * [erase] is null where there is nothing to delete, for example when choosing a reaction.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EmojiPicker(modifier: Modifier = Modifier, onSearch: (Boolean) -> Unit = {}, erase: (() -> Unit)? = null, pick: (String) -> Unit) {
    val c = LocalContext.current; val groups by produceState<List<EmojiGroup>?>(null) { value = EmojiBook.load(c) }; val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }; var searching by remember { mutableStateOf(false) }; var tones by remember { mutableStateOf<Emoji?>(null) }; val state = rememberLazyGridState()
    val recent = remember { (EmojiBook.recent(c) + EmojiBook.frequent(c)).distinct().take(32) }; val focus = remember { FocusRequester() }
    fun choose(e: String) { EmojiBook.used(c, e); pick(e) }
    LaunchedEffect(searching) { onSearch(searching); if (searching) runCatching { focus.requestFocus() } }
    BackHandler(searching) { searching = false; query = "" }
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)) {
        Column {
            Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (searching) {
                    IconButton({ searching = false; query = "" }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close search") }
                    TextField(query, { query = it }, Modifier.weight(1f).focusRequester(focus), placeholder = { Text("Type to search") }, singleLine = true, colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
                } else {
                    IconButton({ searching = true }) { Icon(Icons.Filled.Search, "Search emoji", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Box(Modifier.weight(1f), Alignment.Center) { Box(Modifier.size(36.dp, 4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .4f))) }
                    if (erase != null) IconButton(erase) { Icon(MIcons.Backspace, "Delete", Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) } else Spacer(Modifier.size(48.dp))
                }
            }
            val g = groups
            if (g == null) { Box(Modifier.fillMaxWidth().weight(1f), Alignment.Center) { CircularProgressIndicator() }; return@Column }
            val byText = remember(g) { g.flatMap { it.list }.associateBy { it.text } }
            val sections = remember(g) { (if (recent.isEmpty()) emptyList() else listOf(EmojiGroup("Recent", recent.map { byText[it] ?: Emoji(it, "", emptyList()) }))) + g }
            val starts = remember(sections) { sections.runningFold(0) { at, x -> at + 1 + x.list.size } }
            val found = remember(g, query) { if (query.isBlank()) null else query.lowercase().trim().split(' ').let { q -> g.flatMap { it.list }.filter { e -> q.all { w -> e.words.split(' ').any { it.startsWith(w) } } }.sortedBy { !it.words.startsWith(q[0]) } } }
            LazyVerticalGrid(GridCells.Fixed(8), Modifier.fillMaxWidth().weight(1f), state, contentPadding = PaddingValues(horizontal = 6.dp)) {
                @Composable fun cell(e: Emoji) = Box(Modifier.aspectRatio(1f).semantics { contentDescription = e.words.take(40).ifEmpty { e.text } }.combinedClickable(onLongClick = { if (e.skins.isNotEmpty()) tones = e }, onClick = { choose(e.text) }), Alignment.Center) {
                    Text(e.text, fontSize = 29.sp)
                    val mark = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .6f)
                    if (e.skins.isNotEmpty()) Canvas(Modifier.align(Alignment.BottomEnd).padding(3.dp).size(5.dp)) { drawPath(Path().apply { moveTo(size.width, 0f); lineTo(size.width, size.height); lineTo(0f, size.height); close() }, mark) }
                }
                fun title(t: String) = item(span = { GridItemSpan(maxLineSpan) }, contentType = "t") { Text(t, Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (found != null) { if (found.isEmpty()) title("Nothing found") else items(found, contentType = { "e" }) { cell(it) } }
                else for (s in sections) { title(s.name); items(s.list, contentType = { "e" }) { cell(it) } }
            }
            if (found == null && !searching) {
                val now by remember(starts) { derivedStateOf { starts.indexOfLast { it <= state.firstVisibleItemIndex }.coerceIn(0, sections.size - 1) } }
                Row(Modifier.fillMaxWidth().height(46.dp).padding(horizontal = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    sections.forEachIndexed { i, s ->
                        val on = i == now
                        Box(Modifier.size(38.dp).clip(CircleShape).background(if (on) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent).clickable { scope.launch { state.scrollToItem(starts[i]) } }, Alignment.Center) { Icon(ICONS[s.name] ?: MIcons.Emoji, s.name, Modifier.size(22.dp), tint = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        }
    }
    tones?.let { e -> Popup(Alignment.Center, onDismissRequest = { tones = null }) { Surface(shape = MaterialTheme.shapes.large, shadowElevation = 8.dp) { Row(Modifier.padding(8.dp)) { (listOf(e.text) + e.skins).forEach { s -> TextButton({ tones = null; choose(s) }, contentPadding = PaddingValues(4.dp), modifier = Modifier.width(48.dp)) { Text(s, fontSize = 26.sp) } } } } } }
}
private val ICONS = mapOf("Recent" to MIcons.Clock, "Smileys" to MIcons.Emoji, "People" to Icons.Filled.Person, "Animals" to MIcons.Paw, "Food" to MIcons.Cup, "Travel" to MIcons.Car, "Activities" to MIcons.Trophy, "Objects" to MIcons.Bulb, "Symbols" to Icons.Filled.Favorite, "Flags" to MIcons.Flag)

/** The text without its last whole character; an emoji of several parts counts as one. */
internal fun eraseBefore(t: TextFieldValue): TextFieldValue {
    val s = t.selection; if (!s.collapsed) return TextFieldValue(t.text.removeRange(s.min, s.max), TextRange(s.min)); if (s.min == 0) return t
    val from = android.icu.text.BreakIterator.getCharacterInstance().run { setText(t.text); preceding(s.min) }
    return TextFieldValue(t.text.removeRange(from, s.min), TextRange(from))
}
