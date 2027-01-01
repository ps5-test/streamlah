package com.moviesstreaming

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Row as LRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

val FOOTBALL_REFRESH = listOf(0, 15, 30, 60, 120)
val MOVIE_COUNTS = listOf(12, 18, 24, 36, 48)

/** One line under Home page in Settings, saying which sections are on. */
fun homePageSummary(store: Store): String? {
    val e = store.prefs.extras
    val on = listOfNotNull(if (e.footballOn) tr("Football") else null, if (e.newMoviesOn) tr("New movies") else null)
    return when {
        on.isEmpty() -> tr("Off")
        on.size == 1 -> on[0]
        else -> tr("Football and new movies")
    }
}

// ---------------------------------------------------------------------------
// New Home: self-contained screen and components. Nothing here uses the old
// Home rows, Banner, PosterCard, old rating helpers or old type/tag code.
// ---------------------------------------------------------------------------

@Composable
fun NewHomeScreen(nav: Nav) {
    val store = LocalStore.current
    val wide = LocalWide.current
    val edge = if (wide) 28.dp else 20.dp
    val list = rememberLazyListState()
    val extras = store.prefs.extras
    val football = store.football
    val movies = store.movies
    LaunchedEffect(Unit) {
        football.refresh(false)
        movies.refresh(false)
    }
    val every = extras.footballRefresh
    LaunchedEffect(every) {
        if (every > 0) while (true) {
            delay(every * 1000L)
            football.refresh(true)
        }
    }
    Box(Modifier.fillMaxSize().ground()) {
        Margins(60.dp, 64.dp) {
            LazyColumn(
                Modifier.fillMaxSize().focusGroup().scrollBar(list),
                state = list,
                contentPadding = PaddingValues(start = edge, end = edge, bottom = 110.dp),
                verticalArrangement = Arrangement.spacedBy(30.dp),
            ) {
                item(key = "home-header", contentType = 0) {
                    HomeTopBar(
                        wide = wide,
                        loading = football.loading || movies.loading,
                        onRefresh = { football.refresh(true); movies.refresh(true) },
                        onSettings = { nav.openSetting(Part.HomePage) },
                    )
                }
                if (extras.footballOn) item(key = "home-football", contentType = 1) {
                    FootballSection(store, nav, wide)
                }
                if (extras.newMoviesOn) item(key = "home-new-movies", contentType = 2) {
                    NewMoviesSection(store, nav, wide)
                }
                if (!extras.footballOn && !extras.newMoviesOn) item(key = "home-off", contentType = 3) {
                    HomeEmptyCard(
                        title = tr("No Home sections are on"),
                        body = tr("Turn Live football or New movies back on in Home page settings."),
                        action = tr("Home page settings"),
                        icon = Icons.settings,
                        primary = true,
                    ) { nav.openSetting(Part.HomePage) }
                }
            }
        }
    }
}

@Composable
private fun HomeTopBar(wide: Boolean, loading: Boolean, onRefresh: () -> Unit, onSettings: () -> Unit) {
    val type = LocalType.current
    Column(Modifier.fillMaxWidth().clearOfTop().padding(top = 18.dp), Arrangement.spacedBy(14.dp)) {
        LRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Txt(tr("Movies Streaming"), type.title, maxLines = 1)
                Txt(tr("Live football and the newest movies"), type.body, maxLines = 2)
            }
            if (wide) HomeTopActions(loading, onRefresh, onSettings)
        }
        if (!wide) HomeTopActions(loading, onRefresh, onSettings)
    }
}

@Composable
private fun HomeTopActions(loading: Boolean, onRefresh: () -> Unit, onSettings: () -> Unit) {
    LRow(Modifier, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        HomePillButton(if (loading) tr("Updating…") else tr("Refresh"), Icons.refresh) { if (!loading) onRefresh() }
        HomePillButton(tr("Home settings"), Icons.settings) { onSettings() }
    }
}

@Composable
private fun HomePillButton(text: String, icon: ImageVector? = null, primary: Boolean = false, onClick: () -> Unit) {
    val type = LocalType.current
    val shape = RoundedCornerShape(14.dp)
    val bg = if (primary) Ink.pandan else Ink.raised
    val fg = if (primary) Ink.on else Ink.ivory
    LRow(
        Modifier.pressable(14.dp, onClick = onClick)
            .background(bg, shape)
            .border(1.dp, if (primary) Color.Transparent else Ink.lineAt(.45f), shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, 16.dp, fg)
        Txt(text, type.label.copy(color = fg, fontWeight = FontWeight.SemiBold), maxLines = 1)
    }
}

