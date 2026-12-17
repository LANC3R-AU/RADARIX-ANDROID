package com.radarix.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.*
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.first

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as RadarApp
        setContent {
            val vm =
                viewModel<RadioModel>(
                    factory =
                        viewModelFactory {
                            initializer { RadioModel(app, app.repository, app.engine) }
                        }
                )
            LaunchedEffect(vm) {
                val prefs = app.preferences.data.first()
                val settings = Options.from(prefs)
                if (
                    savedInstanceState == null &&
                        intent.action == android.content.Intent.ACTION_MAIN &&
                        vm.page.value == Page.Home
                )
                    vm.page.value = Page.valueOf(settings.startPage)
                if (settings.automatic) vm.updater.check(settings, true)
                if (
                    savedInstanceState == null &&
                        intent.action ==
                            android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH
                ) {
                    // An exported Activity can receive untrusted intents. Show matches for
                    // selection.
                    vm.browse("Custom")
                    vm.filters.value =
                        Filters(
                            query =
                                intent
                                    .getStringExtra(android.app.SearchManager.QUERY)
                                    .orEmpty()
                                    .take(120)
                        )
                } else if (savedInstanceState == null)
                    when (intent.data?.host) {
                        "browse" ->
                            vm.browse(
                                intent.data?.getQueryParameter("region")?.takeIf { it in regions }
                                    ?: "All regions"
                            )
                        "player" -> vm.page.value = Page.Player
                        "updates" -> vm.page.value = Page.Updates
                        "saved" -> vm.page.value = Page.Saved
                    }
            }
            Shell(vm)
        }
    }
}

private val tabs =
    mapOf(
        Page.Home to Icons.Default.Home,
        Page.Browse to Icons.Default.Search,
        Page.Map to Icons.Default.Place,
        Page.Saved to Icons.Default.Favorite,
    )
val accent
    @Composable get() = MaterialTheme.colorScheme.primary
val muted
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant

@Composable
fun Label(text: String) =
    Text(
        text.uppercase(),
        color = accent,
        letterSpacing = 1.6.sp,
        style = MaterialTheme.typography.labelMedium,
    )

@Composable
fun Choices(items: List<String>, selected: String, change: (String) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { FilterChip(selected == it, { change(it) }, { Text(it) }) }
    }
}

@Composable
fun Select(title: String, items: List<String>, change: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ expanded = true }) {
            Text(title)
            Icon(Icons.Default.ArrowDropDown, null)
        }
        DropdownMenu(expanded, { expanded = false }) {
            items.forEach {
                DropdownMenuItem(
                    { Text(it) },
                    {
                        expanded = false
                        change(it)
                    },
                )
            }
        }
    }
}

