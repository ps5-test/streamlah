package com.moviesstreaming

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
 * screen, so a link can be checked before it is sent to a TV or a kept download after it arrives. Its player stays quiet
 * until the speaker is pressed.
 */
@Composable
fun SmallVideoTest(
    stream: Stream,
    subtitles: List<Subtitle> = emptyList(),
    modifier: Modifier = Modifier,
    width: Dp = 148.dp,
) {
    val store = LocalStore.current
    val type = LocalType.current
    val player = store.platform.rememberPreview() ?: return
    var sound by remember { mutableStateOf(false) }
    DisposableEffect(player) { onDispose { runCatching { player.release() } } }
    LaunchedEffect(player, stream.url, stream.headers, stream.type) {
        runCatching {
            player.mute(!sound)
            player.open(stream, subtitles, 0, store.prefs.software, 0)
        }
    }
    LaunchedEffect(player, sound) { runCatching { player.mute(!sound) } }
    val shape = RoundedCornerShape(14.dp)
    Column(modifier.width(width), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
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
                                runCatching { player.open(stream, subtitles, 0, store.prefs.software, 0) }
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
            VideoKey(if (player.playing) Icons.pause else Icons.play, if (player.playing) tr("Pause") else tr("Play")) { runCatching { player.toggle() } }
            VideoKey(if (sound) PlayerIcons.sound else PlayerIcons.mute, if (sound) tr("Mute") else tr("Unmute")) { sound = !sound }
            Txt(clock(player.positionMs), type.small.copy(fontSize = 10.sp, color = Ink.mute), Modifier.weight(1f), maxLines = 1)
        }
    }
}

@Composable
private fun VideoKey(icon: ImageVector, said: String, onClick: () -> Unit) {
    Box(
        Modifier.pressable(15.dp, onClick = onClick).size(30.dp).background(Ink.raised, RoundedCornerShape(15.dp)).border(1.dp, Ink.line, RoundedCornerShape(15.dp)),
        Alignment.Center,
    ) { Icon(icon, 15.dp, Ink.ivory) }
}
