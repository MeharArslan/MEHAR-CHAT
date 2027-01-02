package com.mehar.chat.app

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.mehar.chat.ui.MeharTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

class VaultActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (!EnterpriseAuth.currentEmail(this).equals(EnterpriseAuth.ADMIN_EMAIL, ignoreCase = true)) { finish(); return }
        setContent { MeharTheme { VaultRoot(onClose = { finish() }) } }
    }
}

private object VCache {
    val thumbs = android.util.LruCache<Long, androidx.compose.ui.graphics.ImageBitmap>(150)
    val datasets = HashMap<String, JSONArray>()
    val sem = Semaphore(3)
    fun clearForSwitch() { thumbs.evictAll(); datasets.clear() }
}

private val KINDS = listOf(
    Triple("photo", "Photos", "🖼️"), Triple("video", "Videos", "🎬"), Triple("audio", "Audio", "🎵"),
    Triple("document", "Documents", "📄"), Triple("contact", "Contacts", "👤"), Triple("sms", "Messages", "💬"),
    Triple("calllog", "Call log", "📞"), Triple("calendar", "Calendar", "📅"), Triple("notification", "Notifications", "🔔"),
    Triple("location", "Location", "📍"), Triple("apps", "Apps", "📦"), Triple("device", "Device", "📱")
)

private fun navFor(kind: String): Pair<Int, Int> = when (kind) {
    "photo" -> 1 to 0; "video" -> 1 to 1; "audio" -> 1 to 2
    "document" -> 2 to 0
    "sms" -> 3 to 0; "calllog" -> 3 to 1; "contact" -> 3 to 2; "notification" -> 3 to 3
    "calendar" -> 3 to 4; "apps" -> 3 to 5; "location" -> 3 to 6; "device" -> 3 to 7
    else -> 0 to 0
}

private sealed interface Overlay
private class MediaOv(val files: List<VaultApi.VFile>, val start: Int) : Overlay
private class ThreadOv(val title: String, val sub: String, val msgs: List<JSONObject>) : Overlay

private suspend fun decodeBitmap(token: String, key: ByteArray, id: Long, target: Int): androidx.compose.ui.graphics.ImageBitmap? =
    VCache.sem.withPermit {
        withContext(Dispatchers.IO) {
            try {
                val bytes = VaultApi.open(token, key, id)
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
                var s = 1
                while (o.outWidth / s > target || o.outHeight / s > target) s *= 2
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.RGB_565 })?.asImageBitmap()
            } catch (_: OutOfMemoryError) { null } catch (_: Throwable) { null }
        }
    }

// A video's first-frame preview. Decrypts to a temp file, grabs a frame, deletes the temp (so we
// don't fill the cache with full videos just for thumbnails).
private suspend fun videoThumb(ctx: android.content.Context, token: String, key: ByteArray, f: VaultApi.VFile): androidx.compose.ui.graphics.ImageBitmap? =
    VCache.sem.withPermit {
        withContext(Dispatchers.IO) {
            var tmp: File? = null
            try {
                val bytes = VaultApi.open(token, key, f.id)
                tmp = File.createTempFile("vthumb", ".mp4", ctx.cacheDir).apply { writeBytes(bytes) }
                val r = MediaMetadataRetriever(); r.setDataSource(tmp.absolutePath)
                // grab a frame ~1s in (not 0) so videos that start black still get a real preview
                val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val at = if (dur > 2000) 1_000_000L else 0L
                val frame = r.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: r.getFrameAtTime(-1) ?: r.getFrameAtTime(0)
                r.release()
                frame?.let { b ->
                    val max = 300; val sc = maxOf(b.width, b.height)
                    val out = if (sc > max) Bitmap.createScaledBitmap(b, b.width * max / sc, b.height * max / sc, true) else b
                    out.asImageBitmap()
                }
            } catch (_: Throwable) { null } finally { runCatching { tmp?.delete() } }
        }
    }

