package com.radarix.app

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlin.math.*
import kotlinx.coroutines.*

fun Place.km(other: Place): Int {
    val a =
        sin(Math.toRadians(lat - other.lat) / 2).pow(2) +
            cos(Math.toRadians(lat)) *
                cos(Math.toRadians(other.lat)) *
                sin(Math.toRadians(lon - other.lon) / 2).pow(2)
    return (12742 * asin(sqrt(a.coerceIn(0.0, 1.0)))).roundToInt()
}

@Composable
fun Discovery(vm: RadioModel, lib: Library) {
    val context = LocalContext.current
    var origin by remember { mutableStateOf<Place?>(null) }
    var message by remember {
        mutableStateOf(
            "Use a city or request approximate location once. Coordinates stay on this screen."
        )
    }
    var request by remember { mutableStateOf(false) }
    val permission =
        rememberLauncherForActivityResult(RequestPermission()) { granted ->
            if (granted) request = true else message = "Location denied. Select a city instead."
        }
    DisposableEffect(request) {
        val cancel = android.os.CancellationSignal()
        if (request) {
            message = "Locating…"
            val manager = context.getSystemService(LocationManager::class.java)
            if (
                ContextCompat.checkSelfPermission(context, ACCESS_COARSE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED &&
                    manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            ) {
                try {
                    LocationManagerCompat.getCurrentLocation(
                        manager,
                        LocationManager.NETWORK_PROVIDER,
                        cancel,
                        ContextCompat.getMainExecutor(context),
                    ) { loc ->
                        request = false
                        if (loc != null) {
                            origin = Place("Approximate location", loc.latitude, loc.longitude)
                            message = "Sorted by distance from your approximate location."
                        } else message = "Location unavailable. Select a city."
                    }
                } catch (_: SecurityException) {
                    request = false
                    message = "Location unavailable. Select a city."
                }
            } else {
                request = false
                message = "Enable network location or choose a city."
            }
        }
        onDispose { cancel.cancel() }
    }
    val ordered =
        lib.channels.filter { it.id in places }.sortedBy { origin?.km(places.getValue(it.id)) ?: 0 }
    val country = if ((origin?.lon ?: 140.0) > 0) "Australia" else "USA"
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text(message)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Select(origin?.name ?: "Choose city", places.values.map { it.name }.sorted()) { name
                    ->
                    origin = places.values.first { it.name == name }
                    message = "Using a city centre."
                }
                TextButton({ permission.launch(ACCESS_COARSE_LOCATION) }, enabled = !request) {
                    Text("Use location")
                }
            }
        }
        item {
            OfflineMap(country) {
                origin = it
                message = "Using a city centre."
            }
            Text(
                "Natural Earth · tap a city marker or choose above. Distances are to listed cities, not transmitters or coverage boundaries.",
                color = muted,
            )
        }
        items(ordered, key = { it.id }) { c ->
            val place = places.getValue(c.id)
            Card({ vm.play(c) }, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Label(place.name + (origin?.let { " · ~${it.km(place)} km" } ?: ""))
                    Text(c.name, style = MaterialTheme.typography.titleMedium)
                    Text("Broadcastify ↗", color = accent)
                }
            }
        }
    }
}

@Composable
private fun OfflineMap(country: String, select: (Place) -> Unit) {
    val context = LocalContext.current
    val rings by
        produceState<List<List<Offset>>>(emptyList()) {
            value =
                withContext(Dispatchers.IO) {
                    context.assets.open("land.txt").bufferedReader().useLines { lines ->
                        lines
                            .map { line ->
                                line.split(' ').map {
                                    Offset(
                                        it.substringBefore(',').toFloat(),
                                        it.substringAfter(',').toFloat(),
                                    )
                                }
                            }
                            .toList()
                    }
                }
        }
    val au = country == "Australia"
    val markers = places.values.filter { (it.lon > 0) == au }
    fun project(x: Double, y: Double, w: Float, h: Float) =
        Offset(
            ((x - if (au) 110 else -127) / (if (au) 48 else 62) * w).toFloat(),
            (((if (au) -9 else 51) - y) / (if (au) 37 else 28) * h).toFloat(),
        )
    Canvas(
        Modifier.fillMaxWidth()
            .aspectRatio(if (au) 1.5f else 1.85f)
            .clipToBounds()
            .background(Color(0xff09202d))
            .pointerInput(country) {
                detectTapGestures { point ->
                    fun distance(p: Place) =
                        (point - project(p.lon, p.lat, size.width.toFloat(), size.height.toFloat()))
                            .getDistance()
                    markers
                        .minByOrNull(::distance)
                        ?.takeIf { distance(it) < 24.dp.toPx() }
                        ?.let(select)
                }
            }
    ) {
        for (ring in rings) {
            val path = Path()
            ring.forEachIndexed { i, p ->
                val pos = project(p.x.toDouble(), p.y.toDouble(), size.width, size.height)
                if (i == 0) path.moveTo(pos.x, pos.y) else path.lineTo(pos.x, pos.y)
            }
            path.close()
            drawPath(path, Color(0xff28525a))
        }
        markers.forEach {
            val p = project(it.lon, it.lat, size.width, size.height)
            drawCircle(Color(0xff062523), 7.dp.toPx(), p)
            drawCircle(Color(0xff6cffda), 4.dp.toPx(), p)
        }
    }
}
