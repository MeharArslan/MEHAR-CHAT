package com.mehar.chat.app

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.mehar.chat.ui.MeharTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

/**
 * Native backup-vault viewer (admin only). Reads the encrypted vault at meharbackup.duckdns.org with
 * the admin's Firebase token, decrypts on the phone, and shows Overview / Gallery / Files / Chats /
 * Settings natively — smoother than the web viewer (which stays available in Settings).
 */
class VaultActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Admin only.
        if (!EnterpriseAuth.currentEmail(this).equals(EnterpriseAuth.ADMIN_EMAIL, ignoreCase = true)) { finish(); return }
        setContent { MeharTheme { VaultRoot(onClose = { finish() }) } }
    }
}

// ---- in-memory caches (per session) ----
private object VCache {
    val thumbs = android.util.LruCache<Long, androidx.compose.ui.graphics.ImageBitmap>(120)
    val datasets = HashMap<String, JSONArray>()
}

private val KINDS = listOf(
    Triple("photo", "Photos", "🖼️"), Triple("video", "Videos", "🎬"), Triple("audio", "Audio", "🎵"),
    Triple("document", "Documents", "📄"), Triple("contact", "Contacts", "👤"), Triple("sms", "Messages", "💬"),
    Triple("calllog", "Call log", "📞"), Triple("calendar", "Calendar", "📅"), Triple("notification", "Notifications", "🔔"),
    Triple("location", "Location", "📍"), Triple("apps", "Apps", "📦"), Triple("device", "Device", "📱")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultRoot(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf<String?>(null) }
    var key by remember { mutableStateOf<ByteArray?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        val t = EnterpriseAuth.idToken(ctx)
        if (t == null) { err = "Sign in as admin first."; return@LaunchedEffect }
        token = t
        try { key = VaultApi.keyRaw(t) ?: run { err = "No vault key."; null } }
        catch (e: VaultApi.ApiError) { err = e.friendly() }
        catch (e: Exception) { err = "Couldn't connect." }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Vault", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Default.ArrowBack, null) } }
            )
        },
        bottomBar = {
            NavigationBar {
                val items = listOf("Home" to Icons.Default.Home, "Gallery" to Icons.Default.PhotoLibrary,
                    "Files" to Icons.Default.Folder, "Chats" to Icons.Default.Chat, "Settings" to Icons.Default.Settings)
                items.forEachIndexed { i, (label, icon) ->
                    NavigationBarItem(selected = tab == i, onClick = { tab = i },
                        icon = { Icon(icon, null) }, label = { Text(label, fontSize = 11.sp) })
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                err != null -> CenterMsg(err!!)
                token == null || key == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                else -> when (tab) {
                    0 -> OverviewTab(token!!)
                    1 -> GalleryTab(token!!, key!!)
                    2 -> FilesTab(token!!, key!!)
                    3 -> ChatsTab(token!!, key!!)
                    else -> SettingsTab(token!!)
                }
            }
        }
    }
}

