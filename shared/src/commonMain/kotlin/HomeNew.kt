package com.moviesstreaming

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as lazyItems
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

val FOOTBALL_REFRESH = listOf(0, 15, 30, 60, 120)
val MOVIE_COUNTS = listOf(12, 18, 24, 36, 48)

/** One line under Home page in Settings, saying what is on and how many sources feed the film grid. */
fun homePageSummary(store: Store): String? {
    val e = store.prefs.extras
    val on = listOfNotNull(if (e.footballOn) tr("Football") else null, if (e.newMoviesOn) tr("New movies") else null)
    return when {
        on.isEmpty() -> tr("Off")
        on.size == 1 -> on[0]
        else -> tr("Football and new movies")
    }
}

private fun kickoffLabel(m: FootballMatch): String {
    val s = m.start
    if (s.length >= 16 && 'T' in s) return s.substring(11, 16) + " UTC"
    return m.status.ifBlank { tr("Upcoming") }
}

private fun stateLabel(m: FootballMatch): String = when (m.state) {
    "in" -> m.clock.ifBlank { m.status.ifBlank { "LIVE" } }
    "post" -> {
        val s = m.status
        when {
            s.contains("Full", true) || s.equals("FT", true) || s.contains("Final", true) -> "FT"
            s.isNotBlank() -> s
            else -> "FT"
        }
    }
    else -> kickoffLabel(m)
}

private fun matchHasScore(m: FootballMatch) = m.state != "pre"
private fun scoreOf(team: FootballTeam) = team.score.ifBlank { "0" }

@Composable
private fun LinkButton(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    val type = LocalType.current
    androidx.compose.foundation.layout.Row(Modifier.pressable(16.dp, onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
        if (icon != null) Icon(icon, 14.dp, Ink.mute)
        Txt(text, type.small)
    }
}

/** A match's board: league, clock, both crests, names and score (or kickoff), and where it is broadcast if known. */
@Composable
private fun FootballBoard(m: FootballMatch, modifier: Modifier = Modifier, onFocus: (() -> Unit)? = null, onClick: (() -> Unit)? = null) {
    val type = LocalType.current
    val shape = RoundedCornerShape(18.dp)
    val base = if (onClick != null) modifier.pressable(18.dp, onFocus = onFocus, onClick = onClick) else modifier
    Column(base.background(Ink.raised, shape).border(1.dp, Ink.lineAt(.55f), shape).padding(horizontal = 14.dp, vertical = 12.dp)) {
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Txt(m.leagueName, type.small.copy(color = Ink.mute, fontWeight = FontWeight.Normal), Modifier.weight(1f), 1)
            val live = m.state == "in"
            androidx.compose.foundation.layout.Row(Modifier, Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
                if (live) Box(Modifier.size(7.dp).background(Ink.chili, CircleShape))
                Txt(stateLabel(m), type.small.copy(color = if (live) Ink.chili else Ink.ivory, fontWeight = FontWeight.Bold), maxLines = 1)
            }
        }
        Spacer(Modifier.height(10.dp))
        TeamLine(m.home, if (matchHasScore(m)) scoreOf(m.home) else null)
        Spacer(Modifier.height(7.dp))
        TeamLine(m.away, if (matchHasScore(m)) scoreOf(m.away) else null)
        val line = when {
            m.broadcasts.isNotEmpty() -> m.broadcasts.take(2).joinToString(" · ")
            m.state == "post" && m.detail.isNotBlank() -> m.detail
            m.state == "in" && m.status.isNotBlank() && m.status != m.clock -> m.status
            else -> null
        }
        if (line != null) {
            Spacer(Modifier.height(9.dp))
            Txt(line, type.small.copy(color = Ink.mute, fontWeight = FontWeight.Normal), Modifier.fillMaxWidth(), 1)
        }
    }
}

@Composable
private fun TeamLine(team: FootballTeam, score: String?) {
    val type = LocalType.current
    androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (team.logo.isNotBlank()) AsyncImage(team.logo, null, Modifier.size(24.dp), contentScale = ContentScale.Fit)
        else Box(Modifier.size(24.dp).background(Ink.line, CircleShape))
        Txt(team.name, type.label.copy(fontWeight = FontWeight.SemiBold), Modifier.weight(1f), 1)
        if (score != null) Txt(score, type.label.copy(fontWeight = FontWeight.Black))
    }
}

