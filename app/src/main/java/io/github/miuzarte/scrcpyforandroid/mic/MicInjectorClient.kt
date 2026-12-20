package io.github.miuzarte.scrcpyforandroid.mic

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.util.Log
import io.github.miuzarte.scrcpyforandroid.nativecore.AdbSocketStream
import io.github.miuzarte.scrcpyforandroid.nativecore.NativeAdbService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.DataOutputStream
import java.io.File
import java.security.SecureRandom

/**
 * Tablet side of the P0 microphone injection.
 *
 * Captures the tablet mic (16 kHz mono PCM16, VOICE_COMMUNICATION + AEC), starts
 * the standalone device helper through `app_process` (stock scrcpy server is never
 * touched), connects to its localabstract socket and streams fixed-size PCM chunks.
 * The helper decides which apps get the injected mic (per-UID), so the client does
 * not need to know what is recording on the phone.
 *
 * The helper jar is built from MicHelper.java by Gradle and packaged at
 * assets/bin/mic-helper.jar.
 */
class MicInjectorClient(private val context: Context) {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var running = false

    private var socketStream: AdbSocketStream? = null
    private var helperStream: AdbSocketStream? = null
    private var helperLogJob: Job? = null
    private var captureJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var remoteJarPath: String? = null
    private var token: String? = null

    suspend fun start(): Boolean = mutex.withLock {
        if (running) return@withLock true
        if (Build.VERSION.SDK_INT < 33) {
            Log.w(TAG, "start(): AudioPolicy injector requires Android 13+ (API 33)")
            return@withLock false
        }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            Log.w(TAG, "start(): RECORD_AUDIO permission not granted")
            return@withLock false
        }
        try {
            val token = randomToken()
            this.token = token
            // Socket name and auth token are independent: /proc/net/unix exposes the name.
            val socketName = "scrcpy_mic_" + randomToken().take(16)
            val remoteJar = "/data/local/tmp/scrcpy-mic-$token.jar"
            remoteJarPath = remoteJar

            NativeAdbService.push(extractHelperJar().toPath(), remoteJar)

            val command = "CLASSPATH=$remoteJar app_process / $HELPER_CLASS $socketName $token $remoteJar"
            val shellStream = NativeAdbService.openShellStream(command)
            helperStream = shellStream
            helperLogJob = scope.launch {
                try {
                    shellStream.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { Log.i(TAG, "[helper] $it") }
                    }
                } catch (_: Exception) {
                }
            }

            val stream = connectWithRetry(socketName)
            socketStream = stream
            val out = DataOutputStream(stream.outputStream)
            out.write(token.toByteArray(Charsets.US_ASCII))
            out.flush()
            val ready = stream.inputStream.read()
            if (ready != 1) {
                throw IllegalStateException("mic helper rejected/ready failed: $ready")
            }

            if (!MicCaptureService.start(context)) {
                throw IllegalStateException("microphone foreground service unavailable")
            }
            val record = createRecord() ?: throw IllegalStateException("AudioRecord unavailable")
            audioRecord = record
            record.startRecording()
            running = true
            captureJob = scope.launch { captureLoop(record, out) }
            Log.i(TAG, "start(): tablet mic -> device helper ($socketName)")
            true
        } catch (e: CancellationException) {
            cleanup()
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "start(): failed", e)
            cleanup()
            false
        }
    }

    suspend fun stop() = mutex.withLock {
        if (!running && socketStream == null && helperStream == null && audioRecord == null) {
            return@withLock
        }
        Log.i(TAG, "stop(): releasing tablet mic injection")
        cleanup()
    }

    private suspend fun cleanup() {
        running = false
        MicCaptureService.stop(context)
        runCatching { socketStream?.close() }
        socketStream = null
        runCatching { audioRecord?.stop() }
        captureJob?.cancel()
        captureJob = null
        runCatching { audioRecord?.release() }
        audioRecord = null
        runCatching { aec?.release() }
        aec = null
        runCatching { helperStream?.close() }
        helperStream = null
        helperLogJob?.cancel()
        helperLogJob = null
        token?.let { value ->
            // The helper may be blocked in a write; closing the stream is not always enough.
            runCatching { NativeAdbService.shell("pkill -f '[s]crcpy-mic-$value.jar' || true") }
        }
        token = null
        remoteJarPath?.let { path ->
            remoteJarPath = null
            runCatching { NativeAdbService.shell("rm -f $path") }
        }
    }

    private suspend fun connectWithRetry(socketName: String): AdbSocketStream {
        var last: Exception? = null
        repeat(20) {
            try {
                return NativeAdbService.openAbstractSocket(socketName)
            } catch (e: Exception) {
                last = e
                delay(150L)
            }
        }
        throw IllegalStateException("mic helper socket unreachable: ${last?.message}", last)
    }

    private fun createRecord(): AudioRecord? {
        val minBuffer = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) return null
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()
        val record = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuffer, CHUNK_BYTES * 2))
            .build()
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }
        aec = runCatching {
            AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
        }.getOrNull()
        return record
    }

    private suspend fun captureLoop(record: AudioRecord, out: DataOutputStream) {
        val chunk = ByteArray(CHUNK_BYTES)
        try {
            while (running && currentCoroutineContext().isActive) {
                var offset = 0
                while (offset < chunk.size && running) {
                    val read = record.read(chunk, offset, chunk.size - offset)
                    if (read < 0) {
                        throw IllegalStateException("capture read failed: $read")
                    }
                    if (read == 0) {
                        delay(5L)
                        continue
                    }
                    offset += read
                }
                if (!running) break
                out.write(chunk)
                out.flush()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "capture loop stopped", e)
            if (running) {
                running = false
                scope.launch {
                    mutex.withLock {
                        if (socketStream != null || helperStream != null || audioRecord != null) {
                            Log.i(TAG, "capture loop failed -> cleaning up mic injection")
                            cleanup()
                        }
                    }
                }
            }
        }
    }

    private fun extractHelperJar(): File {
        val output = File(context.cacheDir, "mic-helper.jar")
        context.assets.open(HELPER_ASSET).use { input ->
            output.outputStream().use { out -> input.copyTo(out) }
        }
        return output
    }

    private fun randomToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val TAG = "MicInjectorClient"
        const val HELPER_ASSET = "bin/mic-helper.jar"
        const val HELPER_CLASS = "io.github.miuzarte.scrcpyforandroid.mic.MicHelper"
        const val SAMPLE_RATE = 16000
        const val CHUNK_BYTES = 3200
    }
}
