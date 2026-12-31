package com.moviesstreaming

import androidx.compose.animation.core.*
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.border
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private const val CAST_FIRST_MS = 3500L

fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0); val h = s / 3600
    fun two(v: Long) = v.toString().padStart(2, '0')
    return if (h > 0) "$h:${two(s / 60 % 60)}:${two(s % 60)}" else "${s / 60}:${two(s % 60)}"
}

/** Where a video is and how long it is, "0:11  /  2:00:58", or how much is [left], "0:11  /  −2:00:47": whole seconds of each, so that the two always make the length. */
fun playTime(at: Long, all: Long, left: Boolean): String =
    clock(at) + "  /  " + if (left && all > 0) "−" + clock((all / 1000 - at.coerceAtLeast(0) / 1000) * 1000) else clock(all)

/** The controls' time, a button: pressed, the length becomes the time left, and back again, kept for the next video. As high as the buttons beside it, so a finger finds it; [within] is what is drawn round its words. */
@Composable
private fun PlayTime(p: Player, at: () -> Long, style: androidx.compose.ui.text.TextStyle, modifier: Modifier = Modifier, within: Modifier = Modifier) {
    val store = LocalStore.current
    Box(modifier.pressable(14.dp) { store.setPrefs { it.copy(turning = it.turning.copy(timeLeft = !it.turning.timeLeft)) } }.heightIn(min = 40.dp), Alignment.Center) {
        Txt(playTime(at(), p.durationMs, store.prefs.turning.timeLeft), style, within, maxLines = 1)
    }
}

/** An episode waiting in [player], one not playing: its streams, best first, and the one it has open. */
internal class Readied(val data: String, val player: Player, val streams: Streams, val at: Int = 0)

/** The page's player: Swipe's first title readied on Home ([WarmSwipe]), already on its first picture, where it opens on it; else its own. */
@Composable
private fun rememberFirstPlayer(store: Store, s: Screen.Play): Player {
    val warm = remember { takeSwipeWarm(store, s) }
    return if (warm != null) store.platform.rememberGiven(warm.player) else store.platform.rememberPlayer(store.prefs.buffer, store.prefs.software)
}

/** The episode the player readied on Home holds, taken up as one readied aside is ([takeSwipeWarm]). */
private fun readiedOnHome(store: Store, first: Player): Readied? = store.swipeTaken?.takeIf { it.player === first }?.let { w -> store.swipeTaken = null; Readied(w.data, w.player, w.streams!!, w.at) }

/** On a remote: left and right seek, OK pauses (or takes the skip that is offered), down goes to the buttons. */
/**
 * At the person's speed from the start, and on to the next episodes; a watch party plays at 1. Live TV, and a stream that turns out to be
 * live (a match as it is played, from a source of sports), at 1x: faster, it ran into the live edge and waited there, over and over
 * (Discord, "Make Live TV/sources play automatically at 1x"). Made faster by hand after, it stays so
 * until it has caught up with what is being sent ([atLiveEdge]) and then goes on at 1x, as YouTube does (Discord, Neko: it stalled every few seconds).
 */
@Composable
internal fun StartSpeed(store: Store, player: Player, title: Title) {
    LaunchedEffect(player) { val v = store.startSpeed(title); if (v != 1f && !store.party.active) player.changeSpeed(v) }
    LaunchedEffect(player) { snapshotFlow { player.live }.collect { if (it && player.speed != 1f) player.changeSpeed(1f) } }
    LaunchedEffect(player) { snapshotFlow { player.speed > 1f && player.atLiveEdge(title) }.collect { if (it) player.changeSpeed(1f) } }
}

/** Plays a stream the chosen TV can't take, here on this phone (the fallback only when casting fails). */
@Composable
private fun LocalFallback(player: Player, onClose: () -> Unit) {
    val store = LocalStore.current
    DisposableEffect(player) { onDispose { runCatching { player.release() } } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        key(player) { store.platform.Video(player, Modifier.fillMaxSize()) }
    }
    store.platform.BackHandler(true) { onClose() }
}

/**
 * The cast screen: the TV is found and picked first, then the stream is sent straight to it from the store's link
 * list, with no local video player, no orientation change and no mini player. Controls are the large [CastControls]
 * board. Only if the TV refuses the stream does a lean local fallback play here.
 */