@Composable
fun Shell(vm: RadioModel) {
    val page by vm.page.collectAsStateWithLifecycle()
    val options by vm.repo.options.collectAsStateWithLifecycle()
    val library by vm.repo.library.collectAsStateWithLifecycle()
    val health by vm.engine.health.collectAsStateWithLifecycle()
    val network by vm.network.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val ready by vm.ready.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    val wide = LocalConfiguration.current.screenWidthDp >= 720
    var add by remember { mutableStateOf(false) }
    val palette =
        if (options.theme == "Light")
            lightColorScheme(
                primary = Color(0xff006858),
                secondaryContainer = Color(0xffb2f5e7),
                onSecondaryContainer = Color(0xff00443a),
            )
        else
            darkColorScheme(
                primary = Color(0xff50e5c4),
                onPrimary = Color(0xff00251f),
                background = if (options.theme == "AMOLED") Color.Black else Color(0xff081117),
                surface = Color(0xff10212a),
                surfaceContainer = Color(0xff13262e),
                surfaceVariant = Color(0xff192f38),
                secondaryContainer = Color(0xff11483e),
                onSecondaryContainer = Color(0xff81ffe1),
            )
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? android.app.Activity)?.window
        if (window != null) {
            val bars = WindowCompat.getInsetsController(window, view)
            bars.isAppearanceLightStatusBars = options.theme == "Light"
            bars.isAppearanceLightNavigationBars = options.theme == "Light"
        }
    }
    MaterialTheme(colorScheme = palette) {
        LaunchedEffect(notice) {
            notice?.let {
                snack.showSnackbar(it)
                vm.notice.value = null
            }
        }
        BackHandler(page != Page.Home) { vm.page.value = Page.Home }
        if (add)
            AddStream({ add = false }) {
                vm.save(it)
                add = false
            }
        Scaffold(
            snackbarHost = { SnackbarHost(snack) },
            bottomBar = {
                Column {
                    if (health.id != null && page != Page.Player) {
                        Surface(
                            onClick = { vm.page.value = Page.Player },
                            color = palette.secondaryContainer,
                        ) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(library?.find(health.id)?.name.orEmpty(), maxLines = 1)
                                    Text(
                                        health.retry.ifEmpty { health.status },
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                                TextButton(vm::toggle) { Text(health.action()) }
                                IconButton(vm::stop) { Icon(Icons.Default.Close, "Stop") }
                            }
                        }
                    }
                    if (!wide)
                        NavigationBar {
                            tabs.forEach { (p, icon) ->
                                NavigationBarItem(
                                    page == p,
                                    { vm.page.value = p },
                                    { Icon(icon, null) },
                                    label = { Text(p.title) },
                                )
                            }
                        }
                    else Spacer(Modifier.navigationBarsPadding())
                }
            },
        ) { padding ->
            Row(Modifier.fillMaxSize().padding(padding)) {
                if (wide)
                    NavigationRail {
                        tabs.forEach { (p, icon) ->
                            NavigationRailItem(
                                page == p,
                                { vm.page.value = p },
                                { Icon(icon, null) },
                                label = { Text(p.title) },
                            )
                        }
                    }
                Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "RADARIX",
                                color = accent,
                                letterSpacing = 4.sp,
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(page.title, style = MaterialTheme.typography.headlineMedium)
                        }
                        IconButton({ vm.page.value = Page.History }) {
                            Icon(Icons.Default.DateRange, "History")
                        }
                        IconButton({ vm.page.value = Page.Settings }) {
                            Icon(Icons.Default.Settings, "Settings")
                        }
                        FilledIconButton({ add = true }, enabled = ready) {
                            Icon(Icons.Default.Add, "Add HTTPS stream")
                        }
                    }
                    if (network == "Offline" || network == "Internet unverified")
                        Text("$network · saved directory available", color = palette.error)
                    val lib = library
                    when {
                        page == Page.Networks -> Platform(vm, options)
                        page == Page.Updates -> UpdateCentre(vm, options)
                        page == Page.About -> Legal()
                        page == Page.Settings ->
                            Settings(vm, options, lib ?: Library(), health, network)
                        lib == null ->
                            if (notice == null) CircularProgressIndicator()
                            else Text("Unable to load library")
                        page == Page.Player -> PlayerPanel(vm, lib, options, health, network)
                        page == Page.Map -> Discovery(vm, lib)
                        else -> Directory(vm, lib, options, health, page)
                    }
                }
            }
        }
    }
}

