package com.moviesstreaming

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset

/**
 * Cast-focused build: there is no small/background video player and no rotating player. The player page itself is the
 * cast screen. [MiniMoves] is kept only so old call sites compile.
 */
class MiniMoves(val drag: (Offset) -> Unit, val letGo: () -> Unit, val shaped: (Float) -> Unit = {})

/** Draws the cast/player page over the app when it is on top of the navigation stack. */
@Composable
fun PlayerLayer(nav: Nav, wide: Boolean) {
    val s = nav.stack.lastOrNull() as? Screen.Play ?: return
    Box(Modifier.fillMaxSize()) { PlayerScreen(s, nav) }
}
