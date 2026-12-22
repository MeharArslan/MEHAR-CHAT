package com.mehar.chat.ui

import android.content.Context
import android.graphics.Paint
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import kotlinx.coroutines.Dispatchers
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

/** Categories, search, recent, often used; long press shows skin tones. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EmojiPicker(modifier: Modifier = Modifier, onSearch: (Boolean) -> Unit = {}, pick: (String) -> Unit) {
    val c = LocalContext.current; val groups by produceState<List<EmojiGroup>?>(null) { value = EmojiBook.load(c) }
    var query by remember { mutableStateOf("") }; var tab by remember { mutableIntStateOf(0) }; var tones by remember { mutableStateOf<Emoji?>(null) }
    val recent = remember { EmojiBook.recent(c) }; val often = remember { EmojiBook.frequent(c).take(16) }
    fun choose(e: String) { EmojiBook.used(c, e); pick(e) }
    Column(modifier) {
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).onFocusChanged { onSearch(it.isFocused) }, placeholder = { Text("Search emoji") }, singleLine = true)
        val g = groups
        if (g == null) { Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }; return@Column }
        if (query.isBlank()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            (listOf("Recent") + g.map { it.name }).forEachIndexed { i, n -> FilterChip(tab == i, { tab = i }, { Text(n) }, Modifier.padding(horizontal = 3.dp)) }
        }
        val byText = remember(g) { g.flatMap { it.list }.associateBy { it.text } }
        val shown = remember(g, query, tab) {
            when { query.isNotBlank() -> query.lowercase().trim().split(' ').let { q -> g.flatMap { it.list }.filter { e -> q.all { w -> e.words.split(' ').any { it.startsWith(w) } } }.sortedBy { !it.words.startsWith(q[0]) } }; tab > 0 -> g[tab - 1].list; else -> emptyList() }
        }
        LazyVerticalGrid(GridCells.Adaptive(46.dp), Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(8.dp)) {
            @Composable fun cell(e: String, full: Emoji?) = Box(Modifier.size(46.dp).semantics { contentDescription = full?.words?.substringBefore("  ")?.take(40) ?: e }.combinedClickable(onLongClick = { if (full?.skins?.isNotEmpty() == true) tones = full }, onClick = { choose(e) }), Alignment.Center) { Text(e, fontSize = 26.sp) }
            fun title(t: String) = item(span = { GridItemSpan(maxLineSpan) }) { Text(t, Modifier.padding(8.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (query.isBlank() && tab == 0) {
                if (recent.isEmpty()) title("Emoji you use will be here")
                else { title("Recently used"); items(recent) { cell(it, byText[it]) }; if (often.isNotEmpty()) { title("Often used"); items(often) { cell(it, byText[it]) } } }
            } else if (shown.isEmpty()) title("Nothing found") else items(shown) { cell(it.text, it) }
        }
    }
    tones?.let { e -> Popup(Alignment.Center, onDismissRequest = { tones = null }) { Surface(shape = MaterialTheme.shapes.large, shadowElevation = 8.dp) { Row(Modifier.padding(8.dp)) { (listOf(e.text) + e.skins).forEach { s -> TextButton({ tones = null; choose(s) }, contentPadding = PaddingValues(4.dp), modifier = Modifier.width(48.dp)) { Text(s, fontSize = 26.sp) } } } } } }
}