/** Home's live football strip, at the top: today's matches from all leagues, Top 5 / followed first, editable. */
@Composable
fun FootballRow(nav: Nav, edge: Dp, first: FocusRequester? = null, onFocus: ((FootballMatch) -> Unit)? = null) {
    val store = LocalStore.current; val type = LocalType.current; val wide = LocalWide.current
    val feed = store.football
    LaunchedEffect(Unit) { feed.refresh(false) }
    val every = store.prefs.extras.footballRefresh
    LaunchedEffect(every) { if (every > 0) while (true) { delay(every * 1000L); feed.refresh(true) } }
    if (!store.prefs.extras.footballOn || store.space != null || store.prefs.mediaNow != Media.Films) return
    if (feed.matches.isEmpty() && !feed.loading && feed.error != null) return
    var filter by remember { mutableStateOf(0) } // 0 all, 1 live now, 2 my leagues
    val following = feed.followed()
    val shown = remember(feed.matches, following, filter) {
        val set = following.toSet()
        when (filter) {
            1 -> orderFootball(feed.matches.filter { it.state == "in" }, set, false)
            2 -> orderFootball(feed.matches, set, true)
            else -> orderFootball(feed.matches, set, false)
        }
    }
    val liveCount = remember(feed.matches) { feed.matches.count { it.state == "in" } }
    val cardW = if (wide) 310.dp else 258.dp
    Column(Modifier.padding(bottom = 22.dp)) {
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(start = edge, end = edge, bottom = 8.dp).height(34.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Icon(Icons.play, 20.dp, Ink.pandan)
            Txt(tr("Live football"), type.row, Modifier.weight(1f), 1)
            if (feed.loading) Txt(tr("Updating…"), type.small.copy(color = Ink.mute), Modifier.padding(end = 4.dp), 1)
            LinkButton(tr("Edit leagues"), Icons.edit) { nav.push(Screen.FootballLeagues) }
        }
        androidx.compose.foundation.layout.Row(Modifier.padding(start = edge, end = edge, bottom = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Chip(tr("All"), filter == 0, count = feed.matches.size) { filter = 0 }
            Chip(tr("Live"), filter == 1, count = liveCount) { filter = 1 }
            Chip(tr("My leagues"), filter == 2, count = following.size) { filter = 2 }
        }
        if (shown.isEmpty()) {
            if (feed.loading) {
                Margins(edge, edge) { LazyRow(Modifier.focusGroup(), contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(12.dp)) { items(if (wide) 4 else 3) { Bone(Modifier.size(cardW, 142.dp), 18.dp) } } }
            } else Box(Modifier.padding(horizontal = edge).height(80.dp).fillMaxWidth().background(Ink.raised, RoundedCornerShape(16.dp)), Alignment.Center) {
                Txt(
                    when (filter) { 1 -> tr("No match is live right now"); 2 -> tr("No match in your leagues today"); else -> tr("No football matches today") },
                    type.body.copy(color = Ink.mute), Modifier.padding(horizontal = 16.dp), 2,
                )
            }
        } else {
            Margins(edge, edge) {
                LazyRow(Modifier.kept().focusGroup(), contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    itemsIndexed(shown, key = { _, m -> m.id }) { i, m ->
                        FootballBoard(m, (if (i == 0 && first != null) Modifier.focusRequester(first) else Modifier).width(cardW), onFocus = { onFocus?.invoke(m) }) { nav.push(Screen.Match(m)) }
                    }
                }
            }
        }
    }
}

private fun matchChannelQuery(m: FootballMatch): String = m.home.name.ifBlank { m.away.name }

/** One match in full, with the live channels that mention its teams or league. */
@Composable
fun MatchScreen(s: Screen.Match, nav: Nav) {
    val store = LocalStore.current; val type = LocalType.current; val wide = LocalWide.current
    val live = store.live
    val edge = if (wide) 28.dp else 20.dp
    val match = store.football.matches.firstOrNull { it.id == s.match.id } ?: s.match
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { live.start(); store.football.refresh(false) }
    LaunchedEffect(match.id) { if (matchChannelQuery(match).isNotEmpty()) Unit }
    val channels = remember(match, live.channels) { footballChannels(match, live.channels) }
    val size = if (store.platform.hasWindow && wide) 132.dp else if (wide) 112.dp else 92.dp
    val cols = maxOf(2, ((if (wide) 4 else 3).coerceAtMost(channels.size.coerceAtLeast(1))))
    fun searchAll() { val sc = Screen.LiveChannels(); sc.query.setTextAndPlaceCursorAtEnd(matchChannelQuery(match)); nav.push(sc) }
    Box(Modifier.fillMaxSize().ground()) {
        Margins(60.dp, 64.dp) {
            LazyColumn(Modifier.fillMaxSize().focusGroup(), contentPadding = PaddingValues(edge, 24.dp, edge, 110.dp)) {
                item(key = " head") { PageName(tr("Match"), nav, Modifier.padding(bottom = 16.dp)) }
                item(key = " board") {
                    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 20.dp)) {
                        FootballBoard(match, Modifier.fillMaxWidth().widthIn(max = 760.dp), onFocus = null, onClick = null)
                    }
                }
                item(key = " channels head") {
                    Column(Modifier.padding(bottom = 12.dp)) {
                        Txt(tr("Channels for this match"), type.row, Modifier.padding(bottom = 4.dp))
                        Txt(tr("Live TV channels from your playlists and extensions whose names mention {1} or {2}.", match.home.name, match.away.name), type.body.copy(color = Ink.mute), maxLines = 3)
                        Spacer(Modifier.height(12.dp))
                        androidx.compose.foundation.layout.Row(Modifier, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                            Button(tr("Search all channels"), Icons.search, Look.Plain, Modifier.focusRequester(first)) { searchAll() }
                            Button(tr("Refresh"), Icons.refresh, Look.Plain, enabled = !live.loading) { live.reload() }
                        }
                    }
                }
                if (channels.isEmpty()) {
                    item(key = " none") {
                        if (live.loading && live.channels.isEmpty()) androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(14.dp)) { repeat(if (wide) 5 else 3) { Bone(Modifier.size(size), 18.dp) } }
                        else Column(Modifier.fillMaxWidth().background(Ink.raised, RoundedCornerShape(16.dp)).padding(18.dp), Arrangement.spacedBy(10.dp)) {
                            Txt(tr("No channel names mention these teams yet."), type.body)
                            Txt(tr("Search all Live TV channels, or add a sports playlist or extension in Live TV settings."), type.small.copy(color = Ink.mute), maxLines = 3)
                            androidx.compose.foundation.layout.Row(Modifier, Arrangement.spacedBy(10.dp)) {
                                Button(tr("Search all channels"), Icons.search, Look.Primary) { searchAll() }
                                Button(tr("Live TV settings"), Icons.settings) { nav.push(Screen.Setting(Part.Live)) }
                            }
                        }
                    }
                } else {
                    val chunks = channels.chunked(cols)
                    itemsIndexed(chunks, key = { i, _ -> " row $i" }) { _, row ->
                        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(bottom = 18.dp), Arrangement.spacedBy(14.dp)) {
                            for (c in row) ChannelTile(c, size, from = live.nameOf(c.feed, c.from), onClick = { live.open(c, nav) }, onLong = { live.held(c, nav) })
                        }
                    }
                }
            }
        }
    }
}

