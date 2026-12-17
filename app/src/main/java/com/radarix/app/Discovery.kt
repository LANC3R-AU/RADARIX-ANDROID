package com.radarix.app

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.*
import kotlinx.coroutines.*

fun Place.km(other: Place) = distance(other).roundToInt()

fun Place.distance(other: Place): Double {
    val a =
        sin(Math.toRadians(lat - other.lat) / 2).pow(2) +
            cos(Math.toRadians(lat)) *
                cos(Math.toRadians(other.lat)) *
                sin(Math.toRadians(lon - other.lon) / 2).pow(2)
    return 12742 * asin(sqrt(a.coerceIn(0.0, 1.0)))
}

@Composable
fun Discovery(vm: RadioModel, lib: Library) {
    val context = LocalContext.current
    val o by vm.repo.options.collectAsStateWithLifecycle()
    var origin by remember { mutableStateOf(places.values.find { it.name == o.city }) }
    var radius by remember(o.radius) { mutableFloatStateOf(o.radius.toFloat()) }
    var mode by remember { mutableStateOf("City distances") }
    var area by remember { mutableStateOf("All regions") }
    var tag by remember { mutableStateOf("All") }
    val scanning = mode == "Coverage"
    val status by vm.repo.remote.status.collectAsStateWithLifecycle()
    var message by remember {
        mutableStateOf(
            "Use a city or request approximate location once. Coordinates stay on this screen."
        )
    }
    var request by remember { mutableStateOf(false) }
    val permission =
        rememberLauncherForActivityResult(RequestMultiplePermissions()) { granted ->
            if (granted.values.any { it }) request = true
            else message = "Location denied. Select a city instead."
        }
    DisposableEffect(request) {
        val cancel = android.os.CancellationSignal()
        if (request) {
            message = "Locating…"
            val manager = context.getSystemService(LocationManager::class.java)
            val precise =
                ContextCompat.checkSelfPermission(context, ACCESS_FINE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED &&
                    manager.isProviderEnabled(LocationManager.GPS_PROVIDER)
            val provider =
                if (precise) LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER
            if (
                ContextCompat.checkSelfPermission(context, ACCESS_COARSE_LOCATION) ==
                    PackageManager.PERMISSION_GRANTED && manager.isProviderEnabled(provider)
            ) {
                try {
                    LocationManagerCompat.getCurrentLocation(
                        manager,
                        provider,
                        cancel,
                        ContextCompat.getMainExecutor(context),
                    ) { loc ->
                        request = false
                        if (loc != null) {
                            origin = Place("Device location", loc.latitude, loc.longitude)
                            message = "Sorted by distance from your device."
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
    val center = origin
    val ordered =
        lib.channels
            .filter { c ->
                c.matches("", area, tag) &&
                    if (scanning)
                        center != null && c.coverage?.intersects(center, radius.toInt()) == true
                    else c.id in places
            }
            .sortedBy { c ->
                center?.km(if (scanning) c.coverage!!.center else places.getValue(c.id)) ?: 0
            }
    val country = if ((origin?.lon ?: 140.0) > 0) "Australia" else "USA"
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Label("Radius scanner")
            Text(message)
            Choices(listOf("City distances", "Coverage"), mode) { mode = it }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Select(origin?.name ?: "Choose city", places.values.map { it.name }.sorted()) { name
                    ->
                    origin = places.values.first { it.name == name }
                    message = "Using a city centre."
                }
                TextButton(
                    { permission.launch(arrayOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION)) },
                    enabled = !request,
                ) {
                    Text("Use location")
                }
            }
        }
        item {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Select(
                    area,
                    (regions +
                            lib.channels.flatMap {
                                listOf(it.region.substringBefore(" · "), it.region)
                            })
                        .distinct(),
                ) {
                    area = it
                }
                Select(tag, listOf("All") + lib.channels.flatMap { it.categories }.distinct()) {
                    tag = it
                }
            }
            if (center != null) {
                if (center in places.values)
                    TextButton({ vm.preferences { it.copy(city = center.name) } }) {
                        Text(
                            if (o.city == center.name) "Saved city · " + center.name
                            else "Save this city"
                        )
                    }
                TextButton({
                    origin = null
                    vm.preferences { it.copy(city = "") }
                    message = "Location cleared."
                }) {
                    Text("Clear location")
                }
            }
            if (scanning) {
                Text("Search radius · ${radius.roundToInt()} km")
                Slider(
                    radius,
                    { radius = it.roundToInt().toFloat() },
                    valueRange = 5f..250f,
                    onValueChangeFinished = {
                        vm.preferences { it.copy(radius = radius.roundToInt()) }
                    },
                )
                Text("Operator coverage · $status")
                if (center == null) Text("Choose a city or use your location first.")
                else {
                    CoverageMap(center, radius, ordered.mapNotNull { it.coverage })
                    Text(
                        "North up · teal search radius · amber operator areas. Approximate distances only.",
                        color = muted,
                    )
                }
            }
            if (ordered.isEmpty() && (!scanning || center != null))
                Text(
                    if (scanning)
                        "No operator coverage intersects this search. City references are excluded."
                    else "No mapped cities match these filters."
                )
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
            val place = if (scanning) c.coverage!!.center else places.getValue(c.id)
            Card({ vm.play(c) }, Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Label(place.name + (origin?.let { " · ~${it.km(place)} km" } ?: ""))
                    Text(c.name, style = MaterialTheme.typography.titleMedium)
                    Text(c.provider + " ↗", color = accent)
                    c.coverage?.let { a ->
                        TextButton({
                            vm.task {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(a.source))
                                )
                            }
                        }) {
                            Text("Coverage source · ${a.radius} km")
                        }
                    }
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

fun Coverage.intersects(origin: Place, km: Int) = center.distance(origin) <= radius + km

@Composable
fun CoverageMap(center: Place, radius: Float, areas: List<Coverage>) {
    Canvas(Modifier.fillMaxWidth().aspectRatio(1.6f).clipToBounds().background(Color(0xff09202d))) {
        val scale = size.minDimension * .42f / radius
        val mid = Offset(size.width / 2, size.height / 2)
        for (a in areas) {
            val delta = Math.toRadians(a.center.lon - center.lon)
            val x = cos(Math.toRadians(a.center.lat)) * sin(delta)
            val y =
                cos(Math.toRadians(center.lat)) * sin(Math.toRadians(a.center.lat)) -
                    sin(Math.toRadians(center.lat)) * cos(Math.toRadians(a.center.lat)) * cos(delta)
            val bearing = atan2(x, y)
            val d = center.distance(a.center) * scale
            val pos = mid + Offset((sin(bearing) * d).toFloat(), (-cos(bearing) * d).toFloat())
            drawCircle(Color(0x33ffbb44), a.radius.toFloat() * scale, pos)
            drawCircle(
                Color(0xffffbb44),
                a.radius.toFloat() * scale,
                pos,
                style = Stroke(2.dp.toPx()),
            )
        }
        drawCircle(Color(0xff65ffdd), radius * scale, mid, style = Stroke(2.dp.toPx()))
        drawCircle(Color.White, 4.dp.toPx(), mid)
    }
}