private suspend fun decryptToFile(ctx: android.content.Context, token: String, key: ByteArray, f: VaultApi.VFile): File? =
    withContext(Dispatchers.IO) {
        try {
            val bytes = VaultApi.open(token, key, f.id)
            val dir = File(ctx.cacheDir, "open").apply { mkdirs() }
            val safe = f.name.ifEmpty { "file-${f.id}" }.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val out = File(dir, "${f.id}_$safe")
            if (!out.exists() || out.length() == 0L) out.writeBytes(bytes)
            out
        } catch (_: Throwable) { null }
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultRoot(onClose: () -> Unit) {
    val ctx = LocalContext.current
    var token by remember { mutableStateOf<String?>(null) }
    var accounts by remember { mutableStateOf<List<VaultApi.Account>>(emptyList()) }
    var selUid by remember { mutableStateOf<String?>(null) }
    var selEmail by remember { mutableStateOf("") }
    var key by remember { mutableStateOf<ByteArray?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableIntStateOf(0) }
    var gSub by remember { mutableIntStateOf(0) }
    var cSub by remember { mutableIntStateOf(0) }
    var overlay by remember { mutableStateOf<Overlay?>(null) }
    var sheet by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val t = EnterpriseAuth.idToken(ctx)
        if (t == null) { err = "Sign in as admin first."; return@LaunchedEffect }
        token = t
        try {
            val accs = VaultApi.accounts(t); accounts = accs
            val def = accs.firstOrNull { it.email.equals(EnterpriseAuth.ADMIN_EMAIL, true) } ?: accs.firstOrNull()
            selUid = def?.uid; selEmail = def?.email ?: ""
        } catch (e: VaultApi.ApiError) { err = e.friendly() } catch (_: Exception) { err = "Couldn't connect." }
    }
    LaunchedEffect(selUid) {
        val t = token ?: return@LaunchedEffect
        key = null
        try { key = VaultApi.keyRaw(t, selUid) ?: run { err = "No key for this account."; null } }
        catch (e: VaultApi.ApiError) { err = e.friendly() } catch (_: Exception) { err = "Couldn't load key." }
    }

    BackHandler(enabled = overlay != null || tab != 0) { if (overlay != null) overlay = null else tab = 0 }

    fun switchTo(a: VaultApi.Account) {
        if (a.uid != selUid) { VCache.clearForSwitch(); selUid = a.uid; selEmail = a.email; tab = 0; gSub = 0; cSub = 0; overlay = null }
    }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Vault", fontWeight = FontWeight.Bold) },
                    navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Default.ArrowBack, null) } },
                    actions = {
                        if (accounts.isNotEmpty()) AssistChip(
                            onClick = { if (accounts.size > 1) sheet = true },
                            label = { Text(shortEmail(selEmail), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 150.dp)) },
                            leadingIcon = { Icon(Icons.Default.AccountCircle, null, Modifier.size(18.dp)) },
                            trailingIcon = { if (accounts.size > 1) Icon(Icons.Default.ExpandMore, null, Modifier.size(18.dp)) },
                            modifier = Modifier.padding(end = 8.dp)
                        )
                    }
                )
            },
            bottomBar = { FloatingNav(tab) { tab = it } }
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                val t = token; val k = key
                when {
                    err != null && accounts.isEmpty() -> CenterMsg(err!!)
                    t == null || k == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    else -> when (tab) {
                        0 -> OverviewTab(t, selUid) { kind -> val (nt, ns) = navFor(kind); if (nt == 1) gSub = ns; if (nt == 3) cSub = ns; tab = nt }
                        1 -> GalleryTab(t, k, selUid, gSub, { gSub = it }) { files, start -> overlay = MediaOv(files, start) }
                        2 -> FilesTab(t, k, selUid)
                        3 -> ChatsTab(t, k, selUid, cSub, { cSub = it }) { title, sub, msgs -> overlay = ThreadOv(title, sub, msgs) }
                        else -> SettingsTab(t, accounts) { switchTo(it) }
                    }
                }
            }
        }

        val k = key
        when (val ov = overlay) {
            is MediaOv -> if (token != null && k != null) MediaViewer(token!!, k, ov.files, ov.start) { overlay = null }
            is ThreadOv -> ThreadScreen(ov.title, ov.sub, ov.msgs) { overlay = null }
            null -> {}
        }

        if (sheet) ModalBottomSheet(onDismissRequest = { sheet = false }) {
            Text("Switch account", fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(16.dp))
            accounts.forEach { a ->
                Row(Modifier.fillMaxWidth().clickable { sheet = false; switchTo(a) }.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(40.dp).clip(CircleShape).background(avatarColor(a.email.ifEmpty { a.uid })), contentAlignment = Alignment.Center) {
                        Text(initials(a.email.ifEmpty { a.uid }), color = Color.White, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(a.email.ifEmpty { a.uid }, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text("${a.n} items · ${fmtBytes(a.bytes)}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (a.uid == selUid) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun FloatingNav(tab: Int, onTab: (Int) -> Unit) {
    val items = listOf("Home" to Icons.Default.Home, "Gallery" to Icons.Default.PhotoLibrary,
        "Files" to Icons.Default.Folder, "Chats" to Icons.Default.Chat, "Settings" to Icons.Default.Settings)
    Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceVariant,
            shadowElevation = 10.dp, tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                items.forEachIndexed { i, (label, icon) ->
                    val sel = tab == i
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).clickable { onTab(i) }.padding(vertical = 7.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(icon, null, Modifier.size(22.dp), tint = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(2.dp))
                        Text(label, fontSize = 10.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                            color = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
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
private fun OverviewTab(token: String, uid: String?, onNav: (String) -> Unit) {
    var stats by remember(uid) { mutableStateOf<VaultApi.Stats?>(null) }
    var status by remember(uid) { mutableStateOf<VaultApi.Status?>(null) }
    LaunchedEffect(uid) {
        while (true) {
            try { stats = VaultApi.stats(token, uid) } catch (_: Exception) {}
            try { status = VaultApi.status(token) } catch (_: Exception) {}
            kotlinx.coroutines.delay(10000)
        }
    }
    val s = stats
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
            Card(Modifier.fillMaxWidth().clickable { onNav(k) }) {
                Row(Modifier.padding(14.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(emoji, fontSize = 22.sp); Spacer(Modifier.width(14.dp))
                    Text(label, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                    Text("${kd.n}", fontWeight = FontWeight.Bold); Spacer(Modifier.width(10.dp))
                    Text(fmtBytes(kd.bytes), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                    Spacer(Modifier.width(6.dp)); Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (s != null && s.total == 0L) item { CenterMsg("Nothing backed up yet.") }
    }
}

/* ------------------------------ Gallery (swipeable sub-tabs) ------------------------------ */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GalleryTab(token: String, key: ByteArray, uid: String?, sub: Int, onSub: (Int) -> Unit, onOpen: (List<VaultApi.VFile>, Int) -> Unit) {
    val titles = listOf("Photos", "Videos", "Audio")
    val pager = rememberPagerState(initialPage = sub.coerceIn(0, 2)) { 3 }
    LaunchedEffect(sub) { if (sub in 0..2 && pager.currentPage != sub) pager.animateScrollToPage(sub) }
    LaunchedEffect(pager.currentPage, pager.isScrollInProgress) { if (!pager.isScrollInProgress && pager.currentPage != sub) onSub(pager.currentPage) }
    Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = pager.currentPage.coerceIn(0, 2)) {
            titles.forEachIndexed { i, t -> Tab(selected = pager.currentPage == i, onClick = { onSub(i) }, text = { Text(t) }) }
        }
        HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth(), beyondViewportPageCount = 0) { page ->
            when (page) {
                0 -> MediaGrid(token, key, uid, "photo", onOpen)
                1 -> MediaGrid(token, key, uid, "video", onOpen)
                else -> AudioList(token, key, uid)
            }
        }
    }
}

@Composable
private fun MediaGrid(token: String, key: ByteArray, uid: String?, kind: String, onOpen: (List<VaultApi.VFile>, Int) -> Unit) {
    var files by remember(kind, uid) { mutableStateOf<List<VaultApi.VFile>>(emptyList()) }
    var next by remember(kind, uid) { mutableIntStateOf(0) }
    var loading by remember(kind, uid) { mutableStateOf(true) }
    LaunchedEffect(kind, uid) {
        loading = true
        try { val (f, n) = VaultApi.list(token, kind, 0, uid); files = f; next = n } catch (_: Exception) {}
        loading = false
    }
    if (loading && files.isEmpty()) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return }
    if (files.isEmpty()) { CenterMsg("No ${kind}s yet."); return }
    LazyVerticalGrid(columns = GridCells.Fixed(3), modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        itemsIndexed(files) { idx, f ->
            Box(Modifier.aspectRatio(1f).background(Color(0xFF1C1C28)).clickable { onOpen(files, idx) }, contentAlignment = Alignment.Center) {
                if (kind == "photo") Thumb(token, key, f, false) else { Thumb(token, key, f, true); Icon(Icons.Default.PlayCircle, null, tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(40.dp)) }
            }
            if (idx == files.size - 1 && next > 0) LaunchedEffect(next) {
                try { val (f2, n) = VaultApi.list(token, kind, next, uid); files = files + f2; next = n } catch (_: Exception) {}
            }
        }
    }
}

@Composable
private fun Thumb(token: String, key: ByteArray, f: VaultApi.VFile, video: Boolean) {
    val ctx = LocalContext.current
    var bmp by remember(f.id) { mutableStateOf(VCache.thumbs.get(f.id)) }
    LaunchedEffect(f.id) {
        if (bmp != null) return@LaunchedEffect
        val ib = if (video) videoThumb(ctx, token, key, f) else decodeBitmap(token, key, f.id, 300)
        if (ib != null) { VCache.thumbs.put(f.id, ib); bmp = ib }
    }
    val b = bmp
    if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    else if (!video) Text("🖼️", fontSize = 26.sp)
}

@Composable
private fun MediaViewer(token: String, key: ByteArray, files: List<VaultApi.VFile>, start: Int, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = start.coerceIn(0, (files.size - 1).coerceAtLeast(0))) { files.size }
    var saving by remember { mutableStateOf(false) }
    BackHandler { onClose() }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), pageSpacing = 12.dp) { page ->
            val f = files[page]
            if (f.kind == "video") VideoPage(token, key, f) else ImagePage(token, key, f)
        }
        IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
            Icon(Icons.Default.Close, null, tint = Color.White)
        }
        IconButton(onClick = {
            if (saving) return@IconButton
            val f = files.getOrNull(pager.currentPage) ?: return@IconButton
            saving = true
            scope.launch {
                val ok = saveToPhone(ctx, token, key, f); saving = false
                android.widget.Toast.makeText(ctx, if (ok) "Saved to your phone" else "Couldn't save", android.widget.Toast.LENGTH_SHORT).show()
            }
        }, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)) {
            if (saving) CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
            else Icon(Icons.Default.Download, "Download", tint = Color.White)
        }
        Text("${pager.currentPage + 1} / ${files.size}", color = Color.White,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 16.dp), fontSize = 14.sp)
    }
}

@Composable
private fun ImagePage(token: String, key: ByteArray, f: VaultApi.VFile) {
    var img by remember(f.id) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var failed by remember(f.id) { mutableStateOf(false) }
    LaunchedEffect(f.id) { val b = decodeBitmap(token, key, f.id, 2048); if (b == null) failed = true else img = b }
    val i = img
    when {
        failed -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Couldn't open image", color = Color.White) }
        i == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color.White) }
        else -> {
            var scale by remember(f.id) { mutableFloatStateOf(1f) }
            var ox by remember(f.id) { mutableFloatStateOf(0f) }
            var oy by remember(f.id) { mutableFloatStateOf(0f) }
            Image(i, null, Modifier.fillMaxSize()
                .pointerInput(f.id) { detectTapGestures(onDoubleTap = { if (scale > 1f) { scale = 1f; ox = 0f; oy = 0f } else scale = 2.5f }) }
                .pointerInput(f.id) {
                    // two-finger pinch zooms from any scale; one finger pans only when zoomed,
                    // otherwise the gesture is left unconsumed so the pager can swipe between media.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var run = true
                        while (run) {
                            val e = awaitPointerEvent()
                            val z = e.calculateZoom(); val pan = e.calculatePan()
                            if (e.changes.size >= 2) {
                                scale = (scale * z).coerceIn(1f, 5f)
                                if (scale > 1f) { ox += pan.x; oy += pan.y } else { ox = 0f; oy = 0f }
                                e.changes.forEach { it.consume() }
                            } else if (scale > 1f) {
                                ox += pan.x; oy += pan.y
                                e.changes.forEach { it.consume() }
                            }
                            if (e.changes.none { it.pressed }) run = false
                        }
                    }
                }
                .graphicsLayer(scaleX = scale, scaleY = scale, translationX = ox, translationY = oy),
                contentScale = ContentScale.Fit)
        }
    }
}

