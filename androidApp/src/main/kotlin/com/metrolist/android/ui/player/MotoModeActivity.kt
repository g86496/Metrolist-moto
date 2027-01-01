/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.ui.player

import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.android.ui.theme.MetrolistTheme
import com.metrolist.shared.api.PlaylistSongAlreadyPresentException
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.moto_added_to_playlist
import com.metrolist.shared.generated.resources.moto_dim_countdown
import com.metrolist.shared.generated.resources.moto_dim_off
import com.metrolist.shared.generated.resources.moto_like
import com.metrolist.shared.generated.resources.moto_long_press_exit
import com.metrolist.shared.generated.resources.moto_media_volume
import com.metrolist.shared.generated.resources.moto_no_song
import com.metrolist.shared.generated.resources.moto_playlist_name
import com.metrolist.shared.generated.resources.moto_removed_from_playlist
import com.metrolist.shared.generated.resources.moto_save_failed
import com.metrolist.shared.generated.resources.moto_save_to_playlist
import com.metrolist.shared.generated.resources.moto_saved_to_playlist
import com.metrolist.shared.generated.resources.percent_symbol
import com.metrolist.shared.generated.resources.unknown_artist
import com.metrolist.shared.playlist.addSongToStoredPlaylist
import com.metrolist.shared.playlist.createStoredLocalPlaylist
import com.metrolist.shared.playlist.removeSongFromLocalPlaylist
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.settings.displayNames
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.ui.components.images.AsyncImage
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.utils.formatDuration
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Riding mode: a full-screen, glove-friendly player with extra-large controls,
 * one-tap save to a local playlist, media-volume buttons and idle auto-dim.
 * Playback itself stays in the shared [PlayerConnection] singleton.
 */
class MotoModeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MetrolistTheme(darkTheme = true) {
                MotoModeScreen(onExit = ::finish)
            }
        }
    }
}