@Composable
private fun HomeSectionHead(title: String, subtitle: String, action: String? = null, onAction: (() -> Unit)? = null) {
    val type = LocalType.current
    LRow(Modifier.fillMaxWidth().padding(bottom = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
            Txt(title, type.row, maxLines = 1)
            if (subtitle.isNotBlank()) Txt(subtitle, type.small.copy(fontWeight = FontWeight.Normal), maxLines = 2)
        }
        if (action != null && onAction != null) HomePillButton(action, Icons.forward) { onAction() }
    }
}

@Composable
private fun HomeChip(text: String, selected: Boolean, count: Int? = null, onClick: () -> Unit) {
    val type = LocalType.current
    val shape = RoundedCornerShape(12.dp)
    LRow(
        Modifier.pressable(12.dp, onClick = onClick)
            .background(if (selected) Ink.pandan else Ink.raised, shape)
            .border(1.dp, if (selected) Color.Transparent else Ink.lineAt(.45f), shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        Txt(text, type.small.copy(color = if (selected) Ink.on else Ink.ivory, fontWeight = FontWeight.SemiBold), maxLines = 1)
        if (count != null) Txt(count.toString(), type.small.copy(color = if (selected) Ink.on.copy(alpha = .72f) else Ink.mute), maxLines = 1)
    }
}

@Composable
private fun HomeBone(width: Dp, height: Dp, radius: Dp = 14.dp) {
    Box(Modifier.size(width, height).background(Ink.raised.copy(alpha = .65f), RoundedCornerShape(radius)))
}

@Composable
private fun HomeEmptyCard(title: String, body: String?, action: String, icon: ImageVector? = null, primary: Boolean = false, onAction: () -> Unit) {
    val type = LocalType.current
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().background(Ink.raised, shape).border(1.dp, Ink.lineAt(.45f), shape).padding(18.dp),
        Arrangement.spacedBy(10.dp),
    ) {
        Txt(title, type.label, maxLines = 2)
        if (body != null) Txt(body, type.body, maxLines = 3)
        HomePillButton(action, icon, primary) { onAction() }
    }
}

// --- Football ---------------------------------------------------------------

private fun matchTimeText(m: FootballMatch): String = when (m.state) {
    "in" -> m.clock.ifBlank { m.status.ifBlank { "LIVE" } }
    "post" -> m.status.takeIf { it.isNotBlank() } ?: "FT"
    else -> {
        val s = m.start
        if (s.length >= 16 && 'T' in s) s.substring(11, 16) + " UTC" else m.status.ifBlank { tr("Upcoming") }
    }
}

private fun matchFooterText(m: FootballMatch): String? = when {
    m.broadcasts.isNotEmpty() -> m.broadcasts.take(2).joinToString(" · ")
    m.state == "in" && m.status.isNotBlank() && m.status != m.clock -> m.status
    m.state == "post" && m.detail.isNotBlank() -> m.detail
    else -> null
}

@Composable
private fun FootballSection(store: Store, nav: Nav, wide: Boolean) {
    val type = LocalType.current
    val feed = store.football
    var filter by remember { mutableStateOf(0) }
    val following = feed.followed()
    val shown = remember(feed.matches, following, filter) {
        val followed = following.toSet()
        when (filter) {
            1 -> orderFootball(feed.matches.filter { it.state == "in" }, followed, false)
            2 -> orderFootball(feed.matches, followed, true)
            else -> orderFootball(feed.matches, followed, false)
        }
    }
    val liveCount = remember(feed.matches) { feed.matches.count { it.state == "in" } }
    val cardW = if (wide) 300.dp else 250.dp
    Column(Modifier.fillMaxWidth()) {
        HomeSectionHead(tr("Live football"), tr("Today's matches, live first"), tr("Leagues")) { nav.push(Screen.FootballLeagues) }
        LRow(Modifier.padding(bottom = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            HomeChip(tr("All"), filter == 0, feed.matches.size) { filter = 0 }
            HomeChip(tr("Live"), filter == 1, liveCount) { filter = 1 }
            HomeChip(tr("My leagues"), filter == 2, following.size) { filter = 2 }
        }
        when {
            shown.isNotEmpty() -> LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(shown, key = { _, m -> m.id }) { _, match ->
                    FootballMatchCard(match, cardW) { nav.push(Screen.Match(match)) }
                }
            }
            feed.loading -> LRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) { repeat(if (wide) 3 else 2) { HomeBone(cardW, 150.dp, 18.dp) } }
            else -> HomeEmptyCard(
                title = when (filter) {
                    1 -> tr("No match is live right now")
                    2 -> tr("No match in your leagues today")
                    else -> tr("No football matches today")
                },
                body = null,
                action = tr("Refresh"),
                icon = Icons.refresh,
            ) { feed.refresh(true) }
        }
        if (feed.error != null && shown.isEmpty() && !feed.loading) {
            Spacer(Modifier.height(8.dp))
            Txt(feed.error ?: "", type.small.copy(fontWeight = FontWeight.Normal), maxLines = 2)
        }
    }
}