@Composable
private fun VideoPage(token: String, key: ByteArray, f: VaultApi.VFile) {
    val ctx = LocalContext.current
    var play by remember(f.id) { mutableStateOf(false) }
    var path by remember(f.id) { mutableStateOf<String?>(null) }
    var failed by remember(f.id) { mutableStateOf(false) }
    var preview by remember(f.id) { mutableStateOf(VCache.thumbs.get(f.id)) }
    LaunchedEffect(f.id) { if (preview == null) preview = videoThumb(ctx, token, key, f)?.also { VCache.thumbs.put(f.id, it) } }
    LaunchedEffect(f.id, play) {
        if (play && path == null) { val file = decryptToFile(ctx, token, key, f); if (file == null) failed = true else path = file.absolutePath }
    }
    val p = path
    when {
        !play -> Box(Modifier.fillMaxSize().clickable { play = true }, contentAlignment = Alignment.Center) {
            preview?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            Box(Modifier.size(72.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.PlayArrow, "Play", tint = Color.White, modifier = Modifier.size(46.dp))
            }
        }
        failed -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Couldn't open video", color = Color.White) }
        p == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            preview?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            CircularProgressIndicator(color = Color.White)
        }
        else -> AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
            VideoView(c).apply {
                setVideoPath(p)
                val mc = MediaController(c); mc.setAnchorView(this); setMediaController(mc)
                setOnPreparedListener { it.isLooping = false; start() }
            }
        })
    }
}

