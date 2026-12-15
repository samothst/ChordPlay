package com.music.bitchord.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics

/**
 * Shortcuts shown under the title of the portrait player. The host (the app module) owns the
 * behaviour: it knows the library, the artist pages and how to start an album.
 *
 * [busy] is true while a "next" action is loading, so the buttons can dim and ignore taps.
 */
class PlayerArtistNav(
    val busy: Boolean,
    val onOpenArtistPage: () -> Unit,
    /** Null when the track is not on an album: the button is then left out. */
    val onOpenAlbumPage: (() -> Unit)?,
    val onOpenInLibrary: () -> Unit,
    val onNextAlbum: () -> Unit,
    val onNextArtist: () -> Unit,
)

/**
 * Icon-only glass buttons: artist page, album page, show in library, then play next album and
 * next artist (the two with a skip arrow).
 */
@Composable
internal fun PlayerArtistNavRow(
    nav: PlayerArtistNav,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberHaptics()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 6.dp)
            .alpha(if (nav.busy) 0.5f else 1f),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        NavPill(description = "Open artist page", enabled = !nav.busy, onClick = {
            haptics.play(Haptic.Tap)
            nav.onOpenArtistPage()
        }) {
            NavIcon(Icons.Rounded.Person)
        }
        nav.onOpenAlbumPage?.let { openAlbum ->
            NavPill(description = "Open album page", enabled = !nav.busy, onClick = {
                haptics.play(Haptic.Tap)
                openAlbum()
            }) {
                NavIcon(Icons.Rounded.Album)
            }
        }
        NavPill(description = "Show artist in library", enabled = !nav.busy, onClick = {
            haptics.play(Haptic.Tap)
            nav.onOpenInLibrary()
        }) {
            NavIcon(Icons.Rounded.LibraryMusic)
        }
        NavPill(description = "Play next album", enabled = !nav.busy, onClick = {
            haptics.play(Haptic.Tap)
            nav.onNextAlbum()
        }) {
            NavIcon(Icons.Rounded.Album)
            NavIcon(Icons.Rounded.SkipNext, small = true)
        }
        NavPill(description = "Play next artist", enabled = !nav.busy, onClick = {
            haptics.play(Haptic.Tap)
            nav.onNextArtist()
        }) {
            NavIcon(Icons.Rounded.Person)
            NavIcon(Icons.Rounded.SkipNext, small = true)
        }
    }
}

@Composable
private fun NavIcon(icon: ImageVector, small: Boolean = false) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = Color.White.copy(alpha = if (small) 0.75f else 0.95f),
        modifier = Modifier.size(if (small) 15.dp else 20.dp),
    )
}

@Composable
private fun NavPill(
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    // Liquid Glass when it is switched on, else a soft frosted pill (same as the library index).
    val glass = PlayerPlatform.host.playerControlGlassModifier(
        shape = CircleShape,
        accentColor = null,
        showBorder = true,
    )
    val surface = glass ?: remember {
        Modifier
            .clip(CircleShape)
            .background(
                Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.08f)),
                ),
                CircleShape,
            )
            .border(0.75.dp, Color.White.copy(alpha = 0.25f), CircleShape)
    }
    Box(
        modifier = Modifier
            .width(52.dp)
            .height(38.dp)
            .then(surface)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(1.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            content()
        }
    }
}