@Composable
private fun FootballMatchCard(m: FootballMatch, width: Dp, onClick: (() -> Unit)? = null) {
    val type = LocalType.current
    val shape = RoundedCornerShape(18.dp)
    val interaction = if (onClick != null) Modifier.pressable(18.dp, onClick = onClick) else Modifier
    Column(
        interaction.width(width).background(Ink.raised, shape).border(1.dp, Ink.lineAt(.5f), shape).padding(14.dp),
        Arrangement.spacedBy(10.dp),
    ) {
        LRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Txt(m.leagueName, type.small.copy(fontWeight = FontWeight.Normal), Modifier.weight(1f), maxLines = 1)
            val live = m.state == "in"
            LRow(Modifier, Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
                if (live) Box(Modifier.size(7.dp).background(Ink.chili, CircleShape))
                Txt(matchTimeText(m), type.small.copy(color = if (live) Ink.chili else Ink.ivory, fontWeight = FontWeight.Bold), maxLines = 1)
            }
        }
        FootballTeamLine(m.home, if (m.state != "pre") m.home.score.ifBlank { "0" } else null)
        FootballTeamLine(m.away, if (m.state != "pre") m.away.score.ifBlank { "0" } else null)
        val foot = matchFooterText(m)
        if (foot != null) Txt(foot, type.small.copy(fontWeight = FontWeight.Normal), maxLines = 1)
    }
}

@Composable
private fun FootballTeamLine(team: FootballTeam, score: String?) {
    val type = LocalType.current
    LRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(Modifier.size(24.dp).background(Ink.raised, CircleShape), Alignment.Center) {
            Txt(team.name.take(1).uppercase(), type.small.copy(color = Ink.mute, fontWeight = FontWeight.Bold), maxLines = 1)
            if (team.logo.isNotBlank()) AsyncImage(team.logo, null, Modifier.fillMaxSize().clip(CircleShape), contentScale = ContentScale.Fit)
        }
        Txt(team.name, type.label.copy(fontWeight = FontWeight.SemiBold), Modifier.weight(1f), maxLines = 1)
        if (score != null) Txt(score, type.label.copy(fontWeight = FontWeight.Black), maxLines = 1)
    }
}

// --- Movies -----------------------------------------------------------------

private fun scoreText(score: Double): String = (kotlin.math.round(score * 10) / 10).toString()

@Composable
private fun MovieCard(item: MovieFeedItem, width: Dp, onClick: () -> Unit) {
    val type = LocalType.current
    val posterShape = RoundedCornerShape(14.dp)
    val title = item.title
    val score = title.score?.takeIf { it > 0 && it <= 10 }
    val year = title.year ?: item.released?.take(4)?.toIntOrNull()
    val provider = item.providerLabel()
    Column(Modifier.width(width).pressable(16.dp, onClick = onClick), Arrangement.spacedBy(3.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(posterShape).background(Ink.raised)
                .border(1.dp, Ink.lineAt(.45f), posterShape),
        ) {
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Ink.raised, Ink.base))), Alignment.Center) {
                Icon(Icons.film, 34.dp, Ink.mute.copy(alpha = .55f))
            }
            if (!title.poster.isNullOrBlank()) {
                AsyncImage(title.poster, title.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            Box(Modifier.fillMaxWidth().align(Alignment.BottomCenter).height(46.dp).background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xB3000000)))))
            Box(
                Modifier.align(Alignment.BottomStart).padding(8.dp).background(Color(0xCC000000), RoundedCornerShape(7.dp))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            ) {
                Txt(provider, type.small.copy(color = Color.White, fontWeight = FontWeight.Bold), maxLines = 1)
            }
            if (score != null) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(8.dp).background(Color(0xCC000000), RoundedCornerShape(7.dp))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    Txt("★ " + scoreText(score), type.small.copy(color = Color.White, fontWeight = FontWeight.Bold), maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Txt(title.name, type.label.copy(fontWeight = FontWeight.SemiBold), maxLines = 2)
        val meta = listOfNotNull(year?.toString(), score?.let { "★ " + scoreText(it) }).joinToString("  ·  ").ifEmpty { tr("Movie") }
        Txt(meta, type.small.copy(fontWeight = FontWeight.Normal), maxLines = 1)
    }
}

