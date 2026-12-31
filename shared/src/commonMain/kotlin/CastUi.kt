package com.moviesstreaming

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * The board shown on the phone while the video plays on a TV: big, TV-first buttons that never time out.
 * Play/pause and skips in the middle; subtitles, sound, episodes and sources below; the TV's own volume; stop casting.
 */
@Composable
internal fun BoxScope.CastControls(
    title: String, subtitle: String?, targetName: String, r: CastPlayer, at: () -> Long,
    hasPrevious: Boolean, hasNext: Boolean, episodes: Boolean,
    onCastList: () -> Unit, onBack: () -> Unit, onStop: () -> Unit,
    onSeek: (Long) -> Unit, onStep: (Long) -> Unit, onToggle: () -> Unit, onTurn: (Int) -> Unit,
    onPanel: (Panel) -> Unit, timeline: @Composable () -> Unit,
) {
    val type = LocalType.current
    val store = LocalStore.current
    // Ticks the clock and lets the board follow the TV's own position while the cast player reports it.
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { delay(500); tick++ } }
    val playing = r.playing || r.going && !r.ended
    val now = remember(tick) { at() }
    @Composable fun Round(icon: ImageVector, label: String, size: Dp, primary: Boolean = false, onClick: () -> Unit) {
        Box(
            Modifier.pressable((size.value / 2 * 0.9f).dp, inside = CircleShape, onClick = onClick).semantics { contentDescription = label }.size(size)
                .then(if (primary) Modifier.background(Color.White, CircleShape) else Modifier.background(Color(0xD91A1D24), CircleShape).border(1.dp, Color(0x40FFFFFF), CircleShape)),
            Alignment.Center,
        ) { Icon(icon, size * .48f, if (primary) Color.Black else Color.White) }
    }
    @Composable fun Tile(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
        Row(
            modifier.pressable(18.dp, onClick = onClick).semantics { contentDescription = label }.height(66.dp).background(Color(0xCC1A1D24), RoundedCornerShape(18.dp)).border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(18.dp)).padding(horizontal = 6.dp),
            Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
        ) {
            Icon(icon, 26.dp, Color.White)
            Txt(label, type.small.copy(color = Color(0xEEFFFFFF), fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, fontSize = 12.5.sp), maxLines = 2)
        }
    }
    Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color(0xCC000000), Color(0x33000000), Color(0xDD000000))))) {
        Column(Modifier.matchParentSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 10.dp, vertical = 8.dp)) {
            // Top: back, the movie and episode, and the TV it plays on.
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Round(PlayerIcons.back, tr("Back"), 56.dp, onClick = onBack)
                Column(Modifier.weight(1f)) {
                    Txt(title, type.row.copy(color = Color.White), maxLines = 1)
                    if (!subtitle.isNullOrBlank()) Txt(subtitle, type.small.copy(color = Color(0xCCFFFFFF)), maxLines = 1)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().pressable(28.dp, onClick = onCastList).semantics { contentDescription = tr("Change TV") }.height(56.dp)
                    .background(Color(0xD91A1D24), RoundedCornerShape(28.dp)).border(1.dp, Color(0x40FFFFFF), RoundedCornerShape(28.dp)).padding(horizontal = 18.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                Icon(PlayerIcons.tv, 26.dp, Color.White)
                Column(Modifier.weight(1f)) {
                    Txt(
                        if (r.showing || r.playing) (if (targetName.isNotBlank()) tr("Playing on {1}", targetName) else tr("Playing on your TV")) else (if (targetName.isNotBlank()) tr("Casting to {1}", targetName) else tr("Casting to your TV…")),
                        type.label.copy(color = Color.White), maxLines = 1,
                    )
                    Txt(tr("Tap to change TV or app"), type.small.copy(color = Color(0xB3FFFFFF)), maxLines = 1)
                }
                if (r.buffering) Busy(width = 32.dp, blob = 18.dp, on = Color.White)
            }
            Spacer(Modifier.weight(1f))
            // The TV remote: big transport buttons, play/pause in the middle.
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                Round(PlayerIcons.replay30, tr("Back 30 seconds"), 54.dp) { onStep(-30_000L) }
                Round(PlayerIcons.replay10, tr("Back 10 seconds"), 54.dp) { onStep(-10_000L) }
                Round(if (playing) PlayerIcons.pause else PlayerIcons.play, if (playing) tr("Pause") else tr("Play"), 82.dp, primary = true, onClick = onToggle)
                Round(PlayerIcons.ahead10, tr("Forward 10 seconds"), 54.dp) { onStep(10_000L) }
                Round(PlayerIcons.ahead30, tr("Forward 30 seconds"), 54.dp) { onStep(30_000L) }
            }
            Spacer(Modifier.weight(1f))
            // Bottom: the line of time, which can be dragged to seek on the TV.
            Column(Modifier.fillMaxWidth().background(Color(0x99101216), RoundedCornerShape(20.dp)).padding(horizontal = 8.dp, vertical = 4.dp)) {
                timeline()
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Txt(clock(now), type.label.copy(color = Color.White))
                    Txt(if (r.durationMs > 0) clock(r.durationMs) else "--:--", type.label.copy(color = Color(0xCCFFFFFF)))
                }
            }
            Spacer(Modifier.height(8.dp))
            // What is shown on the TV: subtitles, sound, episodes, sources. Large tiles, easy to hit without looking closely.
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Tile(PlayerIcons.captions, tr("Subtitles"), Modifier.weight(1f)) { onPanel(Panel.Subtitles) }
                Tile(PlayerIcons.audio, tr("Audio track"), Modifier.weight(1f)) { onPanel(Panel.Audio) }
                if (episodes) Tile(PlayerIcons.episodes, tr("Episodes"), Modifier.weight(1f)) { onPanel(Panel.Episodes) }
                Tile(PlayerIcons.streams, tr("Sources"), Modifier.weight(1f)) { onPanel(Panel.Sources) }
            }
            Spacer(Modifier.height(8.dp))
            // The TV's own volume, set from here.
            Row(Modifier.fillMaxWidth().background(Color(0xCC1A1D24), RoundedCornerShape(22.dp)).border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(22.dp)).padding(horizontal = 6.dp, vertical = 6.dp),
                Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Round(if (r.muted) PlayerIcons.mute else PlayerIcons.sound, if (r.muted) tr("Unmute") else tr("Mute"), 52.dp) { r.setMuted(!r.muted) }
                Round(Icons.less, tr("Quieter"), 52.dp) { r.setVolume(((r.volume * 100).roundToInt() - 1).coerceIn(0, 100) / 100f) }
                Column(Modifier.weight(1f)) {
                    val frac = if (r.muted) 0f else r.volume.coerceIn(0f, 1f)
                    Box(Modifier.fillMaxWidth().height(10.dp).background(Color(0x4DFFFFFF), RoundedCornerShape(5.dp))) {
                        Box(Modifier.fillMaxWidth(frac).height(10.dp).background(Color.White, RoundedCornerShape(5.dp)))
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 5.dp), Arrangement.SpaceBetween) {
                        Txt(tr("TV volume"), type.small.copy(color = Color(0xCCFFFFFF)))
                        Txt(if (r.muted) tr("Muted") else "${(r.volume * 100).roundToInt()}%", type.small.copy(color = Color.White))
                    }
                }
                Round(Icons.plus, tr("Louder"), 52.dp) { r.setVolume(((r.volume * 100).roundToInt() + 1).coerceIn(0, 100) / 100f) }
            }
            if (hasPrevious || hasNext) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    if (hasPrevious) Row(Modifier.weight(1f).pressable(26.dp) { onTurn(-1) }.height(54.dp).background(Color(0xCC1A1D24), RoundedCornerShape(27.dp)).border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(27.dp)), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                        Icon(PlayerIcons.previous, 22.dp, Color.White); Txt(tr("Previous"), type.label.copy(color = Color.White))
                    }
                    if (hasNext) Row(Modifier.weight(1f).pressable(26.dp) { onTurn(1) }.height(54.dp).background(Color(0xCC1A1D24), RoundedCornerShape(27.dp)).border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(27.dp)), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                        Txt(tr("Next episode"), type.label.copy(color = Color.White)); Icon(PlayerIcons.next, 22.dp, Color.White)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().pressable(28.dp, onClick = onStop).semantics { contentDescription = tr("Stop casting") }.height(56.dp)
                    .background(Color(0xFFFF5A5F), RoundedCornerShape(28.dp)).padding(horizontal = 18.dp),
                Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
            ) {
                Icon(PlayerIcons.tv, 24.dp, Color.Black)
                Txt(tr("Stop casting and play here"), type.row.copy(color = Color.Black, textAlign = TextAlign.Center), maxLines = 1)
            }
        }
    }
}