/** The leagues followed on Home: all ESPN soccer leagues, searchable, with Top 5 reset. */
@Composable
fun FootballLeaguesScreen(nav: Nav) {
    val store = LocalStore.current; val type = LocalType.current; val wide = LocalWide.current
    val feed = store.football
    val edge = if (wide) 28.dp else 20.dp
    val query = remember { TextFieldState() }
    val search = query.text.toString().trim()
    LaunchedEffect(Unit) { feed.refresh(false) }
    val followed = store.prefs.extras.footballLeagues ?: FOOTBALL_TOP5
    val rawLeagues = feed.allLeagues
    val all = remember(rawLeagues, search) { if (search.isBlank()) rawLeagues else rawLeagues.filter { it.name.contains(search, true) || it.slug.contains(search, true) } }
    fun toggle(slug: String) {
        val now = store.prefs.extras.footballLeagues ?: FOOTBALL_TOP5
        val next = if (slug in now) now - slug else now + slug
        store.setPrefs { it.copy(extras = it.extras.copy(footballLeagues = next)) }
    }
    Box(Modifier.fillMaxSize().ground()) {
        Margins(80.dp, 64.dp) {
            LazyColumn(Modifier.fillMaxSize().focusGroup(), contentPadding = PaddingValues(edge, 24.dp, edge, 110.dp)) {
                item(key = " head") { PageName(tr("Football leagues"), nav, Modifier.padding(bottom = 8.dp)) }
                item(key = " about") {
                    Column(Modifier.padding(bottom = 14.dp), Arrangement.spacedBy(10.dp)) {
                        Txt(tr("Followed leagues come first on Home's live football. All shows every league playing today."), type.body.copy(color = Ink.mute), maxLines = 3)
                        androidx.compose.foundation.layout.Row(Modifier, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                            Field(query, tr("Find a league"), Modifier.weight(1f), ImeAction.Search, icon = Icons.search, onClear = { query.clearText() }) {}
                            Button(tr("Top 5"), Icons.refresh, Look.Plain) { store.setPrefs { it.copy(extras = it.extras.copy(footballLeagues = null)) }; store.notice = tr("Top 5 leagues followed") }
                        }
                        Txt(if (search.isBlank()) tr("{1} leagues · {2} followed", all.size, followed.size) else tr("{1} found", all.size), type.small.copy(color = Ink.mute))
                    }
                }
                if (all.isEmpty()) item(key = " none") { Txt(tr("No league matches that name."), type.body, Modifier.padding(vertical = 20.dp)) }
                else lazyItems(all, key = { "league " + it.slug }) { league ->
                    LeagueLine(league, league.slug in followed) { toggle(league.slug) }
                }
            }
        }
    }
}