@Composable
private fun MovieGrid(items: List<MovieFeedItem>, nav: Nav, maxCols: Int = 6) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 14.dp
        val minW = if (maxWidth > 700.dp) 140.dp else 104.dp
        val cols = ((maxWidth + gap) / (minW + gap)).toInt().coerceIn(2, maxCols)
        val w = (maxWidth - gap * (cols - 1)) / cols
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
            items.chunked(cols).forEach { row ->
                LRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(gap), Alignment.Top) {
                    row.forEach { item -> MovieCard(item, w) { nav.push(Screen.DetailsOf(item.title)) } }
                    repeat(cols - row.size) { Spacer(Modifier.width(w)) }
                }
            }
        }
    }
}

@Composable
private fun MovieGridSkeleton(wide: Boolean) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 14.dp
        val minW = if (wide) 132.dp else 104.dp
        val cols = ((maxWidth + gap) / (minW + gap)).toInt().coerceIn(2, 6)
        val w = (maxWidth - gap * (cols - 1)) / cols
        LRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(gap), Alignment.Top) {
            repeat(cols) { HomeBone(w, w * 1.5f, 14.dp) }
        }
    }
}

@Composable
private fun NewMoviesSection(store: Store, nav: Nav, wide: Boolean) {
    val feed = store.movies
    val extras = store.prefs.extras
    val count = extras.newMoviesCount.coerceIn(6, 60)
    val items = remember(feed.items, count) { feed.items.take(count) }
    val providers = feed.providers()
    val sources = providers.count { it.key !in extras.movieOff }
    Column(Modifier.fillMaxWidth()) {
        HomeSectionHead(
            title = tr("New Movies"),
            subtitle = tr("Newest films from {1} sources", sources.coerceAtLeast(1)),
            action = if (items.isNotEmpty()) tr("View all") else null,
            onAction = if (items.isNotEmpty()) ({ nav.push(Screen.NewMovies) }) else null,
        )
        when {
            items.isNotEmpty() -> MovieGrid(items, nav)
            feed.loading -> MovieGridSkeleton(wide)
            else -> HomeEmptyCard(
                title = feed.error ?: tr("New movies couldn't load"),
                body = null,
                action = tr("Try again"),
                icon = Icons.refresh,
                primary = true,
            ) { feed.refresh(true) }
        }
    }
}

// --- Detail screens ---------------------------------------------------------

@Composable
private fun HomeScreenTitle(text: String, nav: Nav, modifier: Modifier = Modifier) {
    val type = LocalType.current
    LRow(modifier, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        if (!LocalStore.current.platform.isTv) {
            Box(
                Modifier.size(40.dp).background(Ink.raised, RoundedCornerShape(20.dp)).pressable(20.dp) { nav.pop() },
                Alignment.Center,
            ) { Icon(Icons.back, 18.dp, Ink.ivory) }
        }
        Txt(text, type.title, Modifier.weight(1f), maxLines = 2)
    }
}

private fun searchQueryFor(m: FootballMatch): String = m.home.name.ifBlank { m.away.name }

