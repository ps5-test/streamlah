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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The panel opened from the cast board's tiles (Subtitles, Audio, Episodes, Sources): a full-screen sheet over the TV controls
 * so every button on the board does something. Sources lists the stream sources and their links, and choosing one sends it
 * to the same TV; Subtitles picks the track shown on the TV or turns it off.
 */
@Composable
internal fun CastPanelOverlay(
    panel: Panel, cp: CastPlayer, streams: Streams?, links: List<Stream>, chosenLink: Stream?, picked: Boolean,
    sourceOf: (Stream) -> String, s: Screen.Play, episode: Episode,
    onPick: (Stream) -> Unit, onEpisode: (Int) -> Unit, onRefresh: () -> Unit,
    onAddSubtitle: (Subtitle) -> Unit, onLoadSubtitle: () -> Unit, extraSubtitles: List<Subtitle>,
    onClose: () -> Unit,
) {
    val type = LocalType.current
    val store = LocalStore.current
    var findingSubtitle by remember { mutableStateOf(false) }
    // Swallow touches so the board underneath isn't pressed through the sheet.
    Box(Modifier.fillMaxSize().background(Ink.base).pointerInput(Unit) {
        awaitPointerEventScope { while (true) { awaitPointerEvent().changes.forEach { it.consume() } } }
    }) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Box(Modifier.pressable(22.dp) { onClose() }.size(44.dp), Alignment.Center) { Icon(Icons.close, 22.dp, Ink.ivory) }
                Txt(if (panel == Panel.Sources) tr("Which stream?") else panel.label, type.title, Modifier.weight(1f), maxLines = 2)
            }
            Spacer(Modifier.height(12.dp))
            if (panel == Panel.Subtitles && findingSubtitle) {
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    FindOnline(s.title, episode, store.found(s.title), episode.season == null && episode.number == null, { findingSubtitle = false }) { sub ->
                        findingSubtitle = false
                        onAddSubtitle(sub)
                    }
                }
            } else Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                when (panel) {
                    Panel.Sources -> {
                        val faces = remember(links) { links.map { l -> streamLine(l.name, l).face.let { f -> if (f.height <= 0 && l.quality > 0) f.copy(height = l.quality) else f } } }
                        val biggest = remember(links, faces) { links.indices.maxOfOrNull { i -> maxOf(faces[i].bytes, links[i].bytes.toDouble()) } ?: 0.0 }
                        val groups = remember(links) { bySource(links, sourceOf) }
                        val sourceNames = remember(groups, links) { HashMap<String, String>().also { m -> for (g in groups) for (i in g.rows) m[links[i].url] = g.name } }
                        val topH = remember(faces) { faces.filter { it.height > 0 }.maxOfOrNull { it.height } }
                        // 0: any, 1: the best quality there is, 2: the rest; only shown where there is a quality to filter by.
                        var filter by remember(links) { mutableStateOf(0) }
                        val shown = remember(links, faces, filter, topH) { links.indices.filter { i -> when (filter) { 0 -> true; 1 -> faces[i].height == topH; else -> faces[i].height != topH } } }
                        if (chosenLink != null) Column(Modifier.fillMaxWidth().background(Ink.raised, RoundedCornerShape(14.dp)).border(1.dp, Ink.pandan, RoundedCornerShape(14.dp)).padding(12.dp), Arrangement.spacedBy(3.dp)) {
                            Txt(if (picked) tr("Chosen link") else tr("Chosen link · default"), type.small.copy(color = Ink.pandan))
                            Txt(chosenLink.name, type.label, maxLines = 4)
                        }
                        if (topH != null) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                            val chip = RoundedCornerShape(10.dp)
                            for ((k, label) in listOf(0 to tr("Any"), 1 to (heightName(topH) ?: tr("Best")), 2 to tr("Other"))) {
                                val on = filter == k
                                Box(Modifier.pressable(10.dp) { filter = k }.background(if (on) Ink.ivory else Ink.raised, chip).border(1.dp, if (on) Ink.ivory else Ink.line, chip).padding(horizontal = 14.dp, vertical = 8.dp)) {
                                    Txt(label, type.label.copy(fontWeight = FontWeight.Bold, color = if (on) Ink.base else Ink.ivory), maxLines = 1)
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            Txt(counted(shown.size, "stream"), type.small.copy(color = Ink.mute), maxLines = 1)
                        }
                        if (streams == null) Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) { Busy(); Txt(tr("Finding streams…"), type.small.copy(color = Ink.mute)) }
                        else if (links.isEmpty()) Txt(tr("No playable streams were found for this title."), type.small.copy(color = Color(0xFFFF8A80)))
                        for (i in shown) {
                            val link = links[i]
                            CastStreamCard(link, faces[i], sourceNames[link.url], biggest, on = link.url == chosenLink?.url, defaultTag = link.url == chosenLink?.url && !picked) { onPick(link) }
                        }
                        if (streams != null) Row(Modifier.fillMaxWidth().padding(top = 6.dp).pressable(26.dp) { onRefresh() }.height(50.dp).background(Ink.raised, RoundedCornerShape(25.dp)).border(1.dp, Ink.line, RoundedCornerShape(25.dp)), Arrangement.Center, Alignment.CenterVertically) {
                            Txt(tr("Refresh streams"), type.label)
                        }
                    }
                    Panel.Subtitles -> {
                        val tracks = cp.subtitleTracks
                        Txt(tr("Subtitles on the TV"), type.row)
                        if (tracks.isEmpty()) {
                            Txt(
                                if (cp.target.kind == CastKind.Dlna) tr("Choose a downloaded subtitle in your TV's own subtitle menu.")
                                else tr("No subtitles were loaded on the TV for this stream."),
                                type.small.copy(color = Ink.mute),
                            )
                        } else {
                            val off = tracks.none { it.on && it.id !in cp.deadSubtitles }
                            Row(
                                Modifier.fillMaxWidth().pressable(14.dp) { cp.selectSubtitle(null) }
                                    .background(if (off) Ink.raised else Ink.base, RoundedCornerShape(14.dp))
                                    .border(if (off) 1.5.dp else 1.dp, if (off) Ink.pandan else Ink.line, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                            ) {
                                Box(Modifier.size(20.dp).border(2.dp, if (off) Ink.pandan else Ink.mute, RoundedCornerShape(10.dp)), Alignment.Center) {
                                    if (off) Box(Modifier.size(10.dp).background(Ink.pandan, RoundedCornerShape(5.dp)))
                                }
                                Txt(tr("Off"), type.label, Modifier.weight(1f))
                            }
                            for (t in tracks) {
                                val on = t.on && t.id !in cp.deadSubtitles
                                Row(
                                    Modifier.fillMaxWidth().pressable(14.dp) { cp.selectSubtitle(t.id) }
                                        .background(if (on) Ink.raised else Ink.base, RoundedCornerShape(14.dp))
                                        .border(if (on) 1.5.dp else 1.dp, if (on) Ink.pandan else Ink.line, RoundedCornerShape(14.dp))
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                                ) {
                                    Box(Modifier.size(20.dp).border(2.dp, if (on) Ink.pandan else Ink.mute, RoundedCornerShape(10.dp)), Alignment.Center) {
                                        if (on) Box(Modifier.size(10.dp).background(Ink.pandan, RoundedCornerShape(5.dp)))
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Txt(t.label, type.label, maxLines = 1)
                                        if (!t.lang.isNullOrBlank() && t.lang != t.label) Txt(t.lang, type.small.copy(color = Ink.mute), maxLines = 1)
                                    }
                                    if (t.id in cp.deadSubtitles) Txt(tr("Unavailable"), type.small.copy(color = Color(0xFFFF8A80)))
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Txt(tr("Add subtitles"), type.row)
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f).pressable(14.dp) { findingSubtitle = true }.background(Ink.raised, RoundedCornerShape(14.dp)).border(1.dp, Ink.line, RoundedCornerShape(14.dp)).padding(vertical = 12.dp), Alignment.Center) { Txt(tr("Find online"), type.label) }
                            Box(Modifier.weight(1f).pressable(14.dp) { onLoadSubtitle() }.background(Ink.raised, RoundedCornerShape(14.dp)).border(1.dp, Ink.line, RoundedCornerShape(14.dp)).padding(vertical = 12.dp), Alignment.Center) { Txt(tr("Load a file"), type.label) }
                        }
                        val files = (streams?.subtitles.orEmpty() + extraSubtitles).distinctBy { it.url }
                        if (files.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Txt(tr("Subtitle files found"), type.row)
                            for (f in files) Txt(f.lang + (f.note?.let { " · $it" } ?: ""), type.small.copy(color = Ink.mute), maxLines = 2)
                            Txt(tr("Subtitles are chosen from the tracks the TV has loaded."), type.small.copy(color = Ink.mute))
                        }
                    }
                    Panel.Audio -> {
                        val tracks = cp.audioTracks
                        Txt(tr("Audio tracks on the TV"), type.row)
                        if (tracks.isEmpty()) Txt(
                            if (cp.target.kind == CastKind.Dlna) tr("This TV chooses the sound track itself.")
                            else tr("This stream has no separate sound tracks for the TV."),
                            type.small.copy(color = Ink.mute),
                        ) else for (t in tracks) {
                            val on = t.on
                            Row(
                                Modifier.fillMaxWidth().pressable(14.dp) { cp.selectAudio(t.id) }
                                    .background(if (on) Ink.raised else Ink.base, RoundedCornerShape(14.dp))
                                    .border(if (on) 1.5.dp else 1.dp, if (on) Ink.pandan else Ink.line, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                            ) {
                                Box(Modifier.size(20.dp).border(2.dp, if (on) Ink.pandan else Ink.mute, RoundedCornerShape(10.dp)), Alignment.Center) {
                                    if (on) Box(Modifier.size(10.dp).background(Ink.pandan, RoundedCornerShape(5.dp)))
                                }
                                Txt(t.label, type.label, Modifier.weight(1f), maxLines = 2)
                            }
                        }
                    }
                    Panel.Episodes -> {
                        Txt(tr("Episodes"), type.row)
                        for ((i, e) in s.episodes.withIndex()) {
                            val on = i == s.index
                            Row(
                                Modifier.fillMaxWidth().pressable(14.dp) { if (!on) onEpisode(i) }
                                    .background(if (on) Ink.raised else Ink.base, RoundedCornerShape(14.dp))
                                    .border(if (on) 1.5.dp else 1.dp, if (on) Ink.pandan else Ink.line, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                            ) {
                                Box(Modifier.size(20.dp).border(2.dp, if (on) Ink.pandan else Ink.mute, RoundedCornerShape(10.dp)), Alignment.Center) {
                                    if (on) Box(Modifier.size(10.dp).background(Ink.pandan, RoundedCornerShape(5.dp)))
                                }
                                Column(Modifier.weight(1f)) {
                                    Txt(e.full(), type.label, maxLines = 1)
                                    if (on) Txt(tr("Playing now"), type.small.copy(color = Ink.pandan))
                                }
                            }
                        }
                    }
                    else -> {}
                }
            }
            Txt(tr("Playing: {1}", episode.full().ifBlank { s.title.name }), type.small.copy(color = Ink.mute), Modifier.padding(top = 6.dp), maxLines = 1)
        }
    }
}