@Composable
private fun LeagueLine(league: FootballLeague, on: Boolean, onClick: () -> Unit) {
    val type = LocalType.current
    val shape = RoundedCornerShape(14.dp)
    androidx.compose.foundation.layout.Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).pressable(14.dp, onClick = onClick)
            .background(if (on) Ink.pandan.copy(alpha = .12f) else Ink.raised, shape)
            .border(1.dp, if (on) Ink.pandan else Ink.lineAt(.5f), shape)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp).background(if (on) Ink.pandan else Color.Transparent, CircleShape).border(1.5.dp, if (on) Ink.pandan else Ink.mute, CircleShape), Alignment.Center) {
            if (on) Icon(Icons.check, 14.dp, Ink.on)
        }
        Txt(league.name, type.label, Modifier.weight(1f), 2)
    }
}

/** A provider tag on the poster; the grid uses the standard 2:3 PosterCard with ratings, quality tags and provider chip. */
@Composable
private fun FeedPosterCard(item: MovieFeedItem, w: Dp, onFocus: (() -> Unit)? = null, nav: Nav) {
    val note = item.released?.take(10)?.let { d -> if (d.length >= 10) d else item.title.year?.toString() } ?: item.title.year?.toString()
    PosterCard(item.title, w, onFocus = onFocus, note = note, tall = 1.5f, provider = item.providerLabel()) { nav.push(Screen.DetailsOf(item.title)) }
}

