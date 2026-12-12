package github.johron.grieg

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage

internal val LocalArtwork = compositionLocalOf<Map<String, Artwork>> { emptyMap() }

// HTTP artwork must go through the repository's Wi-Fi-bound downloader, never Coil.
internal fun localArtworkUri(uri: String?): String? =
    uri?.takeIf { it.startsWith("file://") || it.startsWith("content://") }

@Composable
internal fun ArtworkTile(coverArt: String, label: String, size: Int = 46) {
    val uri = localArtworkUri(LocalArtwork.current[coverArt]?.localUri)
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(6.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        Text(label.take(1).uppercase().ifBlank { "♪" }, fontSize = (size / 3).sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Decode and downsample off the UI thread; Coil bounds its in-memory cache.
        if (uri != null) AsyncImage(model = uri, contentDescription = null,
            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
    }
}

@Composable
internal fun TrackTile(song: Song, size: Int = 46) = ArtworkTile(song.coverArt, song.album, size)

internal fun playlistArt(playlist: Playlist, songs: List<Song>): String =
    playlist.coverArt.ifBlank {
        val byId = songs.associateBy { it.id }
        playlist.songIds.firstNotNullOfOrNull { byId[it]?.coverArt?.takeIf(String::isNotBlank) }.orEmpty()
    }