@Composable
fun PlayerScreen(s: Screen.Play, nav: Nav, /** Kept for the small-video call site; cast mode ignores it. */ moves: MiniMoves? = null) {
    val store = LocalStore.current; val type = LocalType.current
    val caster = store.platform.caster
    val scope = rememberCoroutineScope()
    val prefs = store.prefs
    val episode = s.episodes[s.index]
    // The link list (addons/subtitles) is asked for in the background; no local player is created for it.
    // A source picked before opening this screen (Screen.Play.chosen) is kept first and selected at once.
    var streams by remember(s.title.key, episode.data, s.chosen) { mutableStateOf(s.chosen?.first) }
    var streamError by remember(s.title.key, episode.data) { mutableStateOf<String?>(null) }
    var lookup by remember(s.title.key, episode.data) { mutableIntStateOf(0) }
    LaunchedEffect(s.title.key, episode.data, lookup, s.chosen) {
        streamError = null
        streams = try {
            // The chosen link and the link this title played with before come first; the addons' fresh links follow.
            val last = store.lastLinkToPlay(s.title, episode.data)
            val got = store.streams(s.title, episode.data)
            val base = s.chosen?.first
            val links = (listOfNotNull(s.chosen?.second, base?.links?.getOrNull(0)).distinctBy { it.url } + base?.links.orEmpty() + last?.links.orEmpty() + got.links).distinctBy { it.url }
            val subtitles = ((base?.subtitles.orEmpty() + last?.subtitles.orEmpty() + got.subtitles)).distinctBy { it.url }
            Streams(links, subtitles, got.more || base?.more == true || last?.more == true)
        } catch (e: CancellationException) { throw e } catch (t: Throwable) { if (s.chosen != null) s.chosen.first else { streamError = t.message ?: tr("No streams were found for this title"); null } }
    }
    // TVs on this Wi-Fi are only looked for while this screen is open.
    var castList by remember { mutableStateOf(true) }
    DisposableEffect(caster) { caster?.look(true); onDispose { caster?.look(false) } }
    // The TV the person picks; nothing casts by itself.
    var target by remember { mutableStateOf<CastTarget?>(null) }
    var castPlayer by remember { mutableStateOf<CastPlayer?>(null) }
    var castError by remember { mutableStateOf<String?>(null) }
    var wantLocal by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(s.startMs) }
    // The link the person chose; empty means the chosen one from before opening, else the first playable link as default.
    var pickedUrl by remember(s.title.key, episode.data, s.chosen) { mutableStateOf(s.chosen?.second?.url) }
    var castAttempt by remember { mutableIntStateOf(0) }
    // Subtitles added while this cast page is open (found online or loaded as a file), kept for the TV and every later link.
    var extraSubs by remember(s.title.key, episode.data) { mutableStateOf<List<Subtitle>>(emptyList()) }
    // Soundtrack picked in the test player before casting: the TV is told to use it too.
    var audioPick by remember(s.title.key, episode.data) { mutableStateOf<Pair<Track, Int>?>(null) }
    var findingTestSub by remember { mutableStateOf(false) }
    fun addSubtitle(sub: Subtitle) {
        if (extraSubs.none { it.url == sub.url }) extraSubs = extraSubs + sub
        if (castPlayer != null) castAttempt++
        store.notice = tr("Subtitle added")
    }
    fun loadSubtitleFile() {
        store.platform.pickSubtitle { sub -> addSubtitle(sub) }
    }
    var openPanel by remember { mutableStateOf<Panel?>(null) }
    val defaultSource = s.title.source
    val sourceOf: (Stream) -> String = { link -> (link.by ?: defaultSource).let { store.source(it)?.name ?: it } }
    val allLinks = streams?.links.orEmpty()
    val playableLinks = allLinks.filter { !it.torrent && it.url.startsWith("http") }
    val shownLinks = playableLinks.ifEmpty { allLinks }
    val autoLink = playableLinks.firstOrNull() ?: allLinks.firstOrNull()
    val chosenLink = shownLinks.firstOrNull { it.url == pickedUrl } ?: autoLink
    fun pickLink(link: Stream) {
        pickedUrl = link.url
        // Already casting (or trying to): the effect below reopens the new link on the same TV.
        if (target != null && castPlayer != null) castAttempt++
    }
    // Reconnect to the TV if it dropped: the TV's own state is what the board reads.
    val nowPlayer = castPlayer
    val tick = remember { mutableIntStateOf(0) }
    LaunchedEffect(nowPlayer) { while (nowPlayer != null) { delay(500); position = nowPlayer.positionMs; tick.intValue++ } }
    fun stopAndHere() {
        val c = castPlayer
        castPlayer = null
        runCatching { c?.release() }
        store.platform.castKeepAlive(false)
        // The lean fallback: only when the person stops casting on purpose, and only locally.
        wantLocal = true
    }
    // A chosen TV and link: send the chosen stream straight there, as soon as the link list is known.
    LaunchedEffect(target, streams, chosenLink?.url, castAttempt) {
        val t = target ?: return@LaunchedEffect
        val got = streams ?: return@LaunchedEffect
        val c = caster ?: return@LaunchedEffect
        val link = chosenLink
        if (link == null) { streamError = tr("No playable streams were found for this title"); return@LaunchedEffect }
        castError = null
        castList = false
        // Changing the link or subtitles on the same TV: let go of the old one first.
        runCatching { castPlayer?.release() }; castPlayer = null
        val p = try { c.player(t).also { c.remember(t) } } catch (e: Throwable) { castError = tr("Could not connect to the TV"); return@LaunchedEffect }
        castPlayer = p
        audioPick?.let { (t, i) -> p.preferAudio(t.lang, t.label, i) }
        p.about = CastAbout(s.title.name, if (episode.number != null) episode.full() else null, s.art ?: s.title.poster, prefs.subtitleLang.takeIf { prefs.showSubtitles }, others = got.links)
        store.platform.castKeepAlive(true)
        val allSubs = (got.subtitles + extraSubs).distinctBy { it.url }
        runCatching { p.open(link, allSubs, position, false, 0, got.links) }.onFailure { castError = tr("The TV refused the stream") }
    }
    // The TV is gone: say so, do not jump into the phone player unless the person chooses.
    LaunchedEffect(nowPlayer) {
        val p = nowPlayer ?: return@LaunchedEffect
        snapshotFlow { p.lost }.collect { lost ->
            if (lost) { castError = tr("The TV disconnected"); castPlayer = null; store.platform.castKeepAlive(false); runCatching { p.release() } }
        }
    }
    // Leaving or closing the app does not stop the TV: the TV keeps playing and the keep-alive service holds the connection and relay.
    // Only an explicit Stop casting (or the TV dropping / finishing) releases the cast.
    DisposableEffect(Unit) { onDispose { store.platform.keepAwake(false) } }
    // Keep Wi-Fi and CPU awake while connected to the TV (foreground service).
    LaunchedEffect(castPlayer != null) { store.platform.castKeepAlive(castPlayer != null); store.platform.keepAwake(castPlayer != null) }
    store.platform.BackHandler(true) { nav.pop() }
    if (wantLocal) {
        val fallback = store.platform.rememberPlayer(0, false)
        LaunchedEffect(fallback) {
            streams?.let { g -> chosenLink?.let { l -> fallback.open(l, g.subtitles, position, false, 0, g.links) } }
        }
        LocalFallback(fallback) { nav.pop() }
        return
    }
    // While casting: the big cast board (its own controls, never rotates).
    val cp = castPlayer
    if (cp != null && !castList) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (s.art ?: s.title.poster != null) coil3.compose.AsyncImage(s.art ?: s.title.poster, null, Modifier.matchParentSize().graphicsLayer { alpha = .35f }, contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            CastControls(
                s.title.name, if (episode.number != null) episode.full() else null, cp.name.ifBlank { target?.name ?: "" }, cp, { position },
                hasPrevious = s.index > 0, hasNext = s.index + 1 < s.episodes.size, episodes = s.episodes.size > 1,
                onCastList = { castList = true }, onBack = { nav.pop() }, onStop = { stopAndHere() },
                onSeek = { ms -> position = ms; runCatching { cp.seekTo(ms) } },
                onStep = { by -> position = (position + by).coerceAtLeast(0); runCatching { cp.seekTo(position) } },
                onToggle = { runCatching { cp.toggle() } },
                onTurn = { d -> if (s.index + d in s.episodes.indices) { nav.pop(); nav.push(Screen.Play(s.title, s.episodes, s.index + d, 0, s.art)) } },
                onPanel = { panel -> openPanel = panel },
                timeline = {
                    val total = cp.durationMs.coerceAtLeast(0)
                    Box(Modifier.fillMaxWidth().height(34.dp).pointerInput(total) { detectTapGestures { off -> if (total > 0) { val ms = (off.x / size.width * total).toLong().coerceIn(0, total); position = ms; runCatching { cp.seekTo(ms) } } } }, Alignment.Center) {
                        Box(Modifier.fillMaxWidth().height(8.dp).background(Color(0x55FFFFFF), RoundedCornerShape(4.dp))) {
                            Box(Modifier.fillMaxWidth((position.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f)).height(8.dp).background(Color.White, RoundedCornerShape(4.dp)))
                        }
                    }
                },
            )
            val panel = openPanel
            if (panel != null) {
                store.platform.BackHandler(true) { openPanel = null }
                CastPanelOverlay(
                    panel = panel, cp = cp, streams = streams, links = shownLinks, chosenLink = chosenLink, picked = pickedUrl == chosenLink?.url,
                    sourceOf = sourceOf, s = s, episode = episode,
                    onPick = { link -> openPanel = null; pickLink(link); castList = false },
                    onEpisode = { i -> openPanel = null; nav.pop(); nav.push(Screen.Play(s.title, s.episodes, i, 0, s.art)) },
                    onRefresh = { lookup++ },
                    onAddSubtitle = { sub -> addSubtitle(sub) },
                    onLoadSubtitle = { loadSubtitleFile() },
                    extraSubtitles = extraSubs,
                    onClose = { openPanel = null },
                )
            }
        }
        return
    }
    // Choosing the TV: explicit list of found TVs; nothing connects on its own.
    Box(Modifier.fillMaxSize().background(Ink.base)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(20.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Box(Modifier.pressable(24.dp) { nav.pop() }.size(48.dp), Alignment.Center) { Icon(PlayerIcons.back, 24.dp, Ink.ivory) }
                Column(Modifier.weight(1f)) { Txt(s.title.name, type.title, maxLines = 1); if (episode.number != null) Txt(episode.full(), type.small.copy(color = Ink.mute), maxLines = 1) }
            }
            Spacer(Modifier.height(18.dp))
            Txt(if (castPlayer != null) tr("Change TV") else tr("Cast to a TV"), type.title)
            Txt(tr("Pick the TV you want to cast to. Nothing connects until you choose one."), type.small.copy(color = Ink.mute), Modifier.padding(top = 6.dp, bottom = 12.dp))
            if (castError != null) Txt(castError!!, type.small.copy(color = Color(0xFFFF8A80)), Modifier.padding(bottom = 10.dp))
            val wvc: (() -> Unit)? = if (store.platform.hasWebVideoCaster()) { {
                val got = streams; val link = chosenLink
                if (link != null) {
                    runCatching { castPlayer?.release() }; castPlayer = null
                    val ok = store.platform.castWithWebVideoCaster(link, got?.subtitles.orEmpty(), s.title.name, s.art ?: s.title.poster, position)
                    store.notice = if (ok) tr("Opened in Web Video Caster") else tr("Web Video Caster isn't there")
                }
            } } else null
            val targets = caster?.targets.orEmpty()
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                // Test the chosen video at the top of the page, before choosing a stream or TV.
                val cur = chosenLink
                val st = streams
                if (castPlayer == null && cur != null && st != null && !cur.torrent && !cur.url.startsWith("magnet:", true)) {
                    val testSubs = remember(st.subtitles, extraSubs) { (st.subtitles + extraSubs).filter { it.url.isNotBlank() }.distinctBy { it.url } }
                    SmallVideoTest(cur, testSubs, width = null, onFindOnline = { findingTestSub = true }, onLoadSubtitle = { loadSubtitleFile() }, onAudioPicked = { t, i -> audioPick = t to i })
                    Spacer(Modifier.height(4.dp))
                }
                // The link that will be cast (default: first playable) and every other link to choose instead.
                if (streams != null && shownLinks.isNotEmpty()) {
                    Txt(tr("Stream link"), type.row)
                    if (cur != null) Column(Modifier.fillMaxWidth().background(Ink.raised, RoundedCornerShape(14.dp)).border(1.dp, Ink.pandan, RoundedCornerShape(14.dp)).padding(14.dp), Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                            Txt(tr("Chosen link"), type.small.copy(color = Ink.mute))
                            Txt(if (pickedUrl == cur.url) tr("Your choice") else tr("Default (first playable)"), type.small.copy(color = Ink.pandan))
                        }
                        Txt(cur.name, type.label, maxLines = 8)
                    }
                    val groups = bySource(shownLinks, sourceOf)
                    val sourceNames = HashMap<String, String>().also { m -> for (g in groups) for (i in g.rows) m[shownLinks[i].url] = g.name }
                    val faces = shownLinks.map { l -> streamLine(l.name, l).face.let { f -> if (f.height <= 0 && l.quality > 0) f.copy(height = l.quality) else f } }
                    val biggest = shownLinks.indices.maxOfOrNull { i -> maxOf(faces[i].bytes, shownLinks[i].bytes.toDouble()) } ?: 0.0
                    for ((i, link) in shownLinks.withIndex()) {
                        CastStreamCard(link, faces[i], sourceNames[link.url], biggest, on = link.url == chosenLink?.url, defaultTag = link.url == autoLink?.url) { pickLink(link) }
                    }
                    Spacer(Modifier.height(6.dp))
                }
                Txt(tr("TV on this Wi-Fi"), type.row)
                if (targets.isEmpty()) {
                    var long by remember { mutableStateOf(false) }
                    LaunchedEffect(targets) { delay(8000); long = true }
                    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        if (long) Icon(PlayerIcons.tv, 22.dp, Ink.mute) else Busy()
                        Txt(if (long) tr("No TV found on this Wi-Fi. Casting needs a Chromecast, Google TV or DLNA TV on the same Wi-Fi.") else tr("Looking for TVs on this Wi-Fi"), type.body.copy(color = Ink.mute), maxLines = 4)
                    }
                }
                for (t in targets) Row(
                    Modifier.fillMaxWidth().pressable(16.dp) { if (castPlayer != null) runCatching { castPlayer?.release() }; castPlayer = null; target = t; position = 0L; castList = false; castAttempt++ }
                        .background(Ink.base, RoundedCornerShape(16.dp)).border(1.dp, Ink.line, RoundedCornerShape(16.dp)).padding(horizontal = 18.dp, vertical = 16.dp),
                    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                ) {
                    Icon(PlayerIcons.tv, 24.dp, Ink.ivory)
                    Column(Modifier.weight(1f)) { Txt(t.name, type.row); Txt(if (t.kind == CastKind.Dlna) "DLNA" else "Chromecast", type.small.copy(color = Ink.mute)) }
                    if (t.id == target?.id && castPlayer != null) Txt(tr("Connected"), type.small.copy(color = Color(0xFF2FBF71)))
                }
                if (wvc != null) Row(Modifier.fillMaxWidth().pressable(16.dp) { wvc() }.padding(horizontal = 6.dp, vertical = 14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    Icon(PlayerIcons.tv, 24.dp, Ink.ivory)
                    Column(Modifier.weight(1f)) { Txt(tr("Cast with Web Video Caster"), type.row); Txt(tr("Opens this stream in Web Video Caster to send to your TV"), type.small.copy(color = Ink.mute), maxLines = 3) }
                }
                if (streams == null && streamError == null) Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) { Busy(); Txt(tr("Finding streams…"), type.small.copy(color = Ink.mute)) }
                if (streamError != null) Txt(streamError ?: "", type.small.copy(color = Color(0xFFFF8A80)))
            }
            if (castError != null || (streams != null && targets.isNotEmpty())) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(10.dp)) {
                    if (streams != null) Row(Modifier.weight(1f).pressable(26.dp) { lookup++ }.height(54.dp).background(Ink.base, RoundedCornerShape(27.dp)).border(1.dp, Ink.line, RoundedCornerShape(27.dp)), Arrangement.Center, Alignment.CenterVertically) { Txt(tr("Refresh streams"), type.label) }
                    Row(Modifier.weight(1f).pressable(26.dp) { wantLocal = true }.height(54.dp).background(Ink.base, RoundedCornerShape(27.dp)).border(1.dp, Ink.line, RoundedCornerShape(27.dp)), Arrangement.Center, Alignment.CenterVertically) { Txt(tr("Play on this phone"), type.label) }
                }
            }
        }
        if (findingTestSub) {
            store.platform.BackHandler(true) { findingTestSub = false }
            Box(Modifier.fillMaxSize().background(Ink.base)) {
                Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp, vertical = 12.dp)) {
                    FindOnline(s.title, episode, store.found(s.title), episode.season == null && episode.number == null, { findingTestSub = false }) { sub ->
                        findingTestSub = false
                        addSubtitle(sub)
                    }
                }
            }
        }
    }
}


/**
 * The line of [cues] on as it plays ([lateMs] later), drawn by [draw]: one translated inside the video, Subtitle 2's. Of its own,
 * as the player's place moves five times a second and read in the player's screen it drew all of that again each time, the
 * video jerking: here it is drawn again only as the line changes.
 */
@Composable
private fun LinesOver(cues: List<Cue>, player: Player, lateMs: Long, draw: @Composable (String) -> Unit) {
    val text by remember(cues, player, lateMs) { derivedStateOf { saidAt(cues, player.positionMs - lateMs) } }
    text?.let { draw(it) }
}

internal fun brief(name: String, max: Int = 48): String {
    val line = name.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return name.trim()
    return if (line.length <= max) line else line.take(max).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it }.trimEnd(' ', '|', '-', '·') + "…"
}
