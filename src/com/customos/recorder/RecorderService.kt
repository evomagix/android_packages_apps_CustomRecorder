/*
 * SPDX-FileCopyrightText: 2026 CustomOS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.customos.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.net.Uri
import android.os.Environment
import android.os.IBinder
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.sqrt

enum class AudioOutputFormat(val ext: String, val label: String, val mimeType: String) {
    M4A("m4a", "M4A · AAC", "audio/mp4"),
    WAV("wav", "WAV · PCM", "audio/wav"),
}

enum class AudioQuality(val label: String, val bitRate: Int, val sampleRate: Int) {
    VOICE("64 kbps", 64_000, 44_100),
    STANDARD("128 kbps", 128_000, 48_000),
    HIGH("256 kbps", 256_000, 48_000),
}

enum class RecorderStatus {
    IDLE, RECORDING, PAUSED
}

data class RecordingLiveState(
    val status: RecorderStatus = RecorderStatus.IDLE,
    val format: AudioOutputFormat = AudioOutputFormat.M4A,
    val quality: AudioQuality = AudioQuality.STANDARD,
    val elapsedMs: Long = 0L,
    val amplitudes: List<Float> = emptyList(),
    val bookmarks: List<Long> = emptyList(),
    val error: String? = null,
    val autoPaused: Boolean = false,
    val savedCounter: Int = 0,
    val lastSavedPath: String? = null,
)

data class RecordingItem(
    val file: File,
    val displayName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val lastModified: Long,
    val format: AudioOutputFormat,
    val bookmarks: List<Long>,
)

object RecordingRepository {
    private const val META_FILE = "recordings_meta.json"

    fun recordingsDir(context: Context): File {
        val ext = context.getExternalFilesDir(Environment.DIRECTORY_RECORDINGS)
        val dir = ext ?: File(context.filesDir, "recordings")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun metaFile(context: Context): File = File(context.filesDir, META_FILE)

    private fun loadMetaMap(context: Context): MutableMap<String, List<Long>> {
        val f = metaFile(context)
        val map = mutableMapOf<String, List<Long>>()
        if (!f.exists()) return map
        runCatching {
            val root = JSONObject(f.readText())
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val arr = root.optJSONArray(key) ?: continue
                val list = mutableListOf<Long>()
                for (i in 0 until arr.length()) list.add(arr.optLong(i))
                map[key] = list
            }
        }
        return map
    }

    private fun saveMetaMap(context: Context, map: Map<String, List<Long>>) {
        val root = JSONObject()
        map.forEach { (k, v) ->
            val arr = JSONArray()
            v.forEach { arr.put(it) }
            root.put(k, arr)
        }
        runCatching { metaFile(context).writeText(root.toString()) }
    }

    fun saveBookmarks(context: Context, fileName: String, bookmarks: List<Long>) {
        if (bookmarks.isEmpty()) return
        val map = loadMetaMap(context)
        map[fileName] = bookmarks
        saveMetaMap(context, map)
    }

    fun renameRecording(context: Context, item: RecordingItem, newBaseName: String): Boolean {
        val sanitized = newBaseName.trim().replace(Regex("[/\\\\:*?\"<>|]"), "_")
        if (sanitized.isEmpty()) return false
        val target = File(item.file.parentFile, "$sanitized.${item.format.ext}")
        if (target.exists()) return false
        val ok = item.file.renameTo(target)
        if (ok) {
            val map = loadMetaMap(context)
            val oldMarks = map.remove(item.file.name)
            if (oldMarks != null) {
                map[target.name] = oldMarks
                saveMetaMap(context, map)
            }
        }
        return ok
    }

    fun deleteRecording(context: Context, item: RecordingItem): Boolean {
        val ok = item.file.delete()
        if (ok) {
            val map = loadMetaMap(context)
            if (map.remove(item.file.name) != null) saveMetaMap(context, map)
        }
        return ok
    }

    suspend fun listRecordings(context: Context): List<RecordingItem> = withContext(Dispatchers.IO) {
        val dir = recordingsDir(context)
        val meta = loadMetaMap(context)
        val files = dir.listFiles { f ->
            f.isFile && (f.name.endsWith(".m4a", true) || f.name.endsWith(".wav", true))
        } ?: return@withContext emptyList()

        files.sortedByDescending { it.lastModified() }.map { f ->
            val fmt = if (f.name.endsWith(".wav", true)) AudioOutputFormat.WAV else AudioOutputFormat.M4A
            val duration = probeDurationMs(f, fmt)
            RecordingItem(
                file = f,
                displayName = f.nameWithoutExtension,
                durationMs = duration,
                sizeBytes = f.length(),
                lastModified = f.lastModified(),
                format = fmt,
                bookmarks = meta[f.name] ?: emptyList(),
            )
        }
    }

    suspend fun exportToMediaStore(context: Context, item: RecordingItem): Uri? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "${item.displayName}.${item.format.ext}")
            put(MediaStore.Audio.Media.MIME_TYPE, item.format.mimeType)
            put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Recordings")
            put(MediaStore.Audio.Media.DURATION, item.durationMs)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@withContext null
        try {
            resolver.openOutputStream(uri)?.use { out ->
                item.file.inputStream().use { input ->
                    input.copyTo(out)
                }
            } ?: throw IllegalStateException("Failed to open output stream")

            val doneValues = ContentValues().apply {
                put(MediaStore.Audio.Media.IS_PENDING, 0)
            }
            resolver.update(uri, doneValues, null, null)
            uri
        } catch (_: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    private fun probeDurationMs(file: File, fmt: AudioOutputFormat): Long {
        if (fmt == AudioOutputFormat.WAV && file.length() > 44) {
            // 44100 Hz * 2 bytes/sample * 1 channel = 88200 bytes/sec
            val pcmBytes = file.length() - 44L
            return (pcmBytes * 1000L) / 88200L
        }
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { mmr.release() }
        }
    }
}

class RecorderService : Service() {

    companion object {
        private const val TAG = "CustomRecorder"
        private const val CHANNEL_ID = "custom_recorder_channel"
        private const val NOTIF_ID = 4101

        const val ACTION_START = "com.customos.recorder.START"
        const val ACTION_PAUSE = "com.customos.recorder.PAUSE"
        const val ACTION_RESUME = "com.customos.recorder.RESUME"
        const val ACTION_STOP = "com.customos.recorder.STOP"
        const val ACTION_DISCARD = "com.customos.recorder.DISCARD"
        const val ACTION_BOOKMARK = "com.customos.recorder.BOOKMARK"
        const val EXTRA_FORMAT = "format"
        const val EXTRA_QUALITY = "quality"

        private val _state = MutableStateFlow(RecordingLiveState())
        val state: StateFlow<RecordingLiveState> = _state.asStateFlow()

        fun startRecording(
            context: Context,
            format: AudioOutputFormat,
            quality: AudioQuality = AudioQuality.STANDARD,
        ) {
            val intent = Intent(context, RecorderService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_FORMAT, format.name)
                putExtra(EXTRA_QUALITY, quality.name)
            }
            context.startForegroundService(intent)
        }

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, RecorderService::class.java).apply {
                this.action = action
            }
            context.startService(intent)
        }
    }

    private var mediaRecorder: MediaRecorder? = null
    private var audioRecord: AudioRecord? = null
    private var workerThread: Thread? = null
    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)

    private var outputFile: File? = null
    private var activeFormat: AudioOutputFormat = AudioOutputFormat.M4A
    private var activeQuality: AudioQuality = AudioQuality.STANDARD
    private var accumulatedMs: Long = 0L
    private var segmentStartElapsed: Long = 0L
    private var wavDataBytes: Long = 0L

    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var modeListenerRegistered = false

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            -> {
                if (running.get() && !paused.get()) {
                    Log.i(TAG, "Audio focus lost ($focusChange), auto-pausing recording")
                    pauseRecording(autoPaused = true)
                }
            }
        }
    }

    private val modeChangedListener = AudioManager.OnModeChangedListener { mode ->
        if (mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION
        ) {
            if (running.get() && !paused.get()) {
                Log.i(TAG, "Phone/call audio mode ($mode), auto-pausing recording")
                pauseRecording(autoPaused = true)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val fmtName = intent.getStringExtra(EXTRA_FORMAT)
                val fmt = runCatching { AudioOutputFormat.valueOf(fmtName ?: "M4A") }
                    .getOrDefault(AudioOutputFormat.M4A)
                val qualName = intent.getStringExtra(EXTRA_QUALITY)
                val qual = runCatching { AudioQuality.valueOf(qualName ?: "STANDARD") }
                    .getOrDefault(AudioQuality.STANDARD)
                beginRecording(fmt, qual)
            }
            ACTION_PAUSE -> pauseRecording(autoPaused = false)
            ACTION_RESUME -> resumeRecording()
            ACTION_BOOKMARK -> addBookmark()
            ACTION_DISCARD -> discardRecording()
            ACTION_STOP -> stopAndSave()
        }
        return START_NOT_STICKY
    }

    private fun requestAudioFocus() {
        val am = audioManager ?: return
        if (audioFocusRequest == null) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
        }
        audioFocusRequest?.let { runCatching { am.requestAudioFocus(it) } }
        if (!modeListenerRegistered) {
            runCatching {
                am.addOnModeChangedListener(mainExecutor, modeChangedListener)
                modeListenerRegistered = true
            }
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        audioFocusRequest?.let { runCatching { am.abandonAudioFocusRequest(it) } }
        audioFocusRequest = null
        if (modeListenerRegistered) {
            runCatching { am.removeOnModeChangedListener(modeChangedListener) }
            modeListenerRegistered = false
        }
    }

    private fun beginRecording(format: AudioOutputFormat, quality: AudioQuality) {
        if (running.get()) return
        activeFormat = format
        activeQuality = quality
        accumulatedMs = 0L
        wavDataBytes = 0L
        paused.set(false)
        segmentStartElapsed = SystemClock.elapsedRealtime()

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(RecordingRepository.recordingsDir(this), "Rec_$stamp.${format.ext}")
        outputFile = file

        startForeground(
            NOTIF_ID,
            buildNotification(paused = false),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
        )

        try {
            requestAudioFocus()
            if (format == AudioOutputFormat.M4A) {
                startM4aRecorder(file, quality)
            } else {
                startWavRecorder(file)
            }
            running.set(true)
            segmentStartElapsed = SystemClock.elapsedRealtime()
            _state.value = RecordingLiveState(
                status = RecorderStatus.RECORDING,
                format = format,
                quality = quality,
                elapsedMs = 0L,
                amplitudes = emptyList(),
                bookmarks = emptyList(),
                error = null,
                autoPaused = false,
                savedCounter = _state.value.savedCounter,
                lastSavedPath = _state.value.lastSavedPath,
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.notify(NOTIF_ID, buildNotification(paused = false))
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start recording", t)
            cleanupResources()
            runCatching { file.delete() }
            outputFile = null
            _state.value = _state.value.copy(
                status = RecorderStatus.IDLE,
                autoPaused = false,
                error = t.message ?: "Recording failed",
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun startM4aRecorder(file: File, quality: AudioQuality) {
        val mr = MediaRecorder(this)
        mr.setAudioSource(MediaRecorder.AudioSource.MIC)
        mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        mr.setAudioSamplingRate(quality.sampleRate)
        mr.setAudioEncodingBitRate(quality.bitRate)
        mr.setOutputFile(file.absolutePath)
        mr.prepare()
        mr.start()
        mediaRecorder = mr

        workerThread = Thread({
            while (running.get()) {
                try {
                    Thread.sleep(65)
                } catch (_: InterruptedException) {
                    break
                }
                if (!running.get()) break
                if (paused.get()) continue
                val amp = runCatching { mediaRecorder?.maxAmplitude ?: 0 }.getOrDefault(0)
                val normalized = min(1f, (amp / 22000f).coerceAtLeast(0.04f))
                pushLiveUpdate(normalized)
            }
        }, "CustomRecorderM4aPoll").apply { start() }
    }

    private fun startWavRecorder(file: File) {
        val sampleRate = 44100
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, encoding)
            .coerceAtLeast(4096)

        val ar = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            channelConfig,
            encoding,
            minBuf * 2,
        )
        if (ar.state != AudioRecord.STATE_INITIALIZED) {
            ar.release()
            throw IllegalStateException("AudioRecord initialization failed")
        }
        audioRecord = ar
        ar.startRecording()

        workerThread = Thread({
            val fos = FileOutputStream(file)
            // Reserve 44-byte WAV header
            fos.write(ByteArray(44))
            val shortBuf = ShortArray(minBuf / 2)
            val byteBuf = ByteArray(shortBuf.size * 2)
            var lastUiPush = 0L
            try {
                while (running.get()) {
                    val read = ar.read(shortBuf, 0, shortBuf.size)
                    if (read <= 0) continue
                    if (paused.get()) continue

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = shortBuf[i].toInt()
                        sumSq += (s * s).toDouble()
                        byteBuf[i * 2] = (s and 0xFF).toByte()
                        byteBuf[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                    }
                    fos.write(byteBuf, 0, read * 2)
                    wavDataBytes += (read * 2).toLong()

                    val now = SystemClock.elapsedRealtime()
                    if (now - lastUiPush >= 65) {
                        lastUiPush = now
                        val rms = sqrt(sumSq / read)
                        val normalized = min(1f, (rms / 9000.0).toFloat().coerceAtLeast(0.04f))
                        pushLiveUpdate(normalized)
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "WAV write error", t)
            } finally {
                runCatching { fos.flush(); fos.close() }
                writeWavHeader(file, wavDataBytes, sampleRate, 1, 16)
            }
        }, "CustomRecorderWavStream").apply { start() }
    }

    private fun writeWavHeader(
        file: File,
        totalAudioLen: Long,
        sampleRate: Int,
        channels: Int,
        bitsPerSample: Int,
    ) {
        if (!file.exists()) return
        val totalDataLen = totalAudioLen + 36
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte()
        header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        putLeInt(header, 4, totalDataLen.toInt())
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte()
        header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte()
        header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        putLeInt(header, 16, 16) // PCM chunk size
        putLeShort(header, 20, 1) // PCM format
        putLeShort(header, 22, channels)
        putLeInt(header, 24, sampleRate)
        putLeInt(header, 28, byteRate)
        putLeShort(header, 32, blockAlign)
        putLeShort(header, 34, bitsPerSample)
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte()
        header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        putLeInt(header, 40, totalAudioLen.toInt())
        runCatching {
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0)
                raf.write(header)
            }
        }
    }

    private fun putLeInt(buf: ByteArray, offset: Int, v: Int) {
        buf[offset] = (v and 0xFF).toByte()
        buf[offset + 1] = ((v shr 8) and 0xFF).toByte()
        buf[offset + 2] = ((v shr 16) and 0xFF).toByte()
        buf[offset + 3] = ((v shr 24) and 0xFF).toByte()
    }

    private fun putLeShort(buf: ByteArray, offset: Int, v: Int) {
        buf[offset] = (v and 0xFF).toByte()
        buf[offset + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun currentElapsedMs(): Long {
        return if (paused.get()) accumulatedMs
        else accumulatedMs + (SystemClock.elapsedRealtime() - segmentStartElapsed)
    }

    private fun pushLiveUpdate(normalizedAmp: Float) {
        val prev = _state.value
        val nextAmps = (prev.amplitudes + normalizedAmp).takeLast(72)
        _state.value = prev.copy(
            elapsedMs = currentElapsedMs(),
            amplitudes = nextAmps,
        )
    }

    private fun pauseRecording(autoPaused: Boolean = false) {
        if (!running.get() || paused.get()) return
        accumulatedMs += (SystemClock.elapsedRealtime() - segmentStartElapsed)
        paused.set(true)
        if (activeFormat == AudioOutputFormat.M4A) {
            runCatching { mediaRecorder?.pause() }
        }
        _state.value = _state.value.copy(
            status = RecorderStatus.PAUSED,
            elapsedMs = accumulatedMs,
            autoPaused = autoPaused,
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(paused = true))
    }

    private fun resumeRecording() {
        if (!running.get() || !paused.get()) return
        requestAudioFocus()
        segmentStartElapsed = SystemClock.elapsedRealtime()
        paused.set(false)
        if (activeFormat == AudioOutputFormat.M4A) {
            runCatching { mediaRecorder?.resume() }
        }
        _state.value = _state.value.copy(
            status = RecorderStatus.RECORDING,
            autoPaused = false,
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(paused = false))
    }

    private fun addBookmark() {
        if (!running.get()) return
        val mark = currentElapsedMs()
        val prev = _state.value
        _state.value = prev.copy(bookmarks = prev.bookmarks + mark)
    }

    private fun discardRecording() {
        if (!running.get()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        running.set(false)
        paused.set(false)
        val fileToDelete = outputFile
        outputFile = null

        cleanupResources()
        runCatching { fileToDelete?.delete() }

        _state.value = RecordingLiveState(
            status = RecorderStatus.IDLE,
            format = activeFormat,
            quality = activeQuality,
            elapsedMs = 0L,
            amplitudes = emptyList(),
            bookmarks = emptyList(),
            autoPaused = false,
            savedCounter = _state.value.savedCounter,
            lastSavedPath = _state.value.lastSavedPath,
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopAndSave() {
        if (!running.get()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        running.set(false)
        paused.set(false)
        val savedMarks = _state.value.bookmarks
        val savedFile = outputFile
        outputFile = null

        cleanupResources()
        val validFile = savedFile?.takeIf { it.exists() && it.length() > 44 }
        if (validFile != null) {
            RecordingRepository.saveBookmarks(this, validFile.name, savedMarks)
        } else {
            runCatching { savedFile?.delete() }
        }

        _state.value = RecordingLiveState(
            status = RecorderStatus.IDLE,
            format = activeFormat,
            quality = activeQuality,
            elapsedMs = 0L,
            amplitudes = emptyList(),
            bookmarks = emptyList(),
            autoPaused = false,
            savedCounter = if (validFile != null) _state.value.savedCounter + 1 else _state.value.savedCounter,
            lastSavedPath = validFile?.absolutePath ?: _state.value.lastSavedPath,
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanupResources() {
        abandonAudioFocus()

        val thread = workerThread
        workerThread = null
        runCatching { thread?.join(1500) }

        mediaRecorder?.let { mr ->
            runCatching { mr.stop() }
            runCatching { mr.release() }
        }
        mediaRecorder = null

        audioRecord?.let { ar ->
            runCatching { ar.stop() }
            runCatching { ar.release() }
        }
        audioRecord = null
    }

    override fun onDestroy() {
        running.set(false)
        cleanupResources()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val ch = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(paused: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, CustomRecorderActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, RecorderService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pauseResumeIntent = PendingIntent.getService(
            this, 2,
            Intent(this, RecorderService::class.java).apply {
                action = if (paused) ACTION_RESUME else ACTION_PAUSE
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val bookmarkIntent = PendingIntent.getService(
            this, 3,
            Intent(this, RecorderService::class.java).apply { action = ACTION_BOOKMARK },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.notif_recording_title))
            .setContentText(
                getString(if (paused) R.string.notif_paused_text else R.string.notif_recording_text),
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(
                Notification.Action.Builder(
                    null,
                    getString(if (paused) R.string.resume else R.string.pause),
                    pauseResumeIntent,
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    null,
                    getString(R.string.add_bookmark),
                    bookmarkIntent,
                ).build(),
            )
            .addAction(
                Notification.Action.Builder(
                    null,
                    getString(R.string.stop),
                    stopIntent,
                ).build(),
            )

        if (!paused) {
            builder
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setWhen(System.currentTimeMillis() - currentElapsedMs())
        } else {
            builder
                .setShowWhen(false)
                .setUsesChronometer(false)
        }
        return builder.build()
    }
}