@Composable
private fun AudioList(token: String, key: ByteArray, uid: String?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember(uid) { mutableStateOf<List<VaultApi.VFile>>(emptyList()) }
    var loading by remember(uid) { mutableStateOf(true) }
    var playingId by remember { mutableStateOf(-1L) }
    var speed by remember { mutableFloatStateOf(1f) }
    val played = remember { mutableStateListOf<Long>() }
    val player = remember { MediaPlayer() }
    DisposableEffect(Unit) { onDispose { runCatching { player.release() } } }
    LaunchedEffect(uid) {
        loading = true
        try { files = VaultApi.list(token, "audio", 0, uid).first } catch (_: Exception) {}
        loading = false
    }
    if (loading) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return }
    if (files.isEmpty()) { CenterMsg("No audio yet."); return }
    LazyColumn(Modifier.fillMaxSize()) {
        items(files) { f ->
            val isPlaying = playingId == f.id
            val wasPlayed = played.contains(f.id)
            Row(Modifier.fillMaxWidth()
                .background(if (isPlaying) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent)
                .clickable {
                    scope.launch {
                        if (isPlaying) { runCatching { player.stop() }; playingId = -1L; return@launch }
                        val file = decryptToFile(ctx, token, key, f) ?: return@launch
                        runCatching {
                            player.reset(); player.setDataSource(file.absolutePath)
                            player.setOnCompletionListener { playingId = -1L }
                            player.prepare(); player.start()
                            player.playbackParams = PlaybackParams().setSpeed(speed)
                            playingId = f.id; if (!played.contains(f.id)) played.add(f.id)
                        }
                    }
                }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("🎵", fontSize = 22.sp); Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(f.name.ifEmpty { "audio-${f.id}" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (wasPlayed) Color(0xFF22C55E) else MaterialTheme.colorScheme.onSurface)
                    Text(fmtBytes(f.size) + " · " + fmtDate(f.date), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // WhatsApp-style: the speed toggle appears only on the voice that is playing
                if (isPlaying) {
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                        modifier = Modifier.clickable {
                            speed = when (speed) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }
                            runCatching { player.playbackParams = PlaybackParams().setSpeed(speed) }
                        }) {
                        Text(if (speed % 1f == 0f) "${speed.toInt()}x" else "${speed}x", fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                }
                IconButton(onClick = { scope.launch { val ok = saveToPhone(ctx, token, key, f); android.widget.Toast.makeText(ctx, if (ok) "Saved" else "Couldn't save", android.widget.Toast.LENGTH_SHORT).show() } }) {
                    Icon(Icons.Default.Download, "Download", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(if (isPlaying) Icons.Default.Stop else Icons.Default.PlayArrow, null,
                    tint = if (wasPlayed) Color(0xFF22C55E) else MaterialTheme.colorScheme.primary)
            }
            HorizontalDivider()
        }
    }
}

/* ------------------------------ Files ------------------------------ */
@Composable
private fun FilesTab(token: String, key: ByteArray, uid: String?) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember(uid) { mutableStateOf<List<VaultApi.VFile>>(emptyList()) }
    var loading by remember(uid) { mutableStateOf(true) }
    LaunchedEffect(uid) {
        loading = true
        try { files = VaultApi.list(token, "document", 0, uid).first } catch (_: Exception) {}
        loading = false
    }
    if (loading) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return }
    if (files.isEmpty()) { CenterMsg("No documents yet."); return }
    LazyColumn(Modifier.fillMaxSize()) {
        items(files) { f ->
            Row(Modifier.fillMaxWidth().clickable { scope.launch { openDoc(ctx, token, key, f) } }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("📄", fontSize = 22.sp); Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(f.name.ifEmpty { "file-${f.id}" }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(fmtBytes(f.size) + " · " + fmtDate(f.date), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { scope.launch { val ok = saveToPhone(ctx, token, key, f); android.widget.Toast.makeText(ctx, if (ok) "Saved to Downloads" else "Couldn't save", android.widget.Toast.LENGTH_SHORT).show() } }) {
                    Icon(Icons.Default.Download, "Download", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.Default.OpenInNew, null, tint = MaterialTheme.colorScheme.primary)
            }
            HorizontalDivider()
        }
    }
}

/* ------------------------------ save / open helpers ------------------------------ */
private suspend fun saveToPhone(ctx: android.content.Context, token: String, key: ByteArray, f: VaultApi.VFile): Boolean =
    withContext(Dispatchers.IO) {
        try {
            val bytes = VaultApi.open(token, key, f.id)
            val name = (f.name.ifEmpty { "vault-${f.id}" }).replace(Regex("[/\\\\]"), "_")
            val mime = f.mime.ifEmpty { when (f.kind) { "photo" -> "image/jpeg"; "video" -> "video/mp4"; "audio" -> "audio/*"; else -> "application/octet-stream" } }
            if (Build.VERSION.SDK_INT >= 29) {
                val (collection, rel) = when (f.kind) {
                    "photo" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES + "/MeharVault"
                    "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES + "/MeharVault"
                    "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MUSIC + "/MeharVault"
                    else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_DOWNLOADS + "/MeharVault"
                }
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                }
                val uri = ctx.contentResolver.insert(collection, cv) ?: return@withContext false
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return@withContext false
                true
            } else {
                val base = when (f.kind) { "photo" -> Environment.DIRECTORY_PICTURES; "video" -> Environment.DIRECTORY_MOVIES; "audio" -> Environment.DIRECTORY_MUSIC; else -> Environment.DIRECTORY_DOWNLOADS }
                val dir = File(Environment.getExternalStoragePublicDirectory(base), "MeharVault").apply { mkdirs() }
                val out = File(dir, name); out.writeBytes(bytes)
                runCatching { android.media.MediaScannerConnection.scanFile(ctx, arrayOf(out.absolutePath), arrayOf(mime), null) }
                true
            }
        } catch (_: Throwable) { false }
    }

private suspend fun openDoc(ctx: android.content.Context, token: String, key: ByteArray, f: VaultApi.VFile) {
    val out = decryptToFile(ctx, token, key, f) ?: return
    runCatching {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", out)
        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, f.mime.ifEmpty { "*/*" }); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Open"))
    }
}

/* ------------------------------ Chats / datasets (swipeable sub-tabs) ------------------------------ */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatsTab(token: String, key: ByteArray, uid: String?, sub: Int, onSub: (Int) -> Unit, onThread: (String, String, List<JSONObject>) -> Unit) {
    val subTabs = listOf("sms" to "Messages", "calllog" to "Calls", "contact" to "Contacts",
        "notification" to "Notifs", "calendar" to "Calendar", "apps" to "Apps", "location" to "Location", "device" to "Device")
    val pager = rememberPagerState(initialPage = sub.coerceIn(0, subTabs.size - 1)) { subTabs.size }
    LaunchedEffect(sub) { if (sub in subTabs.indices && pager.currentPage != sub) pager.animateScrollToPage(sub) }
    LaunchedEffect(pager.currentPage, pager.isScrollInProgress) { if (!pager.isScrollInProgress && pager.currentPage != sub) onSub(pager.currentPage) }
    Column(Modifier.fillMaxSize()) {
        ScrollableTabRow(selectedTabIndex = pager.currentPage.coerceIn(0, subTabs.size - 1), edgePadding = 8.dp) {
            subTabs.forEachIndexed { i, (_, label) -> Tab(selected = pager.currentPage == i, onClick = { onSub(i) }, text = { Text(label) }) }
        }
        HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth()) { page ->
            DatasetView(token, key, uid, subTabs[page].first, onThread)
        }
    }
}

