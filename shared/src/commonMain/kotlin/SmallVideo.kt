package com.moviesstreaming

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * A small tester for one stream: it plays in a wide landscape box beside the page, never full screen and never turning the
 * screen, so a link can be checked before it is sent to a TV or a kept download after it arrives. Subtitles and sound tracks
 * can be tried here before casting. Its player stays quiet until the speaker is pressed.
 */
@Composable
fun SmallVideoTest(
    stream: Stream,
    subtitles: List<Subtitle> = emptyList(),
    modifier: Modifier = Modifier,
    width: Dp? = 148.dp,
    onFindOnline: (() -> Unit)? = null,
    onLoadSubtitle: (() -> Unit)? = null,
    onAudioPicked: ((Track, Int) -> Unit)? = null,
) {
    val store = LocalStore.current
    val type = LocalType.current
    val player = store.platform.rememberPreview() ?: return
    var sound by remember { mutableStateOf(false) }
    // 5× speed for skimming a long stream; the ±5 second keys jump while playing at any speed.
    var fast by remember { mutableStateOf(false) }
    // Which panel is open under the picture: subtitles, sound, or none.
    var open by remember { mutableStateOf<String?>(null) }
    val allSubs = remember(subtitles) { subtitles.filter { it.url.isNotBlank() }.distinctBy { it.url } }
    // The subtitle files this preview was opened with; a newly added one reopens it where it is and is put on.
    var openedSubs by remember(stream.url) { mutableStateOf(allSubs) }
    var wantSubLang by remember(stream.url) { mutableStateOf<String?>(null) }
    // The soundtrack chosen here, kept through a reopen (after adding a subtitle) and told for the TV cast.
    var wantAudio by remember(stream.url) { mutableStateOf<Track?>(null) }
    DisposableEffect(player) { onDispose { runCatching { player.release() } } }
    LaunchedEffect(player, stream.url, stream.headers, stream.type) {
        openedSubs = allSubs
        runCatching {
            player.mute(!sound)
            player.open(stream, allSubs, 0, store.prefs.software, 0)
        }
    }
    // A subtitle found online or loaded as a file while testing: open it again at the same place with it, then put it on.
    LaunchedEffect(allSubs) {
        if (allSubs == openedSubs) return@LaunchedEffect
        val added = allSubs.firstOrNull { s -> openedSubs.none { it.url == s.url } }
        openedSubs = allSubs
        wantSubLang = added?.lang
        val at = player.positionMs
        runCatching {
            player.mute(!sound)
            player.open(stream, allSubs, at, store.prefs.software, 0)
        }
    }
    LaunchedEffect(wantAudio, player.audioTracks) {
        val a = wantAudio ?: return@LaunchedEffect
        if (player.audioTracks.none { it.on }) {
            val t = player.audioTracks.firstOrNull { it.label == a.label } ?: player.audioTracks.firstOrNull { it.lang != null && it.lang == a.lang }
            if (t != null) player.selectAudio(t.id)
        }
    }
    // A subtitle just added or picked for this stream: put it on as soon as the player lists it, by the same choice the full player uses.
    LaunchedEffect(wantSubLang, player.subtitleTracks) {
        val lang = wantSubLang ?: return@LaunchedEffect
        val tracks = player.subtitleTracks.filter { it.id !in player.deadSubtitles }
        if (tracks.isEmpty()) return@LaunchedEffect
        val (chosen, _) = chooseSubtitle(tracks, lang, store.prefs.subtitleLang.ifBlank { "English" })
        val t = chosen ?: tracks.firstOrNull { it.label.equals(lang, true) || it.label.startsWith(lang, true) || it.lang.equals(lang, true) }
            ?: tracks.firstOrNull { !it.cc && !it.maybe } ?: tracks.firstOrNull()
        if (t != null) { runCatching { player.selectSubtitle(t.id) }; wantSubLang = null }
    }
    // Subtitles load on their own in the test player too: whenever tracks arrive and none is on, pick the wanted language (else the first).
    LaunchedEffect(player) {
        snapshotFlow { player.subtitleTracks to player.deadSubtitles }.collect { (tracks, dead) ->
            if (tracks.isEmpty() || wantSubLang != null) return@collect
            if (tracks.any { it.on && it.id !in dead }) return@collect
            val available = tracks.filter { it.id !in dead }
            if (available.isEmpty()) return@collect
            val wanted = store.prefs.subtitleLang.ifBlank { "English" }
            val (chosen, _) = chooseSubtitle(available, wanted, wanted)
            val t = chosen ?: available.firstOrNull { !it.cc && !it.maybe } ?: available.firstOrNull { !it.cc } ?: available.firstOrNull()
            if (t != null) runCatching { player.selectSubtitle(t.id) }
        }
    }
    LaunchedEffect(player, sound) { runCatching { player.mute(!sound) } }
    LaunchedEffect(player, fast) { runCatching { player.changeSpeed(if (fast) 5f else 1f) } }
    val shape = RoundedCornerShape(14.dp)
    Column(modifier.then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(shape).background(Color.Black).border(1.dp, Ink.line, shape)
                .pressable(12.dp) { runCatching { player.toggle() } },
        ) {
            key(player) { store.platform.Video(player, Modifier.fillMaxSize()) }
            val fail = player.failure
            when {
                fail != null -> Box(Modifier.matchParentSize().background(Color(0xCC000000)).padding(8.dp), Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Txt(tr("This stream won't play here"), type.small.copy(color = Color(0xFFFF8A80), fontSize = 11.sp), maxLines = 4)
                        Box(
                            Modifier.pressable(12.dp) {
                                runCatching { player.open(stream, allSubs, 0, store.prefs.software, 0) }
                            }.background(Ink.raised, RoundedCornerShape(10.dp)).border(1.dp, Ink.line, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 6.dp),
                        ) { Txt(tr("Try again"), type.small.copy(fontWeight = FontWeight.Bold, fontSize = 11.sp), maxLines = 1) }
                    }
                }
                player.buffering -> Box(Modifier.matchParentSize(), Alignment.Center) { Busy(width = 40.dp, blob = 20.dp) }
                !player.playing -> Box(Modifier.matchParentSize().background(Color(0x55000000)), Alignment.Center) {
                    Box(Modifier.size(44.dp).background(Color(0xCC000000), RoundedCornerShape(22.dp)), Alignment.Center) { Icon(Icons.play, 20.dp, Color.White) }
                }
            }
            Box(Modifier.align(Alignment.TopStart).padding(6.dp).background(Color(0xB3000000), RoundedCornerShape(8.dp)).padding(horizontal = 6.dp, vertical = 3.dp)) {
                Txt(tr("Test"), type.small.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold, color = Color.White), maxLines = 1)
            }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            TextKey("−5s", tr("Back 5 seconds")) { runCatching { player.seekTo((player.positionMs - 5_000).coerceAtLeast(0)) } }
            VideoKey(if (player.playing) Icons.pause else Icons.play, if (player.playing) tr("Pause") else tr("Play")) { runCatching { player.toggle() } }
            TextKey("+5s", tr("Forward 5 seconds")) { runCatching { player.seekTo(player.positionMs + 5_000) } }
            TextKey("5×", tr("5× speed"), on = fast) { fast = !fast }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            VideoKey(if (sound) PlayerIcons.sound else PlayerIcons.mute, if (sound) tr("Mute") else tr("Unmute")) { sound = !sound }
            VideoKey(PlayerIcons.captions, tr("Subtitles"), on = open == "subs") { open = if (open == "subs") null else "subs" }
            VideoKey(PlayerIcons.audio, tr("Audio track"), on = open == "audio") { open = if (open == "audio") null else "audio" }
            Txt(if (fast) clock(player.positionMs) + "  ·  5×" else clock(player.positionMs), type.small.copy(fontSize = 10.sp, color = Ink.mute), Modifier.weight(1f), maxLines = 1)
        }
        val panel = open
        if (panel != null) Column(
            Modifier.fillMaxWidth().background(Ink.raised, RoundedCornerShape(14.dp)).border(1.dp, Ink.line, RoundedCornerShape(14.dp)).padding(10.dp).heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (panel == "subs") {
                val tracks = player.subtitleTracks
                val off = tracks.none { it.on && it.id !in player.deadSubtitles }
                TrackRow(tr("Off"), on = off) { player.selectSubtitle(null) }
                for (t in tracks) {
                    val on = t.on && t.id !in player.deadSubtitles
                    TrackRow(t.label + if (t.id in player.deadSubtitles) " · " + tr("Didn't load") else "", on = on) { player.selectSubtitle(t.id) }
                }
                if (tracks.isEmpty()) Txt(tr("This video has no subtitles. Find some online, or load a file."), type.small.copy(color = Ink.mute))
                if (onFindOnline != null || onLoadSubtitle != null) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    if (onFindOnline != null) Box(Modifier.weight(1f).pressable(12.dp) { onFindOnline() }.background(Ink.base, RoundedCornerShape(12.dp)).border(1.dp, Ink.line, RoundedCornerShape(12.dp)).padding(vertical = 9.dp), Alignment.Center) { Txt(tr("Find online"), type.label, maxLines = 1) }
                    if (onLoadSubtitle != null) Box(Modifier.weight(1f).pressable(12.dp) { onLoadSubtitle() }.background(Ink.base, RoundedCornerShape(12.dp)).border(1.dp, Ink.line, RoundedCornerShape(12.dp)).padding(vertical = 9.dp), Alignment.Center) { Txt(tr("Load a file"), type.label, maxLines = 1) }
                }
            } else {
                val tracks = player.audioTracks
                if (tracks.isEmpty()) Txt(tr("This stream has no separate sound tracks."), type.small.copy(color = Ink.mute))
                else {
                    Txt(tr("Audio tracks"), type.small.copy(color = Ink.mute))
                    for ((i, t) in tracks.withIndex()) TrackRow(t.label, on = t.on) { player.selectAudio(t.id); wantAudio = t; onAudioPicked?.invoke(t, i) }
                }
            }
        }
    }
}