/** Home's New movies grid: newest from TMDB and every enabled add-on/extension, all in the same poster box. */
@Composable
fun NewMoviesGrid(nav: Nav, edge: Dp, first: FocusRequester? = null, onFocus: ((Title) -> Unit)? = null) {
    val store = LocalStore.current; val type = LocalType.current; val wide = LocalWide.current
    val feed = store.movies
    LaunchedEffect(Unit) { feed.refresh(false) }
    if (!store.prefs.extras.newMoviesOn || store.space != null || store.prefs.mediaNow != Media.Films) return
    val count = store.prefs.extras.newMoviesCount.coerceIn(6, 60)
    val items = remember(feed.items, count) { feed.items.take(count) }
    val providers = feed.providers()
    if (items.isEmpty() && !feed.loading && (feed.error != null && providers.isEmpty())) return
    if (items.isEmpty() && !feed.loading && providers.isEmpty()) return
    Column(Modifier.padding(bottom = 22.dp)) {
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(start = edge, end = edge, bottom = 4.dp).height(34.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Txt(tr("New movies"), type.row, Modifier.weight(1f), 1)
            if (feed.loading) Txt(tr("Updating…"), type.small.copy(color = Ink.mute), Modifier.padding(end = 4.dp), 1)
            if (items.isNotEmpty()) LinkButton(tr("View more"), Icons.forward) { nav.push(Screen.NewMovies) }
        }
        val sources = remember(providers, store.prefs.extras.movieOff) { providers.count { it.key !in store.prefs.extras.movieOff } }
        Txt(tr("Newest films from {1} sources", sources.coerceAtLeast(1)), type.small.copy(color = Ink.mute, fontWeight = FontWeight.Normal), Modifier.padding(start = edge, end = edge, bottom = 10.dp), 1)
        if (items.isEmpty()) {
            if (feed.loading) BoxWithConstraints(Modifier.fillMaxWidth()) {
                val gap = 14.dp; val minW = if (wide) 132.dp else 104.dp
                val cols = maxOf(2, ((maxWidth - edge * 2 + gap) / (minW + gap)).toInt()); val w = (maxWidth - edge * 2 - gap * (cols - 1)) / cols
                Column(Modifier.padding(horizontal = edge)) { androidx.compose.foundation.layout.Row(Modifier, Arrangement.spacedBy(gap)) { repeat(cols) { Bone(Modifier.size(w, w * 1.5f), 10.dp) } } }
            } else {
                Column(Modifier.padding(horizontal = edge).fillMaxWidth().background(Ink.raised, RoundedCornerShape(16.dp)).padding(16.dp), Arrangement.spacedBy(10.dp)) {
                    Txt(feed.error ?: tr("New movies couldn't load"), type.body, maxLines = 3)
                    Button(tr("Try again"), Icons.refresh, Look.Plain) { feed.refresh(true) }
                }
            }
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val gap = 14.dp; val minW = if (wide) 132.dp else 104.dp
                val cols = maxOf(2, ((maxWidth - edge * 2 + gap) / (minW + gap)).toInt())
                val w = (maxWidth - edge * 2 - gap * (cols - 1)) / cols
                Column(Modifier.padding(horizontal = edge), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    items.chunked(cols).forEachIndexed { rowIndex, row ->
                        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(gap), Alignment.Top) {
                            row.forEachIndexed { i, item ->
                                val m = if (rowIndex == 0 && i == 0 && first != null) Modifier.focusRequester(first) else Modifier
                                Box(m) { FeedPosterCard(item, w, onFocus = { onFocus?.invoke(item.title) }, nav = nav) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** All of Home's newest films in a full grid, in the same poster boxes. */
@Composable
fun NewMoviesScreen(nav: Nav) {
    val store = LocalStore.current; val type = LocalType.current; val wide = LocalWide.current
    val feed = store.movies
    val edge = if (wide) 56.dp else 20.dp
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { feed.refresh(false) }
    val gap = 14.dp; val minW = if (wide) 140.dp else 104.dp
    Box(Modifier.fillMaxSize().ground()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val cols = maxOf(2, ((maxWidth - edge * 2 + gap) / (minW + gap)).toInt())
            val w = (maxWidth - edge * 2 - gap * (cols - 1)) / cols
            LazyColumn(Modifier.fillMaxSize().focusGroup(), contentPadding = PaddingValues(edge, 24.dp, edge, 110.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item(key = " head") {
                    Column(Modifier, Arrangement.spacedBy(8.dp)) {
                        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { PageName(tr("New movies"), nav) }
                            if (feed.loading) Txt(tr("Updating…"), type.small.copy(color = Ink.mute), Modifier.padding(end = 4.dp), 1)
                            LinkButton(tr("Refresh"), Icons.refresh) { feed.refresh(true) }
                        }
                        val sources = feed.providers().count { it.key !in store.prefs.extras.movieOff }
                        Txt(tr("Newest films from TMDB, your add-ons and extensions ({1} sources)", sources.coerceAtLeast(1)), type.small.copy(color = Ink.mute), Modifier.padding(bottom = 6.dp), 2)
                    }
                }
                if (feed.items.isEmpty()) {
                    if (feed.loading) item(key = " bones") { androidx.compose.foundation.layout.Row(Modifier, Arrangement.spacedBy(gap)) { repeat(cols) { Bone(Modifier.size(w, w * 1.5f), 10.dp) } } }
                    else item(key = " none") {
                        Column(Modifier.fillMaxWidth().background(Ink.raised, RoundedCornerShape(16.dp)).padding(18.dp), Arrangement.spacedBy(12.dp)) {
                            Txt(feed.error ?: tr("New movies couldn't load"), type.body, maxLines = 3)
                            androidx.compose.foundation.layout.Row(Modifier, Arrangement.spacedBy(10.dp)) { Button(tr("Try again"), Icons.refresh, Look.Primary) { feed.refresh(true) }; Button(tr("Home page settings"), Icons.settings) { nav.openSetting(Part.HomePage) } }
                        }
                    }
                } else {
                    val chunks = feed.items.chunked(cols)
                    itemsIndexed(chunks, key = { i, _ -> " row $i" }) { rowIndex, row ->
                        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(gap), Alignment.Top) {
                            row.forEachIndexed { i, item ->
                                val m = if (rowIndex == 0 && i == 0) Modifier.focusRequester(first) else Modifier
                                Box(m) { FeedPosterCard(item, w, nav = nav) }
                            }
                        }
                    }
                }
            }
        }
    }
}
