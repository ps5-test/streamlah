package com.moviesstreaming

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** One stream's check state, kept by URL so every card showing it says the same. */
@Immutable data class LinkCheckState(val checking: Boolean = false, val probe: LinkProbe? = null)

/** On-demand stream checks: only when tapped, one at a time per link, kept for the session. */
object LinkChecks {
    val states = mutableStateMapOf<String, LinkCheckState>()

    fun check(store: Store, stream: Stream, tell: Boolean = false) {
        val key = stream.url
        if (states[key]?.checking == true) return
        if (tell) store.notice = tr("Checking link…")
        states[key] = LinkCheckState(checking = true, probe = states[key]?.probe)
        store.scope.launch {
            val p = try {
                store.platform.probeLink(stream)
            } catch (e: CancellationException) {
                states.remove(key); throw e
            } catch (t: Throwable) {
                LinkProbe(false, error = t.message ?: tr("Check failed"))
            }
            states[key] = LinkCheckState(checking = false, probe = p)
            if (tell) store.notice = said(p)
        }
    }

    /** A line for a notice or a held-stream action: working and its audio languages, or why it failed. */
    fun said(p: LinkProbe): String = when {
        !p.working -> tr("Not working: {1}", p.error ?: tr("No answer"))
        p.hasEnglish -> tr("Works · English audio") + if (p.audio.size > 1) " (" + p.audio.joinToString(", ") + ")" else ""
        p.audio.isNotEmpty() -> tr("Works · No English audio") + " (" + p.audio.joinToString(", ") + ")"
        else -> tr("Works · Audio language not listed")
    }
}

/** A "Check link" button with its result: whether it opens, and whether it has English audio. */
@Composable
fun LinkCheckBadge(stream: Stream, modifier: Modifier = Modifier) {
    if (stream.torrent || !stream.url.startsWith("http", true)) return
    val store = LocalStore.current
    val type = LocalType.current
    val state = LinkChecks.states[stream.url]
    val shape = RoundedCornerShape(10.dp)
    Column(modifier.fillMaxWidth(), Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            val checking = state?.checking == true
            Row(
                Modifier.pressable(12.dp) { LinkChecks.check(store, stream) }
                    .background(Ink.raised, shape).border(1.dp, Ink.line, shape).padding(horizontal = 10.dp, vertical = 6.dp),
                Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
            ) {
                if (checking) Busy(width = 12.dp, blob = 8.dp) else Icon(Icons.search, 13.dp, Ink.pandan)
                Txt(if (checking) tr("Checking…") else if (state?.probe != null) tr("Check again") else tr("Check link"), type.small.copy(fontSize = 11.sp, fontWeight = FontWeight.Bold), maxLines = 1)
            }
            val p = state?.probe
            if (p != null && !checking) {
                val ok = p.working
                Txt(
                    LinkChecks.said(p),
                    type.small.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = if (ok) (if (p.hasEnglish) Color(0xFF2FBF71) else Hue.amber) else Color(0xFFFF8A80)),
                    Modifier.weight(1f), maxLines = 3,
                )
            }
        }
    }
}
