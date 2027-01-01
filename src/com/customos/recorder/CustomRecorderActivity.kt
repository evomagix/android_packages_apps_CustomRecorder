/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.customos.recorder

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CustomRecorderActivity : ComponentActivity() {

    private var isRecordSoundRequest by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        isRecordSoundRequest = intent?.action == MediaStore.Audio.Media.RECORD_SOUND_ACTION
        setContent {
            CustomRecorderTheme {
                CustomRecorderApp(
                    isRecordSoundRequest = isRecordSoundRequest,
                    onRecordSoundComplete = { uri ->
                        setResult(
                            Activity.RESULT_OK,
                            Intent().setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                        )
                        finish()
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        isRecordSoundRequest = intent.action == MediaStore.Audio.Media.RECORD_SOUND_ACTION
    }
}

@Composable
private fun CustomRecorderTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val darkTheme = isSystemInDarkTheme()
    val amoled = remember(context) {
        Settings.Secure.getInt(context.contentResolver, "custom_monet_amoled_black", 0) == 1
    }
    val baseScheme = if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    val scheme = if (darkTheme && amoled) {
        baseScheme.copy(
            background = Color.Black,
            surface = Color.Black,
            surfaceContainerLowest = Color.Black,
            surfaceContainerLow = Color(0xFF0A0A0A),
            surfaceContainer = Color(0xFF121212),
        )
    } else {
        baseScheme
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomRecorderApp(
    isRecordSoundRequest: Boolean,
    onRecordSoundComplete: (Uri) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val liveState by RecorderService.state.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }
    var selectedFormat by remember { mutableStateOf(AudioOutputFormat.M4A) }
    var selectedQuality by remember { mutableStateOf(AudioQuality.STANDARD) }
    var recordings by remember { mutableStateOf<List<RecordingItem>>(emptyList()) }
    var handledSavedCounter by remember(isRecordSoundRequest) {
        mutableIntStateOf(liveState.savedCounter)
    }

    var hasAudioPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        hasAudioPerm = result[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
    }

    LaunchedEffect(liveState.savedCounter, isRecordSoundRequest) {
        if (isRecordSoundRequest && liveState.savedCounter > handledSavedCounter) {
            handledSavedCounter = liveState.savedCounter
            val savedFile = liveState.lastSavedPath?.let { File(it) }
            if (savedFile != null && savedFile.exists()) {
                val uri = FileProvider.getUriForFile(
                    context,
                    "com.customos.recorder.fileprovider",
                    savedFile,
                )
                onRecordSoundComplete(uri)
                return@LaunchedEffect
            }
        }
        recordings = RecordingRepository.listRecordings(context)
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.app_name),
                        fontWeight = FontWeight.Bold,
                    )
                },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
        bottomBar = {
            if (!isRecordSoundRequest) {
                NavigationBar {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Rounded.Mic, contentDescription = null) },
                        label = { Text(stringResource(R.string.tab_record)) },
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = {
                            selectedTab = 1
                            scope.launch {
                                recordings = RecordingRepository.listRecordings(context)
                            }
                        },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (recordings.isNotEmpty()) {
                                        Badge { Text(recordings.size.toString()) }
                                    }
                                },
                            ) {
                                Icon(Icons.Rounded.LibraryMusic, contentDescription = null)
                            }
                        },
                        label = { Text(stringResource(R.string.tab_library)) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (selectedTab == 0 || isRecordSoundRequest) {
                RecordScreen(
                    liveState = liveState,
                    selectedFormat = selectedFormat,
                    selectedQuality = selectedQuality,
                    hasAudioPerm = hasAudioPerm,
                    onFormatChange = { selectedFormat = it },
                    onQualityChange = { selectedQuality = it },
                    onRequestPermission = {
                        permLauncher.launch(
                            arrayOf(
                                Manifest.permission.RECORD_AUDIO,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ),
                        )
                    },
                    onStart = {
                        RecorderService.startRecording(context, selectedFormat, selectedQuality)
                    },
                    onPause = { RecorderService.sendAction(context, RecorderService.ACTION_PAUSE) },
                    onResume = { RecorderService.sendAction(context, RecorderService.ACTION_RESUME) },
                    onStop = { RecorderService.sendAction(context, RecorderService.ACTION_STOP) },
                    onDiscard = { RecorderService.sendAction(context, RecorderService.ACTION_DISCARD) },
                    onBookmark = { RecorderService.sendAction(context, RecorderService.ACTION_BOOKMARK) },
                )
            } else {
                LibraryScreen(
                    recordings = recordings,
                    onRefresh = {
                        scope.launch {
                            recordings = RecordingRepository.listRecordings(context)
                        }
                    },
                    onShowMessage = { msg ->
                        scope.launch { snackbarHostState.showSnackbar(msg) }
                    },
                )
            }
        }
    }
}