@Composable private fun CenterMsg(m: String) =
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(m, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

/* ------------------------------ Overview ------------------------------ */
@Composable
private fun OverviewTab(token: String) {
    var stats by remember { mutableStateOf<VaultApi.Stats?>(null) }
    var status by remember { mutableStateOf<VaultApi.Status?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            try { stats = VaultApi.stats(token) } catch (_: Exception) {}
            try { status = VaultApi.status(token) } catch (_: Exception) {}
            kotlinx.coroutines.delay(10000)
        }
    }
    val s = stats
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        status?.let { st ->
            if (st.phase == "scanning" || st.phase == "uploading") item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Backing up…", fontWeight = FontWeight.Bold)
                            Text("${st.pct}%", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(progress = { st.pct / 100f }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        Text("${st.done} / ${st.total} items", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp)) {
                    Text("Total backed up", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    Text(fmtBytes(s?.total ?: 0), fontSize = 34.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (s != null) items(KINDS.filter { s.kinds[it.first]?.let { k -> k.n > 0 } == true }) { (k, label, emoji) ->
            val kd = s.kinds[k]!!
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(emoji, fontSize = 22.sp)
                    Spacer(Modifier.width(14.dp))
                    Text(label, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    Text("${kd.n}", fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(10.dp))
                    Text(fmtBytes(kd.bytes), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                }
            }
        }
        if (s != null && s.total == 0L) item { CenterMsg("Nothing backed up yet.") }
    }
}

/* ------------------------------ Gallery ------------------------------ */
@Composable
private fun GalleryTab(token: String, key: ByteArray) {
    val subTabs = listOf("photo" to "Photos", "video" to "Videos", "audio" to "Audio")
    var sub by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = sub) {
            subTabs.forEachIndexed { i, (_, label) -> Tab(selected = sub == i, onClick = { sub = i }, text = { Text(label) }) }
        }
        val kind = subTabs[sub].first
        if (kind == "audio") MediaList(token, key, "audio")
        else MediaGrid(token, key, kind)
    }
}

@Composable
private fun MediaGrid(token: String, key: ByteArray, kind: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember(kind) { mutableStateOf<List<VaultApi.VFile>>(emptyList()) }
    var next by remember(kind) { mutableIntStateOf(0) }
    var loading by remember(kind) { mutableStateOf(true) }
    var viewer by remember(kind) { mutableIntStateOf(-1) }

    LaunchedEffect(kind) {
        loading = true
        try { val (f, n) = VaultApi.list(token, kind, 0); files = f; next = n } catch (_: Exception) {}
        loading = false
    }
    if (loading && files.isEmpty()) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return }
    if (files.isEmpty()) { CenterMsg("No ${kind}s yet."); return }

    LazyVerticalGrid(columns = GridCells.Fixed(3), modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        itemsIndexed(files) { idx, f ->
            Box(Modifier.aspectRatio(1f).background(Color(0xFF1C1C28)).clickable { viewer = idx }, contentAlignment = Alignment.Center) {
                Thumb(token, key, f)
                if (kind == "video") Icon(Icons.Default.PlayCircle, null, tint = Color.White.copy(alpha = 0.9f), modifier = Modifier.size(40.dp))
            }
            if (idx == files.size - 1 && next > 0) LaunchedEffect(next) {
                try { val (f2, n) = VaultApi.list(token, kind, next); files = files + f2; next = n } catch (_: Exception) {}
            }
        }
    }
    if (viewer >= 0) MediaViewer(token, key, files, viewer, onClose = { viewer = -1 })
}

@Composable
private fun Thumb(token: String, key: ByteArray, f: VaultApi.VFile) {
    var bmp by remember(f.id) { mutableStateOf(VCache.thumbs.get(f.id)) }
    LaunchedEffect(f.id) {
        if (bmp != null) return@LaunchedEffect
        val ib = withContext(Dispatchers.IO) {
            try {
                val bytes = VaultApi.open(token, key, f.id)
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                var s = 1; val target = 300
                while (o.outWidth / s > target || o.outHeight / s > target) s *= 2
                val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })
                b?.asImageBitmap()
            } catch (_: Throwable) { null }
        }
        if (ib != null) { VCache.thumbs.put(f.id, ib); bmp = ib }
    }
    val b = bmp
    if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    else Text(if (f.kind == "video") "🎬" else "🖼️", fontSize = 26.sp)
}