/**
 * One stream as "Which stream?" shows it: its tidy title, the facts and source it came from (wrapped, never cut), its badges
 * (quality, codec, sound, release) and its size with a bar beside the biggest stream's. Chosen: outlined in lime.
 */
@Composable
internal fun CastStreamCard(link: Stream, face: StreamFace?, sourceName: String?, biggest: Double, on: Boolean, defaultTag: Boolean, onClick: () -> Unit) {
    val type = LocalType.current
    val f = face ?: streamLine(link.name, link).face
    val facts = remember(f, sourceName) {
        val base = factsOf(f)
        if (sourceName != null && !f.given.contains(sourceName, true) && base.none { it.contains(sourceName, true) }) listOf(sourceName) + base else base
    }
    val badges = remember(f, link) { badgesOf(f) }
    val sizeText = f.size
    val bytes = if (f.bytes > 0) f.bytes else link.bytes.toDouble()
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().pressable(12.dp) { onClick() }
            .background(if (on) Ink.raised else Ink.panel, shape)
            .border(if (on) 1.5.dp else 1.dp, if (on) Ink.pandan else Ink.line, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        Arrangement.spacedBy(10.dp), Alignment.Top,
    ) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            Txt(f.head.ifBlank { link.name }, type.label.copy(fontSize = 15.5.sp, fontWeight = FontWeight.Bold, lineHeight = 20.sp), maxLines = 5)
            if (facts.isNotEmpty()) Txt(facts.joinToString("  ·  "), type.small.copy(lineHeight = 16.sp, color = Ink.mute), maxLines = 8)
            StreamBadges(badges, Modifier.padding(top = 2.dp), named = false)
            val extra = listOfNotNull(if (on) tr("Chosen") else if (defaultTag) tr("Default") else null, if (link.torrent) tr("Torrent") else null, link.type.takeIf { it.isNotBlank() && it.uppercase() !in setOf("VIDEO", "HLS", "M3U8", "DASH") })
            if (extra.isNotEmpty()) Txt(extra.joinToString("  ·  "), type.small.copy(color = if (on) Ink.pandan else Ink.mute), maxLines = 2)
            LinkCheckBadge(link, Modifier.padding(top = 4.dp))
        }
        if (sizeText != null) Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Txt(sizeText, type.label.copy(fontSize = 15.sp, fontWeight = FontWeight.Bold), maxLines = 1)
            Box(Modifier.width(62.dp).height(4.dp).drawBehind {
                val r = CornerRadius(2.dp.toPx())
                drawRoundRect(Ink.ivory.copy(alpha = .12f), cornerRadius = r)
                if (biggest > 0) drawRoundRect(Ink.pandan, size = Size(size.width * (bytes / biggest).toFloat().coerceIn(.08f, 1f), size.height), cornerRadius = r)
            })
        }
    }
}
