package com.mehar.chat.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.mehar.chat.core.Place
import com.mehar.chat.data.*
import kotlinx.coroutines.launch
import kotlin.math.floor

/** Map pictures are drawn twice as large, so that names can be read on a phone. */
private const val S = 2

/** Current place, or any point under the pin. */
@Composable
internal fun PlacePicker(rt: ChatRuntime, close: () -> Unit, send: (Place) -> Unit) {
    val scope = rememberSafeScope(rt); val snack = remember { SnackbarHostState() }; var busy by remember { mutableStateOf(false) }; var zoom by remember { mutableIntStateOf(12) }; var label by remember { mutableStateOf("") }
    var x by remember { mutableDoubleStateOf(MapTiles.xOf(74.3436, 12)) }; var y by remember { mutableDoubleStateOf(MapTiles.yOf(31.5497, 12)) } // Lahore until the person moves the map
    fun go(lat: Double, lng: Double, z: Int) { zoom = z; x = MapTiles.xOf(lng, z); y = MapTiles.yOf(lat, z) }
    fun zoomTo(z: Int) { val n = z.coerceIn(3, 18); go(MapTiles.latOf(y, zoom), MapTiles.lngOf(x, zoom), n) }
    fun post(lat: Double, lng: Double, text: String) { scope.launch { busy = true; try { send(Place(lat, lng, text.trim(), rt.tiles.picture(lat, lng)?.let { rt.media.thumb(it, 360) })) } finally { busy = false } } }
    fun here(sendNow: Boolean) { scope.launch { busy = true; try { val l = rt.places.now(); if (l == null) snack.showSnackbar("Your location was not found. Try near a window, or choose it on the map.") else { go(l.latitude, l.longitude, 16); if (sendNow) post(l.latitude, l.longitude, "") } } catch (e: MediaProblem) { snack.showSnackbar(e.message!!) } finally { busy = false } } }
    var wantSend by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r -> if (r.values.any { it }) here(wantSend) else scope.launch { snack.showSnackbar("Location is not allowed. You can still choose a place on the map.") } }
    fun current(sendNow: Boolean) { wantSend = sendNow; if (rt.places.allowed) here(sendNow) else { rt.appLock.expectReturn = true; ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) } }
    SubPage("Send location", close, snack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Box(Modifier.weight(1f).fillMaxWidth()) {
                TileMap(rt, x, y, zoom) { pan, z -> x -= pan.x / S; y -= pan.y / S; if (z > 1.25f) zoomTo(zoom + 1) else if (z < .8f) zoomTo(zoom - 1) }
                Icon(Icons.Filled.LocationOn, "Pin", Modifier.align(Alignment.Center).size(48.dp).offset(y = (-22).dp), tint = Color(0xFFD32F2F))
                Column(Modifier.align(Alignment.BottomEnd).padding(12.dp)) { SmallFloatingActionButton({ zoomTo(zoom + 1) }) { Text("+") }; SmallFloatingActionButton({ zoomTo(zoom - 1) }) { Text("−") } }
                Surface(Modifier.align(Alignment.BottomStart), color = Color.White.copy(alpha = .8f)) { Text("© OpenStreetMap contributors", Modifier.padding(4.dp, 1.dp), style = MaterialTheme.typography.labelSmall, color = Color.Black) }
            }
            Column(Modifier.padding(16.dp).navigationBarsPadding().imePadding()) {
                OutlinedTextField(label, { label = it.take(100) }, Modifier.fillMaxWidth(), label = { Text("Name of the place (optional)") }, singleLine = true); Spacer(Modifier.height(8.dp))
                Button({ post(MapTiles.latOf(y, zoom), MapTiles.lngOf(x, zoom), label) }, Modifier.fillMaxWidth(), enabled = !busy) { Text("Send the place under the pin") }
                OutlinedButton({ current(true) }, Modifier.fillMaxWidth(), enabled = !busy) { Text("Send my current location") }
            }
        }
    }
}

@Composable
private fun TileMap(rt: ChatRuntime, x: Double, y: Double, z: Int, change: (Offset, Float) -> Unit) {
    var box by remember { mutableStateOf(IntSize.Zero) }; var loaded by remember { mutableIntStateOf(0) }; val now by rememberUpdatedState(change)
    val x0 = floor((x - box.width / 2 / S) / 256).toInt(); val x1 = floor((x + box.width / 2 / S) / 256).toInt(); val y0 = floor((y - box.height / 2 / S) / 256).toInt(); val y1 = floor((y + box.height / 2 / S) / 256).toInt(); val n = 1 shl z
    LaunchedEffect(x0, x1, y0, y1, z) { for (a in x0..x1) for (b in y0..y1) if (b in 0 until n && rt.tiles.ready(z, Math.floorMod(a, n), b) == null) launch { if (rt.tiles.tile(z, Math.floorMod(a, n), b) != null) loaded++ } }
    Canvas(Modifier.fillMaxSize().clipToBounds().onSizeChanged { box = it }.pointerInput(Unit) { var pinch = 1f; detectTransformGestures { _, pan, g, _ -> pinch *= g; if (pinch > 1.25f || pinch < .8f) { now(pan, pinch); pinch = 1f } else now(pan, 1f) } }) {
        loaded // read, so that a new tile draws
        drawRect(Color(0xFFDDE3DF))
        for (a in x0..x1) for (b in y0..y1) if (b in 0 until n) rt.tiles.ready(z, Math.floorMod(a, n), b)?.let { drawImage(it.asImageBitmap(), dstOffset = IntOffset(((a * 256 - x) * S + size.width / 2).toInt(), ((b * 256 - y) * S + size.height / 2).toInt()), dstSize = IntSize(256 * S, 256 * S)) }
    }
}

internal fun openMap(c: Context, rt: ChatRuntime, p: Place) {
    rt.appLock.expectReturn = true; val at = "${p.lat},${p.lng}"
    try { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$at?q=$at" + if (p.label.isNotBlank()) "(${Uri.encode(p.label)})" else ""))) }
    catch (_: ActivityNotFoundException) { try { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.openstreetmap.org/?mlat=${p.lat}&mlon=${p.lng}#map=16/${p.lat}/${p.lng}"))) } catch (_: ActivityNotFoundException) {} }
}