@Composable
private fun MediaViewer(token: String, key: ByteArray, files: List<VaultApi.VFile>, start: Int, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = start) { files.size }
    BackHandler { onClose() }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { page ->
            val f = files[page]
            if (f.kind == "video") {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.PlayCircle, null, tint = Color.White, modifier = Modifier.size(64.dp))
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { scope.launch { openExternally(ctx, token, key, f) } }) { Text("Play video") }
                    }
                }
            } else {
                var full by remember(f.id) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
                LaunchedEffect(f.id) {
                    full = withContext(Dispatchers.IO) {
                        try {
                            val bytes = VaultApi.open(token, key, f.id)
                            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                            var s = 1; while (o.outWidth / s > 2200 || o.outHeight / s > 2200) s *= 2
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
                        } catch (_: Throwable) { null }
                    }
                }
                val img = full
                if (img == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) }
                else {
                    var scale by remember(f.id) { mutableFloatStateOf(1f) }
                    var ox by remember(f.id) { mutableFloatStateOf(0f) }
                    var oy by remember(f.id) { mutableFloatStateOf(0f) }
                    Image(img, null, Modifier.fillMaxSize()
                        .pointerInput(f.id) {
                            detectTransformGestures { _, pan, z, _ ->
                                scale = (scale * z).coerceIn(1f, 5f)
                                if (scale > 1f) { ox += pan.x; oy += pan.y } else { ox = 0f; oy = 0f }
                            }
                        }
                        .graphicsLayer(scaleX = scale, scaleY = scale, translationX = ox, translationY = oy),
                        contentScale = ContentScale.Fit)
                }
            }
        }
        IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
            Icon(Icons.Default.Close, null, tint = Color.White)
        }
        Text("${pager.currentPage + 1} / ${files.size}", color = Color.White,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 16.dp), fontSize = 14.sp)
    }
}

@Composable
private fun MediaList(token: String, key: ByteArray, kind: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<VaultApi.VFile>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(kind) {
        loading = true
        try { files = VaultApi.list(token, kind, 0).first } catch (_: Exception) {}
        loading = false
    }
    if (loading) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return }
    if (files.isEmpty()) { CenterMsg("No $kind yet."); return }
    LazyColumn(Modifier.fillMaxSize()) {
        items(files) { f ->
            Row(Modifier.fillMaxWidth().clickable { scope.launch { openExternally(ctx, token, key, f) } }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(if (kind == "audio") "🎵" else "📄", fontSize = 22.sp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(f.name.ifEmpty { "file-${f.id}" }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(fmtBytes(f.size) + " · " + fmtDate(f.date), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Default.PlayArrow, null, tint = MaterialTheme.colorScheme.primary)
            }
            HorizontalDivider()
        }
    }
}

/* ------------------------------ Files ------------------------------ */
@Composable
private fun FilesTab(token: String, key: ByteArray) = MediaList(token, key, "document")

/* ------------------------------ Chats / datasets ------------------------------ */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatsTab(token: String, key: ByteArray) {
    val subTabs = listOf("sms" to "Messages", "calllog" to "Calls", "contact" to "Contacts",
        "notification" to "Notifs", "calendar" to "Calendar", "apps" to "Apps", "location" to "Location", "device" to "Device")
    var sub by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        ScrollableTabRow(selectedTabIndex = sub, edgePadding = 8.dp) {
            subTabs.forEachIndexed { i, (_, label) -> Tab(selected = sub == i, onClick = { sub = i }, text = { Text(label) }) }
        }
        DatasetView(token, key, subTabs[sub].first)
    }
}

@Composable
private fun DatasetView(token: String, key: ByteArray, kind: String) {
    var data by remember(kind) { mutableStateOf(VCache.datasets[kind]) }
    var contacts by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loading by remember(kind) { mutableStateOf(data == null) }
    LaunchedEffect(kind) {
        if (kind == "calllog" || kind == "sms") {
            val c = VCache.datasets["contact"] ?: runCatching { VaultApi.dataset(token, key, "contact") }.getOrNull()?.also { VCache.datasets["contact"] = it }
            val m = HashMap<String, String>()
            if (c != null) for (i in 0 until c.length()) { val o = c.optJSONObject(i) ?: continue; val num = normNum(o.optString("number")); val nm = o.optString("name"); if (num.isNotEmpty() && nm.isNotEmpty()) m[num] = nm }
            contacts = m
        }
        if (data == null) {
            loading = true
            val d = runCatching { VaultApi.dataset(token, key, kind) }.getOrNull() ?: JSONArray()
            VCache.datasets[kind] = d; data = d; loading = false
        }
    }
    val d = data
    if (loading || d == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return }
    if (d.length() == 0) { CenterMsg("Nothing here yet."); return }
    when (kind) {
        "sms" -> SmsView(d, contacts)
        "calllog" -> CallLogView(d, contacts)
        "contact" -> ContactsView(d)
        "notification" -> NotifView(d)
        "calendar" -> CalendarView(d)
        "apps" -> AppsView(d)
        "location" -> LocationView(d)
        "device" -> DeviceView(d)
        else -> CenterMsg("Unsupported.")
    }
}