@Composable
private fun RecordScreen(
    liveState: RecordingLiveState,
    selectedFormat: AudioOutputFormat,
    selectedQuality: AudioQuality,
    hasAudioPerm: Boolean,
    onFormatChange: (AudioOutputFormat) -> Unit,
    onQualityChange: (AudioQuality) -> Unit,
    onRequestPermission: () -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onDiscard: () -> Unit,
    onBookmark: () -> Unit,
) {
    val isIdle = liveState.status == RecorderStatus.IDLE
    val isRecording = liveState.status == RecorderStatus.RECORDING
    val isPaused = liveState.status == RecorderStatus.PAUSED
    val activeFormat = if (isIdle) selectedFormat else liveState.format
    val activeQuality = if (isIdle) selectedQuality else liveState.quality
    var showDiscardDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // Format & quality selector chips
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AudioOutputFormat.entries.forEach { fmt ->
                    FilterChip(
                        selected = activeFormat == fmt,
                        enabled = isIdle,
                        onClick = { onFormatChange(fmt) },
                        label = { Text(fmt.label, fontWeight = FontWeight.Medium) },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    )
                }
            }
            if (activeFormat == AudioOutputFormat.M4A) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AudioQuality.entries.forEach { quality ->
                        FilterChip(
                            selected = activeQuality == quality,
                            enabled = isIdle,
                            onClick = { onQualityChange(quality) },
                            label = { Text(quality.label, style = MaterialTheme.typography.labelMedium) },
                        )
                    }
                }
            }
        }

        // Chronometer + Waveform card
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = formatChrono(liveState.elapsedMs),
                fontSize = 56.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-1).sp,
                color = if (isRecording) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = when (liveState.status) {
                    RecorderStatus.IDLE -> stringResource(R.string.ready_to_record)
                    RecorderStatus.RECORDING -> stringResource(R.string.recording)
                    RecorderStatus.PAUSED -> stringResource(
                        if (liveState.autoPaused) R.string.paused_auto else R.string.paused,
                    )
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(24.dp))

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(148.dp),
                shape = RoundedCornerShape(28.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                WaveformVisualizer(
                    amplitudes = liveState.amplitudes,
                    active = isRecording,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 20.dp),
                )
            }

            if (liveState.bookmarks.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(liveState.bookmarks) { mark ->
                        AssistChip(
                            onClick = {},
                            label = { Text(formatDurationShort(mark)) },
                        )
                    }
                }
            }

            liveState.error?.let { err ->
                Spacer(Modifier.height(8.dp))
                Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        }

        // Controls
        if (!hasAudioPerm) {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        stringResource(R.string.permission_needed),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = onRequestPermission) {
                        Text(stringResource(R.string.grant_permission))
                    }
                }
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
            ) {
                if (!isIdle) {
                    TextButton(onClick = { showDiscardDialog = true }) {
                        Icon(
                            Icons.Rounded.Delete,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.discard),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Bookmark button (when active)
                    FilledTonalIconButton(
                        onClick = onBookmark,
                        enabled = !isIdle,
                        modifier = Modifier.size(60.dp),
                        shape = CircleShape,
                    ) {
                        Icon(Icons.Rounded.BookmarkAdd, contentDescription = stringResource(R.string.add_bookmark))
                    }

                    // Main Record / Stop button
                    FilledIconButton(
                        onClick = { if (isIdle) onStart() else onStop() },
                        modifier = Modifier.size(84.dp),
                        shape = if (isIdle) CircleShape else RoundedCornerShape(28.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = if (isIdle) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error,
                            contentColor = if (isIdle) MaterialTheme.colorScheme.onPrimary
                            else MaterialTheme.colorScheme.onError,
                        ),
                    ) {
                        Icon(
                            imageVector = if (isIdle) Icons.Rounded.Mic else Icons.Rounded.Stop,
                            contentDescription = null,
                            modifier = Modifier.size(38.dp),
                        )
                    }

                    // Pause / Resume button
                    FilledTonalIconButton(
                        onClick = { if (isPaused) onResume() else onPause() },
                        enabled = !isIdle,
                        modifier = Modifier.size(60.dp),
                        shape = CircleShape,
                    ) {
                        Icon(
                            imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = stringResource(
                                if (isPaused) R.string.resume else R.string.pause,
                            ),
                        )
                    }
                }
            }
        }
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text(stringResource(R.string.discard_confirm_title)) },
            text = { Text(stringResource(R.string.discard_confirm_msg)) },
            confirmButton = {
                Button(onClick = {
                    showDiscardDialog = false
                    onDiscard()
                }) { Text(stringResource(R.string.discard)) }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun WaveformVisualizer(
    amplitudes: List<Float>,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val activeColor = MaterialTheme.colorScheme.primary
    val idleColor = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier = modifier) {
        val barCount = 48
        val gap = 4.dp.toPx()
        val barWidth = ((size.width - gap * (barCount - 1)) / barCount).coerceAtLeast(3f)
        val centerY = size.height / 2f
        val recent = amplitudes.takeLast(barCount)

        for (i in 0 until barCount) {
            val idx = i - (barCount - recent.size)
            val amp = if (idx >= 0) recent[idx] else 0.06f
            val barH = (size.height * amp).coerceAtLeast(6.dp.toPx())
            val x = i * (barWidth + gap)
            drawRoundRect(
                color = if (idx >= 0 && active) activeColor else idleColor,
                topLeft = Offset(x, centerY - barH / 2f),
                size = Size(barWidth, barH),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

@Composable
private fun LibraryScreen(
    recordings: List<RecordingItem>,
    onRefresh: () -> Unit,
    onShowMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var playingPath by remember { mutableStateOf<String?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var playPosMs by remember { mutableLongStateOf(0L) }
    var playDurMs by remember { mutableLongStateOf(1L) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }

    var renameTarget by remember { mutableStateOf<RecordingItem?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<RecordingItem?>(null) }

    fun applyPlaybackSpeed(mp: MediaPlayer?, speed: Float) {
        if (mp == null) return
        runCatching {
            val wasPlaying = mp.isPlaying
            mp.playbackParams = mp.playbackParams.setSpeed(speed)
            if (!wasPlaying && mp.isPlaying) {
                mp.pause()
            }
        }
    }

    fun cyclePlaybackSpeed() {
        playbackSpeed = when (playbackSpeed) {
            1.0f -> 1.5f
            1.5f -> 2.0f
            else -> 1.0f
        }
        applyPlaybackSpeed(player, playbackSpeed)
    }

    fun seekBy(deltaMs: Long) {
        val mp = player ?: return
        val target = (playPosMs + deltaMs).coerceIn(0L, playDurMs)
        runCatching {
            mp.seekTo(target.toInt())
            playPosMs = target
        }
    }

    fun releasePlayer() {
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        playingPath = null
        isPlaying = false
        playPosMs = 0L
    }

    fun playItem(item: RecordingItem, seekToMs: Long = 0L) {
        if (playingPath == item.file.absolutePath && player != null) {
            if (seekToMs > 0L) {
                player?.seekTo(seekToMs.toInt())
                playPosMs = seekToMs
                if (!isPlaying) {
                    player?.start()
                    applyPlaybackSpeed(player, playbackSpeed)
                    isPlaying = true
                }
            } else if (isPlaying) {
                player?.pause()
                isPlaying = false
            } else {
                player?.start()
                applyPlaybackSpeed(player, playbackSpeed)
                isPlaying = true
            }
            return
        }
        releasePlayer()
        runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(item.file.absolutePath)
                prepare()
                if (seekToMs > 0L) seekTo(seekToMs.toInt())
                setOnCompletionListener {
                    isPlaying = false
                    playPosMs = 0L
                }
                start()
            }
            if (playbackSpeed != 1.0f) {
                applyPlaybackSpeed(mp, playbackSpeed)
            }
            player = mp
            playingPath = item.file.absolutePath
            playDurMs = mp.duration.toLong().coerceAtLeast(1L)
            playPosMs = seekToMs
            isPlaying = true
        }
    }

    DisposableEffect(Unit) {
        onDispose { releasePlayer() }
    }

    LaunchedEffect(isPlaying, playingPath) {
        while (isPlaying && player != null) {
            playPosMs = runCatching { player?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)
            delay(120)
        }
    }

    val filtered = remember(recordings, query) {
        if (query.isBlank()) recordings
        else recordings.filter { it.displayName.contains(query.trim(), ignoreCase = true) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text(stringResource(R.string.search_recordings)) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
        )

        if (filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(32.dp),
                ) {
                    Icon(
                        Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        modifier = Modifier.size(56.dp),
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.no_recordings),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        stringResource(R.string.no_recordings_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(filtered, key = { it.file.absolutePath }) { item ->
                    val isCurrent = playingPath == item.file.absolutePath
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.surfaceContainer,
                        ),
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                FilledTonalIconButton(
                                    onClick = { playItem(item) },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isCurrent && isPlaying) Icons.Rounded.Pause
                                        else Icons.Rounded.PlayArrow,
                                        contentDescription = null,
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val dateStr = SimpleDateFormat("dd MMM · HH:mm", Locale.getDefault())
                                        .format(Date(item.lastModified))
                                    Text(
                                        text = "${item.format.ext.uppercase()} · ${formatDurationShort(item.durationMs)} · ${formatSize(item.sizeBytes)} · $dateStr",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(onClick = {
                                    scope.launch {
                                        val uri = RecordingRepository.exportToMediaStore(context, item)
                                        onShowMessage(
                                            context.getString(
                                                if (uri != null) R.string.export_success else R.string.export_failed,
                                            ),
                                        )
                                    }
                                }) {
                                    Icon(
                                        Icons.Rounded.Download,
                                        contentDescription = stringResource(R.string.export_recording),
                                    )
                                }
                                IconButton(onClick = {
                                    renameTarget = item
                                    renameInput = item.displayName
                                }) {
                                    Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.rename))
                                }
                                IconButton(onClick = {
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "com.customos.recorder.fileprovider",
                                        item.file,
                                    )
                                    val share = Intent(Intent.ACTION_SEND).apply {
                                        type = item.format.mimeType
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(share, item.displayName))
                                }) {
                                    Icon(Icons.Rounded.Share, contentDescription = stringResource(R.string.share))
                                }
                                IconButton(onClick = { deleteTarget = item }) {
                                    Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.delete))
                                }
                            }

                            if (isCurrent) {
                                Spacer(Modifier.height(4.dp))
                                Slider(
                                    value = playPosMs.toFloat().coerceIn(0f, playDurMs.toFloat()),
                                    valueRange = 0f..playDurMs.toFloat(),
                                    onValueChange = { v ->
                                        playPosMs = v.toLong()
                                        player?.seekTo(v.toInt())
                                    },
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(formatDurationShort(playPosMs), style = MaterialTheme.typography.labelSmall)
                                    Text(formatDurationShort(playDurMs), style = MaterialTheme.typography.labelSmall)
                                }
                                Spacer(Modifier.height(4.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(onClick = { seekBy(-10_000L) }) {
                                        Icon(
                                            Icons.Rounded.Replay10,
                                            contentDescription = stringResource(R.string.rewind_10s),
                                        )
                                    }
                                    AssistChip(
                                        onClick = { cyclePlaybackSpeed() },
                                        label = {
                                            Text(
                                                text = formatSpeed(playbackSpeed),
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        },
                                    )
                                    IconButton(onClick = { seekBy(10_000L) }) {
                                        Icon(
                                            Icons.Rounded.Forward10,
                                            contentDescription = stringResource(R.string.forward_10s),
                                        )
                                    }
                                }
                            }

                            if (item.bookmarks.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    items(item.bookmarks) { mark ->
                                        AssistChip(
                                            onClick = { playItem(item, mark) },
                                            label = { Text(formatDurationShort(mark)) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text(stringResource(R.string.rename)) },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(onClick = {
                    if (playingPath == target.file.absolutePath) releasePlayer()
                    val newName = renameInput
                    renameTarget = null
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            RecordingRepository.renameRecording(context, target, newName)
                        }
                        onRefresh()
                    }
                }) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text(stringResource(R.string.delete_confirm_title)) },
            text = { Text(stringResource(R.string.delete_confirm_msg)) },
            confirmButton = {
                Button(onClick = {
                    if (playingPath == target.file.absolutePath) releasePlayer()
                    deleteTarget = null
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            RecordingRepository.deleteRecording(context, target)
                        }
                        onRefresh()
                    }
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

private fun formatSpeed(speed: Float): String {
    return if (speed == 1.5f) "1.5x" else "${speed.toInt()}x"
}

private fun formatChrono(ms: Long): String {
    val totalTenths = ms / 100L
    val tenths = totalTenths % 10
    val totalSecs = totalTenths / 10
    val secs = totalSecs % 60
    val mins = totalSecs / 60
    return String.format(Locale.US, "%02d:%02d.%d", mins, secs, tenths)
}

private fun formatDurationShort(ms: Long): String {
    val totalSecs = ms / 1000L
    val secs = totalSecs % 60
    val mins = totalSecs / 60
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

private fun formatSize(bytes: Long): String {
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}