@Composable
private fun TrackRow(label: String, on: Boolean, onClick: () -> Unit) {
    val type = LocalType.current
    Row(
        Modifier.fillMaxWidth().pressable(12.dp, onClick = onClick)
            .background(if (on) Ink.base else Color.Transparent, RoundedCornerShape(10.dp))
            .border(if (on) 1.5.dp else 1.dp, if (on) Ink.pandan else Ink.line, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.size(18.dp).border(2.dp, if (on) Ink.pandan else Ink.mute, RoundedCornerShape(9.dp)), Alignment.Center) {
            if (on) Box(Modifier.size(9.dp).background(Ink.pandan, RoundedCornerShape(5.dp)))
        }
        Txt(label, type.small, Modifier.weight(1f), maxLines = 2)
    }
}

@Composable
private fun VideoKey(icon: ImageVector, said: String, on: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.pressable(15.dp, onClick = onClick).size(30.dp).background(if (on) Ink.pandan else Ink.raised, RoundedCornerShape(15.dp)).border(1.dp, if (on) Ink.pandan else Ink.line, RoundedCornerShape(15.dp)),
        Alignment.Center,
    ) { Icon(icon, 15.dp, if (on) Ink.on else Ink.ivory) }
}

/** A short word on a round key (the ±5 second jumps and the 5× speed switch), as small as the icon keys. */
@Composable
private fun TextKey(label: String, said: String, on: Boolean = false, onClick: () -> Unit) {
    val type = LocalType.current
    Box(
        Modifier.pressable(15.dp, onClick = onClick).height(30.dp).widthIn(min = 34.dp).background(if (on) Ink.pandan else Ink.raised, RoundedCornerShape(15.dp)).border(1.dp, if (on) Ink.pandan else Ink.line, RoundedCornerShape(15.dp)).padding(horizontal = 6.dp),
        Alignment.Center,
    ) { Txt(label, type.small.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold, color = if (on) Ink.on else Ink.ivory), maxLines = 1) }
}