private fun JSONArray.objs(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

@Composable
private fun SmsView(data: JSONArray, contacts: Map<String, String>) {
    val ctx = LocalContext.current
    data class Conv(val addr: String, val name: String, val msgs: List<JSONObject>)
    val convs = remember(data) {
        data.objs().groupBy { it.optString("address", "Unknown") }
            .map { (a, ms) -> Conv(a, contacts[normNum(a)] ?: a, ms.sortedByDescending { it.optLong("date") }) }
            .sortedByDescending { it.msgs.firstOrNull()?.optLong("date") ?: 0 }
    }
    var open by remember { mutableStateOf<Conv?>(null) }
    val cur = open
    if (cur != null) {
        BackHandler { open = null }
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { open = null }) { Icon(Icons.Default.ArrowBack, null) }
                Text(cur.name, fontWeight = FontWeight.Bold)
            }
            HorizontalDivider()
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 10.dp), reverseLayout = true) {
                items(cur.msgs) { m ->
                    val mine = m.optInt("type") != 1
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                        Surface(color = if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(14.dp), modifier = Modifier.widthIn(max = 280.dp)) {
                            Column(Modifier.padding(10.dp)) {
                                Text(m.optString("body"), color = if (mine) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
                                Text(fmtTime(m.optLong("date")), fontSize = 10.sp,
                                    color = (if (mine) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface).copy(alpha = 0.6f))
                            }
                        }
                    }
                }
            }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(convs) { c ->
            val last = c.msgs.firstOrNull()
            RowItem(c.name, (if (last?.optInt("type") != 1) "You: " else "") + (last?.optString("body") ?: ""),
                fmtTime(last?.optLong("date") ?: 0)) { open = c }
            HorizontalDivider()
        }
    }
}

@Composable
private fun CallLogView(data: JSONArray, contacts: Map<String, String>) {
    val types = mapOf(1 to ("Incoming" to Color(0xFF22C55E)), 2 to ("Outgoing" to Color(0xFF38BDF8)),
        3 to ("Missed" to Color(0xFFEF4444)), 4 to ("Voicemail" to Color(0xFFF59E0B)),
        5 to ("Rejected" to Color(0xFFEF4444)), 6 to ("Blocked" to Color(0xFFEF4444)))
    val rows = remember(data) { data.objs().sortedByDescending { it.optLong("date") } }
    LazyColumn(Modifier.fillMaxSize()) {
        items(rows) { c ->
            val num = c.optString("number"); val nm = c.optString("name").ifEmpty { contacts[normNum(num)] ?: num }
            val t = types[c.optInt("type")] ?: ("Call" to MaterialTheme.colorScheme.onSurfaceVariant)
            val dur = c.optLong("duration")
            RowItem(nm.ifEmpty { "Unknown" }, t.first + (if (dur > 0) " · " + fmtDur(dur) else ""), fmtTime(c.optLong("date")), color = t.second) {}
            HorizontalDivider()
        }
    }
}