@Composable
private fun Directory(vm: RadioModel, lib: Library, o: Options, h: Health, page: Page) {
    val filter by vm.filters.collectAsStateWithLifecycle()
    var manage by remember { mutableStateOf<Channel?>(null) }
    manage?.let { Manage(vm, it, lib, o) { manage = null } }
    val groups = lib.groups.map { it.label }.distinct().sorted()
    val group =
        filter.group.takeIf { it in groups || it == "Favourites" || it == "Streams" } ?: "All saved"
    val visible =
        when (page) {
            Page.Home -> lib.recent.take(6).ifEmpty { lib.channels.take(6) }
            Page.History -> lib.recent
            Page.Saved ->
                lib.channels.filter { c ->
                    val star = lib.entries[c.id]?.favourite == true
                    val labels = lib.groups.filter { it.id == c.id }.map { it.label }
                    when (group) {
                        "All saved" -> star || !c.hosted || labels.isNotEmpty()
                        "Favourites" -> star
                        "Streams" -> !c.hosted
                        else -> group in labels
                    }
                }
            else ->
                lib.channels.filter {
                    it.matches(filter.query, o.area, filter.tag) &&
                        (filter.city.isEmpty() || filter.city == it.city)
                }
        }
    if (page == Page.Browse)
        OutlinedTextField(
            filter.query,
            { q -> vm.filters.value = filter.copy(query = q) },
            Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Search channels and places") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (filter.query.isNotBlank())
                    IconButton({ vm.filters.value = filter.copy(query = "") }) {
                        Icon(Icons.Default.Clear, "Clear search")
                    }
            },
        )
    key(page, filter.query) {
        LazyVerticalGrid(
            GridCells.Adaptive(310.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (lib.unreadable > 0)
                        Text(
                            "${lib.unreadable} encrypted streams unavailable. Restore the key or re-add the streams.",
                            color = MaterialTheme.colorScheme.error,
                        )
                    when (page) {
                        Page.Home -> {
                            val current = lib.find(h.id ?: o.startup)
                            Box(
                                Modifier.fillMaxWidth()
                                    .background(
                                        Brush.linearGradient(
                                            listOf(Color(0xff12483e), Color(0xff102630))
                                        ),
                                        RoundedCornerShape(24.dp),
                                    )
                                    .padding(22.dp)
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text(
                                        if (current == null) "PUBLIC RADIO"
                                        else h.status.uppercase(),
                                        color = Color(0xff7dfad2),
                                        letterSpacing = 2.sp,
                                    )
                                    Text(
                                        current?.name ?: "Find a channel",
                                        style = MaterialTheme.typography.headlineMedium,
                                        color = Color.White,
                                    )
                                    Text(
                                        if (current == null)
                                            "${directory.size} public listings  ·  ${lib.direct.size} direct streams"
                                        else "Direct HTTPS audio",
                                        color = Color(0xffd2e9e4),
                                    )
                                    Button(
                                        {
                                            if (current == null) vm.page.value = Page.Browse
                                            else vm.page.value = Page.Player
                                        },
                                        colors =
                                            ButtonDefaults.buttonColors(
                                                Color(0xff6ceccb),
                                                Color(0xff00251f),
                                            ),
                                    ) {
                                        Text(
                                            if (current == null) "Browse directory"
                                            else "Open player"
                                        )
                                    }
                                }
                            }
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                listOf(Page.Networks, Page.Updates, Page.Player).forEach { p ->
                                    OutlinedButton({ vm.page.value = p }) { Text(p.title) }
                                }
                            }
                            if (o.saved.isNotEmpty())
                                Choices(o.saved.sorted(), "") { vm.browse(it) }
                            Label(if (lib.recent.isEmpty()) "Explore" else "Recently opened")
                        }
                        Page.Browse -> {
                            Row(
                                Modifier.horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Select(
                                    o.area,
                                    (regions +
                                            lib.channels.flatMap {
                                                listOf(it.region.substringBefore(" · "), it.region)
                                            })
                                        .distinct(),
                                ) { r ->
                                    vm.preferences { it.copy(area = r) }
                                    vm.filters.value = filter.copy(city = "")
                                }
                                val saved = o.area in o.saved
                                TextButton({
                                    vm.preferences {
                                        it.copy(
                                            saved =
                                                if (saved) it.saved - o.area else it.saved + o.area
                                        )
                                    }
                                }) {
                                    Text(if (saved) "Forget region" else "Save region")
                                }
                                val cities =
                                    directory
                                        .filter {
                                            it.region.startsWith(o.area) || o.area == "All regions"
                                        }
                                        .mapNotNull { it.city }
                                if (cities.isNotEmpty())
                                    Select(
                                        filter.city.ifEmpty { "All cities" },
                                        listOf("All cities") + cities,
                                    ) {
                                        vm.filters.value =
                                            filter.copy(city = if (it == "All cities") "" else it)
                                    }
                            }
                            Choices(
                                listOf("All") + lib.channels.flatMap { it.categories }.distinct(),
                                filter.tag,
                            ) {
                                vm.filters.value = filter.copy(tag = it)
                            }
                            Text(
                                "${visible.size} channels · Providers manage external availability and playback.",
                                color = muted,
                            )
                        }
                        Page.Saved ->
                            Choices(listOf("All saved", "Favourites", "Streams") + groups, group) {
                                vm.filters.value = filter.copy(group = it)
                            }
                        Page.History -> {
                            Text("Direct streams played and provider pages opened", color = muted)
                            TextButton({ vm.task { vm.repo.dao.clearHistory() } }) {
                                Text("Clear history")
                            }
                        }
                        else -> Unit
                    }
                    if (visible.isEmpty())
                        Text(
                            when (page) {
                                Page.History -> "No listening history yet."
                                Page.Saved -> "Tap a heart or add a stream to save a channel."
                                else -> "No listings match. Try another region or category."
                            }
                        )
                }
            }
            items(visible, key = { it.id }) { c ->
                val favourite = lib.entries[c.id]?.favourite == true
                Card(
                    { vm.play(c) },
                    Modifier.fillMaxWidth(),
                    colors =
                        CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        ),
                ) {
                    Column(
                        Modifier.padding(start = 16.dp, end = 12.dp, top = 16.dp, bottom = 4.dp)
                    ) {
                        Label(c.categories.joinToString(" / "))
                        Text(
                            c.name,
                            Modifier.padding(vertical = 6.dp),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(c.region, color = muted, style = MaterialTheme.typography.bodySmall)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (c.hosted) "${c.provider} ↗"
                                else if (h.id == c.id) h.status else "Play · unchecked",
                                Modifier.weight(1f),
                                color = accent,
                                style = MaterialTheme.typography.labelLarge,
                            )
                            IconButton({
                                vm.task {
                                    vm.repo.change(c.id) { it.copy(favourite = !it.favourite) }
                                }
                            }) {
                                Icon(
                                    if (favourite) Icons.Default.Favorite
                                    else Icons.Default.FavoriteBorder,
                                    if (favourite) "Unfavourite ${c.name}"
                                    else "Favourite ${c.name}",
                                    tint = if (favourite) accent else muted,
                                )
                            }
                            IconButton({ manage = c }) {
                                Icon(Icons.Default.MoreVert, "Manage ${c.name}")
                            }
                        }
                    }
                }
            }
        }
    }
}