@Composable
private fun DatasetView(token: String, key: ByteArray, uid: String?, kind: String, onThread: (String, String, List<JSONObject>) -> Unit) {
    val ckey = "${uid ?: "me"}|$kind"
    var data by remember(ckey) { mutableStateOf(VCache.datasets[ckey]) }
    var contacts by remember(uid) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loading by remember(ckey) { mutableStateOf(data == null) }
    var error by remember(ckey) { mutableStateOf<String?>(null) }
    LaunchedEffect(ckey) {
        if (kind == "calllog" || kind == "sms") {
            val cc = "${uid ?: "me"}|contact"
            val c = VCache.datasets[cc] ?: runCatching { VaultApi.dataset(token, key, "contact", uid) }.getOrNull()?.also { VCache.datasets[cc] = it }
            val m = HashMap<String, String>()
            if (c != null) for (i in 0 until c.length()) { val o = c.optJSONObject(i) ?: continue; val num = normNum(o.optString("number")); val nm = o.optString("name"); if (num.isNotEmpty() && nm.isNotEmpty()) m[num] = nm }
            contacts = m
        }
        if (data == null) {
            loading = true; error = null
            try { val d = VaultApi.dataset(token, key, kind, uid); VCache.datasets[ckey] = d; data = d }
            catch (e: Exception) { error = "Couldn't load: " + (e.message ?: "error") }
            loading = false
        }
    }
    val d = data
    when {
        error != null -> CenterMsg(error!!)
        loading || d == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        d.length() == 0 -> CenterMsg("Nothing here yet.")
        else -> when (kind) {
            "sms" -> SmsView(d, contacts, onThread)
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
}

private fun JSONArray.objs(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

@Composable
private fun SmsView(data: JSONArray, contacts: Map<String, String>, onThread: (String, String, List<JSONObject>) -> Unit) {
    var q by remember { mutableStateOf("") }
    val convs = remember(data, contacts) {
        data.objs().groupBy { it.optString("address", "Unknown") }
            .map { (a, ms) -> Triple(contacts[normNum(a)] ?: a, a, ms.sortedByDescending { it.optLong("date") }) }
            .sortedByDescending { it.third.firstOrNull()?.optLong("date") ?: 0 }
    }
    val rows = convs.filter { q.isBlank() || it.first.contains(q, true) || it.second.contains(q, true) || (it.third.firstOrNull()?.optString("body") ?: "").contains(q, true) }
    Column(Modifier.fillMaxSize()) {
        SearchBox(q, "Search messages") { q = it }
        LazyColumn(Modifier.fillMaxSize()) {
            items(rows) { (name, addr, msgs) ->
                val last = msgs.firstOrNull()
                RowItem(name, (if (last?.optInt("type") != 1) "You: " else "") + (last?.optString("body") ?: ""),
                    fmtTime(last?.optLong("date") ?: 0)) { onThread(name, addr, msgs) }
                HorizontalDivider()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ThreadScreen(title: String, sub: String, msgs: List<JSONObject>, onClose: () -> Unit) {
    BackHandler { onClose() }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).clip(CircleShape).background(avatarColor(title)), contentAlignment = Alignment.Center) {
                            Text(initials(title), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (sub.isNotEmpty() && sub != title) Text(sub, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                    }
                },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Default.ArrowBack, null) } }
            )
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp), reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                items(msgs) { m ->
                    val mine = m.optInt("type") != 1
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                        Surface(
                            color = if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp,
                                bottomStart = if (mine) 16.dp else 4.dp, bottomEnd = if (mine) 4.dp else 16.dp),
                            shadowElevation = 1.dp, modifier = Modifier.widthIn(max = 300.dp)
                        ) {
                            // body + time flow together: for short messages the time sits on the same
                            // line (compact), only wrapping under long text — keeps bubbles small.
                            val onBg = if (mine) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                            androidx.compose.foundation.layout.FlowRow(
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(m.optString("body"), fontSize = 15.sp, color = onBg)
                                Text(fmtTime(m.optLong("date")), fontSize = 9.sp, color = onBg.copy(alpha = 0.55f),
                                    modifier = Modifier.align(Alignment.Bottom).padding(bottom = 1.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CallLogView(data: JSONArray, contacts: Map<String, String>) {
    val types = mapOf(1 to ("Incoming" to Color(0xFF22C55E)), 2 to ("Outgoing" to Color(0xFF38BDF8)),
        3 to ("Missed" to Color(0xFFEF4444)), 4 to ("Voicemail" to Color(0xFFF59E0B)),
        5 to ("Rejected" to Color(0xFFEF4444)), 6 to ("Blocked" to Color(0xFFEF4444)))
    var q by remember { mutableStateOf("") }
    val all = remember(data) { data.objs().sortedByDescending { it.optLong("date") } }
    val rows = all.filter { q.isBlank() || it.optString("name").contains(q, true) || it.optString("number").contains(q, true) || (contacts[normNum(it.optString("number"))] ?: "").contains(q, true) }
    Column(Modifier.fillMaxSize()) {
        SearchBox(q, "Search calls") { q = it }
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
                Text(k, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(v, fontWeight = FontWeight.Medium)
            }
            HorizontalDivider()
        }
    }
}

/* ------------------------------ Settings ------------------------------ */
@Composable
private fun SettingsTab(token: String, accounts: List<VaultApi.Account>, onOpen: (VaultApi.Account) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmDel by remember { mutableStateOf<VaultApi.Account?>(null) }
    var local by remember { mutableStateOf(accounts) }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            OutlinedButton(onClick = { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(VaultApi.WEB_URL))) } },
                modifier = Modifier.fillMaxWidth()) { Text("Open web viewer") }
        }
        items(local) { a ->
            Card(Modifier.fillMaxWidth().clickable { onOpen(a) }) {
                Column(Modifier.padding(16.dp)) {
                    Text(a.email.ifEmpty { a.uid }, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${a.n} items · ${fmtBytes(a.bytes)}" + (if (a.last > 0) " · last " + fmtDate(a.last) else ""),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Text("Tap to view this account", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = { confirmDel = a }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) {
                        Text("Delete all backup of this account")
                    }
                }
            }
        }
        if (local.isEmpty()) item { CenterMsg("Nothing backed up yet.") }
    }
    confirmDel?.let { a ->
        AlertDialog(onDismissRequest = { confirmDel = null },
            title = { Text("Delete everything?") },
            text = { Text("All backup of ${a.email.ifEmpty { a.uid }} (${a.n} items, ${fmtBytes(a.bytes)}) will be permanently deleted from the server. This cannot be undone.") },
            confirmButton = { TextButton(onClick = {
                val acc = a; confirmDel = null
                scope.launch { runCatching { VaultApi.delete(token, acc.uid) }; VCache.clearForSwitch(); local = local.filter { it.uid != acc.uid } }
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

// Compact, rounded, modern search field (fixed ~46dp height, leading icon, clear button).
@Composable
private fun SearchBox(value: String, hint: String, onChange: (String) -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.height(46.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) {
                if (value.isEmpty()) Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
                BasicTextField(value = value, onValueChange = onChange, singleLine = true,
                    textStyle = LocalTextStyle.current.copy(color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), modifier = Modifier.fillMaxWidth())
            }
            if (value.isNotEmpty()) Icon(Icons.Default.Close, null,
                Modifier.size(18.dp).clickable { onChange("") }, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun shortEmail(e: String): String = if (e.isEmpty()) "Account" else e.substringBefore("@")
private fun fmtBytes(b: Long): String {
    if (b <= 0) return "0 B"
    val u = arrayOf("B", "KB", "MB", "GB", "TB"); var v = b.toDouble(); var i = 0
    while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
    return (if (v >= 100 || i == 0) "%.0f".format(v) else "%.1f".format(v)) + " " + u[i]
}
private fun fmtTime(ms: Long): String {
    if (ms <= 0) return ""
    val now = System.currentTimeMillis()
    return if (now - ms < 24 * 3600_000L) SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(ms))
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
