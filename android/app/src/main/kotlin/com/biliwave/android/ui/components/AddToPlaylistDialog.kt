package com.biliwave.android.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.biliwave.android.core.PlaylistItem
import com.biliwave.android.ui.theme.BiliWaveRadius
import com.biliwave.android.ui.theme.BiliWaveTheme

internal fun isTrackAlreadyInPlaylist(
    playlist: PlaylistItem,
    existingTrackId: String?,
): Boolean = existingTrackId != null && existingTrackId in playlist.trackIds

/**
 * Shared "add to playlist" dialog used by Discover, Library, Playlists and the fullscreen player.
 */
@Composable
fun AddToPlaylistDialog(
    trackTitle: String,
    playlists: List<PlaylistItem>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (PlaylistItem) -> Unit,
    onCreateAndAdd: (String) -> Unit,
    existingTrackId: String? = null,
) {
    val palette = BiliWaveTheme.colors
    var newPlaylistName by rememberSaveable { mutableStateOf("") }
    BiliWaveDialog(
        onDismissRequest = onDismiss,
        title = { Text("加入歌单") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = trackTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(8.dp))
                if (playlists.isEmpty()) {
                    Text(
                        text = "暂无歌单，可在下方新建一个。",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        items(playlists, key = { it.id }) { playlist ->
                            val alreadyInPlaylist = isTrackAlreadyInPlaylist(playlist, existingTrackId)
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(BiliWaveRadius.Sm),
                                color = if (alreadyInPlaylist) palette.surfaceSubtle else Color.Transparent,
                                enabled = !alreadyInPlaylist,
                                onClick = { onSelectPlaylist(playlist) },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                        contentDescription = null,
                                        tint = if (alreadyInPlaylist) palette.accentSuccess else palette.accentInfo,
                                        modifier = Modifier.size(20.dp),
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = playlist.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = palette.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${playlist.trackIds.size} 首",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = palette.textSecondary,
                                        )
                                    }
                                    if (alreadyInPlaylist) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Surface(
                                            shape = RoundedCornerShape(BiliWaveRadius.Full),
                                            color = palette.successSoftContainer,
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = palette.onSuccessSoft,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                                Text(
                                                    text = "已在歌单",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = palette.onSuccessSoft,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    label = { Text("新建歌单名称") },
                    singleLine = true,
                    shape = RoundedCornerShape(BiliWaveRadius.Sm),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val clean = newPlaylistName.trim()
                    if (clean.isNotEmpty()) {
                        onCreateAndAdd(clean)
                        newPlaylistName = ""
                    }
                },
                enabled = newPlaylistName.isNotBlank(),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("新建并加入")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}