private val MotoDimOptions = listOf(4, 6, 10, 0)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MotoModeScreen(onExit: () -> Unit) {
    val context = LocalContext.current
    val playerConnection: PlayerConnection = koinInject()
    val database: MusicDatabase = koinInject()
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(playerConnection) { playerConnection.ensureConnected() }

    val song by playerConnection.currentSong.collectAsState()
    val isPlaying by playerConnection.isPlaying.collectAsState()
    val position by playerConnection.currentPosition.collectAsState()
    val duration by playerConnection.duration.collectAsState()
    val likedIds by SongLikeState.likedSongIds.collectAsState()
    val isLiked = song?.let { it.id in likedIds || SongLikeState.isLiked(it.id) } == true

    val playlistName = stringResource(Res.string.moto_playlist_name)
    val addedText = stringResource(Res.string.moto_added_to_playlist, playlistName)
    val removedText = stringResource(Res.string.moto_removed_from_playlist, playlistName)
    val saveFailedText = stringResource(Res.string.moto_save_failed)

    // Idle auto-dim state. Any interaction bumps the nonce and restarts the countdown.
    var autoDimSeconds by remember { mutableIntStateOf(Settings.shared.motoAutoDimSeconds) }
    var interactionNonce by remember { mutableIntStateOf(0) }
    var secondsLeft by remember { mutableIntStateOf(autoDimSeconds) }
    var dimmed by remember { mutableStateOf(false) }

    fun interact() {
        interactionNonce++
    }

    val activity = context as? Activity
    val originalBrightness = remember { activity?.window?.attributes?.screenBrightness }
    DisposableEffect(activity) {
        onDispose {
            activity?.window?.let { window ->
                val attrs = window.attributes
                attrs.screenBrightness =
                    originalBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = attrs
            }
        }
    }
    LaunchedEffect(dimmed) {
        activity?.window?.let { window ->
            val attrs = window.attributes
            attrs.screenBrightness =
                if (dimmed) {
                    0.01f
                } else {
                    originalBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
            window.attributes = attrs
        }
    }
    LaunchedEffect(interactionNonce, autoDimSeconds, dimmed) {
        if (autoDimSeconds <= 0 || dimmed) return@LaunchedEffect
        secondsLeft = autoDimSeconds
        while (secondsLeft > 0) {
            delay(1000)
            secondsLeft--
        }
        dimmed = true
    }

    // Clock, refreshed every second.
    var clock by remember { mutableStateOf(currentClockText()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            clock = currentClockText()
        }
    }

    // Media volume, kept in sync with the hardware buttons by polling.
    val audioManager =
        remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume =
        remember(audioManager) {
            audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        }
    var volume by remember {
        mutableIntStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC))
    }
    LaunchedEffect(audioManager) {
        while (true) {
            delay(500)
            val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (current != volume) volume = current
        }
    }

    fun setVolume(value: Int) {
        val target = value.coerceIn(0, maxVolume)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        volume = target
        interact()
    }

    // Whether the current song is already in the riding playlist.
    var savedToPlaylist by remember(song?.id) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(song?.id, playlistName) {
        val current = song
        savedToPlaylist =
            if (current == null) {
                null
            } else {
                runCatching {
                    val playlist = findMotoPlaylist(database, playlistName)
                    playlist != null && database.dao().checkInPlaylist(playlist.id, current.id) > 0
                }.getOrNull()
            }
    }

    fun toggleSaveToPlaylist() {
        val current = song ?: return
        interact()
        coroutineScope.launch {
            val result =
                runCatching {
                    val playlist =
                        findMotoPlaylist(database, playlistName)
                            ?: createStoredLocalPlaylist(database, playlistName).getOrThrow()
                    if (savedToPlaylist == true) {
                        val mapping =
                            database
                                .dao()
                                .playlistSongMaps(current.id)
                                .firstOrNull { it.playlistId == playlist.id }
                        if (mapping != null) {
                            removeSongFromLocalPlaylist(database, mapping).getOrThrow()
                        }
                        false
                    } else {
                        addSongToStoredPlaylist(
                            database,
                            GlobalYouTubeRepository.instance,
                            playlist.id,
                            current,
                        ).getOrThrow()
                        true
                    }
                }
            result
                .onSuccess { saved ->
                    savedToPlaylist = saved
                    Toast.makeText(context, if (saved) addedText else removedText, Toast.LENGTH_SHORT).show()
                }.onFailure { error ->
                    if (error is PlaylistSongAlreadyPresentException) {
                        savedToPlaylist = true
                        Toast.makeText(context, addedText, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, saveFailedText, Toast.LENGTH_SHORT).show()
                    }
                }
        }
    }

    BackHandler { onExit() }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = clock,
                    color = Color.White,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Box(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xFF3A2E12))
                            .clickable {
                                val nextIndex =
                                    (MotoDimOptions.indexOf(autoDimSeconds) + 1).mod(MotoDimOptions.size)
                                val next = MotoDimOptions[nextIndex]
                                autoDimSeconds = next
                                Settings.shared.motoAutoDimSeconds = next
                                interact()
                            }.padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(
                        text =
                            if (autoDimSeconds <= 0) {
                                stringResource(Res.string.moto_dim_off)
                            } else {
                                stringResource(Res.string.moto_dim_countdown, secondsLeft.coerceAtLeast(0))
                            },
                        color = Color(0xFFFFC94D),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(Modifier.weight(1f))
                Box(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xFF2A2A2A))
                            .combinedClickable(
                                onClick = { interact() },
                                onLongClick = onExit,
                            ).padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.moto_long_press_exit),
                        color = Color.White,
                        fontSize = 18.sp,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            Box(
                modifier =
                    Modifier
                        .size(176.dp)
                        .align(Alignment.CenterHorizontally)
                        .clip(RoundedCornerShape(28.dp))
                        .background(Color(0xFF1C1C1E)),
                contentAlignment = Alignment.Center,
            ) {
                if (song?.thumbnail != null) {
                    AsyncImage(
                        url = song?.thumbnail,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = MetrolistIcons.Filled.MusicNote,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(72.dp),
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            Text(
                text = song?.title ?: stringResource(Res.string.moto_no_song),
                color = Color.White,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text =
                    song?.artists?.displayNames()?.ifBlank { null }
                        ?: stringResource(Res.string.unknown_artist),
                color = Color(0xFFBBBBBB),
                fontSize = 22.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(8.dp))

            var scrubPosition by remember(song?.id) { mutableStateOf<Float?>(null) }
            val shownPosition = scrubPosition ?: position.toFloat()
            Slider(
                value = shownPosition.coerceIn(0f, duration.coerceAtLeast(1L).toFloat()),
                onValueChange = {
                    scrubPosition = it
                    interact()
                },
                onValueChangeFinished = {
                    scrubPosition?.let { playerConnection.seekTo(it.toLong()) }
                    scrubPosition = null
                },
                valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
                enabled = song != null && duration > 0,
                colors =
                    SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = Color.White,
                        inactiveTrackColor = Color(0xFF444444),
                    ),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth()) {
                Text(
                    text = formatDuration(shownPosition.toLong()),
                    color = Color(0xFFBBBBBB),
                    fontSize = 18.sp,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    text = formatDuration(duration),
                    color = Color(0xFFBBBBBB),
                    fontSize = 18.sp,
                )
            }

            Spacer(Modifier.weight(1f))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = ::toggleSaveToPlaylist,
                    enabled = song != null,
                    shape = RoundedCornerShape(24.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = if (savedToPlaylist == true) Color(0xFF0B6B4F) else Color(0xFF00C48C),
                            contentColor = Color.Black,
                        ),
                    modifier =
                        Modifier
                            .weight(1.6f)
                            .height(96.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = MetrolistIcons.AutoMirrored.Filled.PlaylistAdd,
                            contentDescription = null,
                            modifier = Modifier.size(32.dp),
                        )
                        Text(
                            text =
                                if (savedToPlaylist == true) {
                                    stringResource(Res.string.moto_saved_to_playlist, playlistName)
                                } else {
                                    stringResource(Res.string.moto_save_to_playlist, playlistName)
                                },
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                Button(
                    onClick = {
                        interact()
                        song?.let { SongLikeState.toggleLike(it) }
                    },
                    enabled = song != null,
                    shape = RoundedCornerShape(24.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF2A2A2A),
                            contentColor = if (isLiked) Color(0xFFFF5C7A) else Color.White,
                        ),
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(96.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector =
                                if (isLiked) {
                                    MetrolistIcons.Filled.Favorite
                                } else {
                                    MetrolistIcons.Filled.FavoriteBorder
                                },
                            contentDescription = null,
                            modifier = Modifier.size(32.dp),
                        )
                        Text(
                            text = stringResource(Res.string.moto_like),
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = {
                        interact()
                        playerConnection.skipToPrevious()
                    },
                    shape = RoundedCornerShape(24.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF2A2A2A),
                            contentColor = Color.White,
                        ),
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(96.dp),
                ) {
                    Icon(
                        imageVector = MetrolistIcons.Rounded.SkipPrevious,
                        contentDescription = null,
                        modifier = Modifier.size(44.dp),
                    )
                }
                Button(
                    onClick = {
                        interact()
                        playerConnection.togglePlayPause()
                    },
                    shape = RoundedCornerShape(24.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            contentColor = Color.Black,
                        ),
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(96.dp),
                ) {
                    Icon(
                        imageVector =
                            if (isPlaying) MetrolistIcons.Filled.Pause else MetrolistIcons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                    )
                }
                Button(
                    onClick = {
                        interact()
                        playerConnection.skipToNext()
                    },
                    shape = RoundedCornerShape(24.dp),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF2A2A2A),
                            contentColor = Color.White,
                        ),
                    modifier =
                        Modifier
                            .weight(1f)
                            .height(96.dp),
                ) {
                    Icon(
                        imageVector = MetrolistIcons.Rounded.SkipNext,
                        contentDescription = null,
                        modifier = Modifier.size(44.dp),
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xFF1C1C1E))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = MetrolistIcons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        tint = Color(0xFFFFC94D),
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(Res.string.moto_media_volume),
                        color = Color.White,
                        fontSize = 18.sp,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "${volume * 100 / maxVolume}${stringResource(Res.string.percent_symbol)}",
                        color = Color(0xFFFFC94D),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = { setVolume(volume - 1) },
                        shape = RoundedCornerShape(18.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF2A2A2A),
                                contentColor = Color.White,
                            ),
                        modifier = Modifier.size(64.dp),
                    ) {
                        Text(text = "−", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = volume.toFloat(),
                        onValueChange = { setVolume(it.toInt()) },
                        valueRange = 0f..maxVolume.toFloat(),
                        steps = (maxVolume - 1).coerceAtLeast(0),
                        colors =
                            SliderDefaults.colors(
                                thumbColor = Color(0xFFFFC94D),
                                activeTrackColor = Color(0xFF555555),
                                inactiveTrackColor = Color(0xFF333333),
                            ),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = { setVolume(volume + 1) },
                        shape = RoundedCornerShape(18.dp),
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF2A2A2A),
                                contentColor = Color.White,
                            ),
                        modifier = Modifier.size(64.dp),
                    ) {
                        Text(text = "+", fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        if (dimmed) {
            // Swallow the wake tap so it cannot press the button underneath.
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.82f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            dimmed = false
                            interact()
                        },
            )
        }
    }
}

private fun currentClockText(): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

/** The riding playlist is a local playlist, so saving never needs an account or network. */
private suspend fun findMotoPlaylist(
    database: MusicDatabase,
    name: String,
): PlaylistEntity? =
    database
        .dao()
        .allPlaylists()
        .first()
        .firstOrNull { it.name == name && it.browseId == null && it.isEditable }
