package com.mobulum.jellite.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import coil3.compose.AsyncImage
import com.mobulum.jellite.AppContainer
import com.mobulum.jellite.R
import com.mobulum.jellite.data.db.ServerProfileEntity
import com.mobulum.jellite.playback.BrowseTreeMapper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NowPlayingSheet(
    container: AppContainer,
    activeServer: ServerProfileEntity?,
    controller: MediaController,
    currentItem: MediaItem,
    isPlaying: Boolean,
    playbackVersion: Long,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var shuffleEnabled by remember(playbackVersion) { mutableStateOf(controller.shuffleModeEnabled) }
    var repeatMode by remember(playbackVersion) { mutableIntStateOf(controller.repeatMode) }

    LaunchedEffect(currentItem.mediaId) {
        try {
            sheetState.expand()
        } catch (_: Exception) {
            Unit
        }
    }

    val codec = remember(currentItem.mediaId) {
        BrowseTreeMapper.formatCodecBadge(
            currentItem.mediaMetadata.extras?.getString(BrowseTreeMapper.EXTRA_CONTAINER),
        )
    }
    val parsed = remember(currentItem.mediaId) { BrowseTreeMapper.parseTrackMediaId(currentItem.mediaId) }
    val isCached by produceState(initialValue = false, parsed) {
        value = parsed?.let {
            withContext(Dispatchers.IO) {
                container.audioCacheManager.isCached(container.audioCacheManager.cacheKeyFor(it.first, it.second))
            }
        } ?: false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AsyncImage(
                model = currentItem.mediaMetadata.artworkUri,
                imageLoader = container.imageLoader,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth(0.65f)
                    .heightIn(max = 260.dp)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(16.dp)),
            )

            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = currentItem.mediaMetadata.title?.toString().orEmpty(),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(
                    currentItem.mediaMetadata.artist?.toString()?.takeIf { it.isNotBlank() },
                    currentItem.mediaMetadata.albumTitle?.toString()?.takeIf { it.isNotBlank() },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            FlowRow(
                modifier = Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            ) {
                if (codec != null) {
                    AssistChip(onClick = {}, label = { Text(codec, maxLines = 1) })
                }
                if (isCached) {
                    AssistChip(
                        onClick = {},
                        leadingIcon = { Icon(Icons.Default.CloudDone, contentDescription = null) },
                        label = { Text("Cached", maxLines = 1) },
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            PlaybackSeekBar(
                controller = controller,
                mediaId = currentItem.mediaId,
                isPlaying = isPlaying,
                playbackVersion = playbackVersion,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        val next = !shuffleEnabled
                        controller.shuffleModeEnabled = next
                        shuffleEnabled = next
                    },
                ) {
                    Icon(
                        Icons.Default.Shuffle,
                        contentDescription = null,
                        tint = if (shuffleEnabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                IconButton(onClick = { controller.seekToPreviousMediaItem() }) {
                    Icon(Icons.Default.SkipPrevious, contentDescription = null)
                }
                FilledIconButton(
                    onClick = { if (controller.isPlaying) controller.pause() else controller.play() },
                ) {
                    Icon(
                        if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = null,
                    )
                }
                IconButton(onClick = { controller.seekToNextMediaItem() }) {
                    Icon(Icons.Default.SkipNext, contentDescription = null)
                }
                IconButton(
                    onClick = {
                        val next = when (repeatMode) {
                            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                            Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF
                            else -> Player.REPEAT_MODE_ALL
                        }
                        controller.repeatMode = next
                        repeatMode = next
                    },
                ) {
                    Icon(
                        imageVector = if (repeatMode == Player.REPEAT_MODE_ONE) {
                            Icons.Default.RepeatOne
                        } else {
                            Icons.Default.Repeat
                        },
                        contentDescription = null,
                        tint = if (repeatMode != Player.REPEAT_MODE_OFF) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            val repeatLabel = stringResource(
                when (repeatMode) {
                    Player.REPEAT_MODE_ONE -> R.string.repeat_mode_one
                    Player.REPEAT_MODE_ALL -> R.string.repeat_mode_all
                    else -> R.string.repeat_mode_off
                },
            )
            val statusText = if (shuffleEnabled) {
                "$repeatLabel · ${stringResource(R.string.shuffle_on)}"
            } else {
                repeatLabel
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp),
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PlaybackSeekBar(
    controller: MediaController,
    mediaId: String,
    isPlaying: Boolean,
    playbackVersion: Long,
) {
    var positionMs by remember(mediaId) { mutableLongStateOf(controller.currentPosition.coerceAtLeast(0L)) }
    var durationMs by remember(mediaId) { mutableLongStateOf(controller.duration.coerceAtLeast(1L)) }

    LaunchedEffect(isPlaying, mediaId, playbackVersion) {
        positionMs = controller.currentPosition.coerceAtLeast(0L)
        durationMs = controller.duration.coerceAtLeast(1L)
        while (isPlaying) {
            positionMs = controller.currentPosition.coerceAtLeast(0L)
            durationMs = controller.duration.coerceAtLeast(1L)
            delay(500L)
        }
    }

    Slider(
        value = (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f),
        onValueChange = { fraction -> positionMs = (fraction * durationMs).toLong() },
        onValueChangeFinished = { controller.seekTo(positionMs) },
        modifier = Modifier.fillMaxWidth(),
    )
}