@Composable
fun MatchScreen(s: Screen.Match, nav: Nav) {
    val store = LocalStore.current
    val type = LocalType.current
    val wide = LocalWide.current
    val live = store.live
    val edge = if (wide) 28.dp else 20.dp
    val list = rememberLazyListState()
    val match = store.football.matches.firstOrNull { it.id == s.match.id } ?: s.match
    LaunchedEffect(Unit) { live.start(); store.football.refresh(false) }
    val channels = remember(match, live.channels) { footballChannels(match, live.channels) }
    fun searchAll() {
        val sc = Screen.LiveChannels()
        sc.query.setTextAndPlaceCursorAtEnd(searchQueryFor(match))
        nav.push(sc)
    }
    val cardW = if (wide) 148.dp else 118.dp
    Box(Modifier.fillMaxSize().ground()) {
        Margins(60.dp, 64.dp) {
            LazyColumn(
                Modifier.fillMaxSize().focusGroup().scrollBar(list), state = list,
                contentPadding = PaddingValues(edge, 24.dp, edge, 110.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                item(key = "match-title") { HomeScreenTitle(tr("Match"), nav) }
                item(key = "match-board") { FootballMatchCard(match, if (wide) 420.dp else 320.dp) }
                item(key = "match-channels-head") {
                    Column(Modifier, Arrangement.spacedBy(10.dp)) {
                        Txt(tr("Channels for this match"), type.row, maxLines = 1)
                        Txt(tr("Live TV channels from your playlists and extensions whose names mention these teams or league."), type.body, maxLines = 3)
                        LRow(Modifier, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                            HomePillButton(tr("Search all channels"), Icons.search, primary = true) { searchAll() }
                            HomePillButton(tr("Refresh"), Icons.refresh) { if (!live.loading) live.reload() }
                        }
                    }
                }
                if (channels.isEmpty()) item(key = "match-empty") {
                    if (live.loading && live.channels.isEmpty()) LRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) { repeat(if (wide) 4 else 2) { HomeBone(cardW, 132.dp) } }
                    else HomeEmptyCard(
                        title = tr("No channel names mention these teams yet."),
                        body = tr("Search all Live TV channels, or add a sports playlist or extension in Live TV settings."),
                        action = tr("Live TV settings"),
                        icon = Icons.settings,
                    ) { nav.push(Screen.Setting(Part.Live)) }
                } else {
                    val cols = if (wide) 5 else 3
                    itemsIndexed(channels.chunked(cols), key = { i, _ -> "ch-row-$i" }) { _, row ->
                        LRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.Top) {
                            row.forEach { c ->
                                ChannelCard(c, cardW, live.nameOf(c.feed, c.from), { live.open(c, nav) }, { live.held(c, nav) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChannelCard(c: Channel, width: Dp, from: String, onClick: () -> Unit, onLong: () -> Unit) {
    val type = LocalType.current
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier.width(width).pressable(14.dp, onLong = onLong, onClick = onClick)
            .background(Ink.raised, shape).border(1.dp, Ink.lineAt(.45f), shape).padding(12.dp),
        Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(36.dp).background(Ink.pandan.copy(alpha = .16f), CircleShape), Alignment.Center) { Icon(Icons.tv, 18.dp, Ink.pandan) }
        Txt(c.title.name, type.label, maxLines = 2)
        if (from.isNotBlank()) Txt(from, type.small.copy(fontWeight = FontWeight.Normal), maxLines = 1)
    }
}

@Composable
private fun HomeSearchBox(value: String, hint: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val type = LocalType.current
    val shape = RoundedCornerShape(14.dp)
    LRow(
        modifier.fillMaxWidth().background(Ink.raised, shape).border(1.dp, Ink.lineAt(.45f), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Icon(Icons.search, 17.dp, Ink.mute)
        Box(Modifier.weight(1f), Alignment.CenterStart) {
            if (value.isEmpty()) Txt(hint, type.body, maxLines = 1)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = type.label.copy(color = Ink.ivory),
                cursorBrush = SolidColor(Ink.pandan),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun FootballLeaguesScreen(nav: Nav) {
    val store = LocalStore.current
    val type = LocalType.current
    val wide = LocalWide.current
    val feed = store.football
    val edge = if (wide) 28.dp else 20.dp
    val list = rememberLazyListState()
    var query by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { feed.refresh(false) }
    val followed = store.prefs.extras.footballLeagues ?: FOOTBALL_TOP5
    val raw = feed.allLeagues
    val shown = remember(raw, query) {
        val q = query.trim()
        if (q.isEmpty()) raw else raw.filter { it.name.contains(q, true) || it.slug.contains(q, true) }
    }
    fun toggle(slug: String) {
        val now = store.prefs.extras.footballLeagues ?: FOOTBALL_TOP5
        val next = if (slug in now) now - slug else now + slug
        store.setPrefs { it.copy(extras = it.extras.copy(footballLeagues = next)) }
    }
    Box(Modifier.fillMaxSize().ground()) {
        Margins(80.dp, 64.dp) {
            LazyColumn(
                Modifier.fillMaxSize().focusGroup().scrollBar(list), state = list,
                contentPadding = PaddingValues(edge, 24.dp, edge, 110.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "leagues-title") { HomeScreenTitle(tr("Football leagues"), nav) }
                item(key = "leagues-tools") {
                    Column(Modifier, Arrangement.spacedBy(10.dp)) {
                        Txt(tr("Followed leagues come first on Home's live football. All still shows every league playing today."), type.body, maxLines = 3)
                        LRow(Modifier, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                            HomeSearchBox(query, tr("Find a league"), { query = it }, Modifier.weight(1f))
                            HomePillButton(tr("Top 5"), Icons.refresh) {
                                store.setPrefs { it.copy(extras = it.extras.copy(footballLeagues = null)) }
                                store.notice = tr("Top 5 leagues followed")
                            }
                        }
                        Txt(if (query.isBlank()) tr("{1} leagues · {2} followed", shown.size, followed.size) else tr("{1} found", shown.size), type.small.copy(fontWeight = FontWeight.Normal), maxLines = 1)
                    }
                }
                if (shown.isEmpty()) item(key = "leagues-none") { Txt(tr("No league matches that name."), type.body, maxLines = 2) }
                else itemsIndexed(shown, key = { _, l -> "league-${l.slug}" }) { _, league ->
                    LeagueToggleRow(league, league.slug in followed) { toggle(league.slug) }
                }
            }
        }
    }
}

@Composable
private fun LeagueToggleRow(league: FootballLeague, on: Boolean, onClick: () -> Unit) {
    val type = LocalType.current
    val shape = RoundedCornerShape(14.dp)
    LRow(
        Modifier.fillMaxWidth().pressable(14.dp, onClick = onClick)
            .background(if (on) Ink.pandan.copy(alpha = .12f) else Ink.raised, shape)
            .border(1.dp, if (on) Ink.pandan else Ink.lineAt(.45f), shape)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(24.dp).background(if (on) Ink.pandan else Color.Transparent, CircleShape)
                .border(1.5.dp, if (on) Ink.pandan else Ink.mute, CircleShape),
            Alignment.Center,
        ) { if (on) Icon(Icons.check, 14.dp, Ink.on) }
        Txt(league.name, type.label, Modifier.weight(1f), maxLines = 2)
    }
}

@Composable
fun NewMoviesScreen(nav: Nav) {
    val store = LocalStore.current
    val type = LocalType.current
    val wide = LocalWide.current
    val feed = store.movies
    val edge = if (wide) 56.dp else 20.dp
    val list = rememberLazyListState()
    LaunchedEffect(Unit) { feed.refresh(false) }
    BoxWithConstraints(Modifier.fillMaxSize().ground()) {
        val gap = 14.dp
        val minW = if (wide) 140.dp else 104.dp
        val cols = ((maxWidth - edge * 2 + gap) / (minW + gap)).toInt().coerceIn(2, 6)
        val w = (maxWidth - edge * 2 - gap * (cols - 1)) / cols
        Margins(60.dp, 64.dp) {
            LazyColumn(
                Modifier.fillMaxSize().focusGroup().scrollBar(list), state = list,
                contentPadding = PaddingValues(edge, 24.dp, edge, 110.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "new-movies-title") {
                    Column(Modifier, Arrangement.spacedBy(10.dp)) {
                        LRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { HomeScreenTitle(tr("New Movies"), nav) }
                            HomePillButton(tr("Refresh"), Icons.refresh) { if (!feed.loading) feed.refresh(true) }
                        }
                        val providers = feed.providers().count { it.key !in store.prefs.extras.movieOff }
                        Txt(tr("Newest films from TMDB, your add-ons and extensions ({1} sources)", providers.coerceAtLeast(1)), type.small.copy(fontWeight = FontWeight.Normal), maxLines = 2)
                    }
                }
                if (feed.items.isEmpty()) {
                    item(key = "new-movies-empty") {
                        if (feed.loading) MovieGridSkeleton(wide)
                        else HomeEmptyCard(
                            title = feed.error ?: tr("New movies couldn't load"),
                            body = null,
                            action = tr("Try again"),
                            icon = Icons.refresh,
                            primary = true,
                        ) { feed.refresh(true) }
                    }
                } else itemsIndexed(feed.items.chunked(cols), key = { i, _ -> "new-movie-row-$i" }) { _, row ->
                    LRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(gap), Alignment.Top) {
                        row.forEach { item -> MovieCard(item, w) { nav.push(Screen.DetailsOf(item.title)) } }
                        repeat(cols - row.size) { Spacer(Modifier.width(w)) }
                    }
                }
            }
        }
    }
}