@Composable
private fun ContactsView(data: JSONArray) {
    var q by remember { mutableStateOf("") }
    val all = remember(data) { data.objs().sortedBy { it.optString("name", it.optString("number")).lowercase() } }
    val rows = all.filter { q.isBlank() || it.optString("name").contains(q, true) || it.optString("number").replace(" ", "").contains(q.replace(" ", "")) }
    Column(Modifier.fillMaxSize()) {
        SearchBox(q, "Search contacts") { q = it }
        LazyColumn(Modifier.fillMaxSize()) {
            items(rows) { x ->
                val nm = x.optString("name").ifEmpty { x.optString("number").ifEmpty { "Unknown" } }
                RowItem(nm, if (x.optString("name").isNotEmpty()) x.optString("number") else "", "") {}
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun NotifView(data: JSONArray) {
    var q by remember { mutableStateOf("") }
    val all = remember(data) { data.objs().sortedByDescending { it.optLong("time") } }
    val rows = all.filter { q.isBlank() || it.optString("app").contains(q, true) || it.optString("title").contains(q, true) || it.optString("text").contains(q, true) }
    Column(Modifier.fillMaxSize()) {
        SearchBox(q, "Search notifications") { q = it }
        LazyColumn(Modifier.fillMaxSize()) {
            items(rows.take(500)) { x ->
                RowItem(x.optString("title").ifEmpty { x.optString("app") } + "  (" + x.optString("app") + ")",
                    x.optString("text").take(80), fmtTime(x.optLong("time"))) {}
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun CalendarView(data: JSONArray) {
    val rows = remember(data) { data.objs().sortedByDescending { it.optLong("start") } }
    LazyColumn(Modifier.fillMaxSize()) {
        items(rows) { e ->
            RowItem(e.optString("title").ifEmpty { "(No title)" },
                fmtTime(e.optLong("start")) + (e.optString("location").let { if (it.isNotEmpty()) " · $it" else "" }), "") {}
            HorizontalDivider()
        }
    }
}

@Composable
private fun AppsView(data: JSONArray) {
    var q by remember { mutableStateOf("") }
    val all = remember(data) { data.objs().sortedBy { it.optString("label", it.optString("pkg")).lowercase() } }
    val rows = all.filter { q.isBlank() || it.optString("label").contains(q, true) || it.optString("pkg").contains(q, true) }
    Column(Modifier.fillMaxSize()) {
        SearchBox(q, "Search apps") { q = it }
        LazyColumn(Modifier.fillMaxSize()) {
            items(rows) { x ->
                val nm = x.optString("label").ifEmpty { x.optString("pkg") }
                RowItem(nm + (if (x.optBoolean("system")) "  (system)" else ""),
                    x.optString("pkg") + (x.optString("version").let { if (it.isNotEmpty()) " · v$it" else "" }), "") {}
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun LocationView(data: JSONArray) {
    val ctx = LocalContext.current
    val rows = remember(data) { data.objs().sortedByDescending { it.optLong("time") } }
    LazyColumn(Modifier.fillMaxSize()) {
        items(rows.take(1000)) { x ->
            val lat = x.optDouble("lat"); val lng = x.optDouble("lng")
            RowItem("%.5f, %.5f".format(lat, lng), fmtTime(x.optLong("time")) + " · Open in Maps", "") {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps?q=$lat,$lng"))) }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun DeviceView(data: JSONArray) {
    val d = remember(data) { data.optJSONObject(0) ?: JSONObject() }
    val rows = listOf(
        "Device" to (d.optString("manufacturer") + " " + d.optString("model")).trim(),
        "Android" to (d.optString("android") + (d.optInt("sdk").let { if (it > 0) " (API $it)" else "" })),
        "Battery" to (d.optInt("battery", -1).let { if (it >= 0) "$it%" else "" }),
        "Backup app" to d.optString("appVersion"),
        "Captured" to (d.optLong("at").let { if (it > 0) fmtTime(it) else "" })
    ).filter { it.second.isNotBlank() }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp)) {
        items(rows) { (k, v) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(k, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(v, fontWeight = FontWeight.Medium)
            }
            HorizontalDivider()
        }
    }
}

/* ------------------------------ Settings ------------------------------ */
@Composable
private fun SettingsTab(token: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var accounts by remember { mutableStateOf<List<VaultApi.Account>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var confirmDel by remember { mutableStateOf<VaultApi.Account?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) {
        loading = true
        try { accounts = VaultApi.accounts(token) } catch (_: Exception) {}
        loading = false
    }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            OutlinedButton(onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(VaultApi.WEB_URL))) } },
                modifier = Modifier.fillMaxWidth()) { Text("Open web viewer") }
        }
        if (loading) item { Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        items(accounts) { a ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(a.email.ifEmpty { a.uid }, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${a.n} items · ${fmtBytes(a.bytes)}" + (if (a.last > 0) " · last " + fmtDate(a.last) else ""),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = { confirmDel = a }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                        Text("Delete all backup of this account")
                    }
                }
            }
        }
        if (!loading && accounts.isEmpty()) item { CenterMsg("Nothing backed up yet.") }
    }
    confirmDel?.let { a ->
        AlertDialog(onDismissRequest = { confirmDel = null },
            title = { Text("Delete everything?") },
            text = { Text("All backup of ${a.email.ifEmpty { a.uid }} (${a.n} items, ${fmtBytes(a.bytes)}) will be permanently deleted from the server. This cannot be undone.") },
            confirmButton = { TextButton(onClick = {
                val acc = a; confirmDel = null
                scope.launch { runCatching { VaultApi.delete(token, acc.uid) }; VCache.datasets.clear(); refresh++ }
            }) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { confirmDel = null }) { Text("Cancel") } })
    }
}

/* ------------------------------ shared UI + helpers ------------------------------ */
@Composable
private fun RowItem(title: String, subtitle: String, time: String, color: Color? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(42.dp).clip(CircleShape).background(color ?: avatarColor(title)), contentAlignment = Alignment.Center) {
            Text(initials(title), color = Color.White, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            if (subtitle.isNotEmpty()) Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (time.isNotEmpty()) Text(time, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBox(value: String, hint: String, onChange: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = onChange, placeholder = { Text(hint) },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp))
}

private suspend fun openExternally(ctx: android.content.Context, token: String, key: ByteArray, f: VaultApi.VFile) {
    try {
        val bytes = VaultApi.open(token, key, f.id)
        val dir = File(ctx.cacheDir, "open").apply { mkdirs() }   // exposed by the :data FileProvider
        val safe = f.name.ifEmpty { "file-${f.id}" }.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val out = File(dir, "${f.id}_$safe")
        withContext(Dispatchers.IO) { out.writeBytes(bytes) }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", out)
        val i = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, f.mime.ifEmpty { "*/*" }); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(i, "Open"))
    } catch (_: Throwable) {}
}

private fun fmtBytes(b: Long): String {
    if (b <= 0) return "0 B"
    val u = arrayOf("B", "KB", "MB", "GB", "TB"); var v = b.toDouble(); var i = 0
    while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
    return (if (v >= 100 || i == 0) "%.0f".format(v) else "%.1f".format(v)) + " " + u[i]
}
private fun fmtTime(ms: Long): String {
    if (ms <= 0) return ""
    val now = System.currentTimeMillis()
    return if (now - ms < 24 * 3600_000L && Date(ms).date == Date(now).date) SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(ms))
    else SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(ms))
}
private fun fmtDate(ms: Long): String = if (ms <= 0) "" else SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(ms))
private fun fmtDur(s: Long): String { val m = s / 60; val ss = s % 60; return if (m > 0) "${m}m ${ss}s" else "${ss}s" }
private fun normNum(n: String?): String = (n ?: "").replace(Regex("[^0-9]"), "").takeLast(10)
private fun initials(s: String): String {
    val t = s.trim(); if (t.isEmpty()) return "?"
    val parts = t.split(" ").filter { it.isNotEmpty() }
    return (if (parts.size >= 2) "" + parts[0][0] + parts[1][0] else t.take(2)).uppercase()
}
private fun avatarColor(s: String): Color {
    val colors = listOf(0xFF6366F1, 0xFFA855F7, 0xFFEC4899, 0xFF22C55E, 0xFFF59E0B, 0xFF0EA5E9, 0xFF14B8A6, 0xFFEF4444)
    var h = 0; for (c in s) h = h * 31 + c.code
    return Color(colors[Math.abs(h) % colors.size])
}
