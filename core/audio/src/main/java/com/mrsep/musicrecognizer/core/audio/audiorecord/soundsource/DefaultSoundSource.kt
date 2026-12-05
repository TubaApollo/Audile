package com.mrsep.musicrecognizer.core.audio.audiorecord.soundsource

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.util.Log
import com.mrsep.musicrecognizer.core.audio.audiorecord.AudioRecordDispatcher
import com.mrsep.musicrecognizer.core.domain.recognition.AudioSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.yield
import kotlin.time.Clock

private const val TAG = "DefaultSoundSource"

internal class DefaultSoundSource(
    private val appContext: Context,
    private val mediaProjection: MediaProjection? = null,
) : SoundSource {

    override val audioSource = if (mediaProjection == null) AudioSource.MIC else AudioSource.DEVICE
    override val params: SoundSourceConfig? = SoundSourceConfigProvider.config

    private val soundLevelMeter = SoundLevelMeter(params)
    override val soundLevel by soundLevelMeter::soundLevel

    override val pcmChunkFlow: SharedFlow<Result<PcmChunk>> = flow {
        val params = checkNotNull(params) {
            "$TAG: No available configuration for audio recording"
        }
        var audioRecordRef: AudioRecord? = null
        try {
            val oneSecBuffer = params.audioFormat.sampleRate * params.bytesPerFrame
            val realBuffer = (params.minBufferSize * 10).coerceAtLeast(oneSecBuffer)
            val audioRecord = if (mediaProjection == null) {
                startPreferredMicrophoneRecord(params, realBuffer)
                    ?: createAudioRecord(params, realBuffer, DEFAULT_AUDIO_SOURCE)
            } else {
                createAudioRecord(params, realBuffer, DEFAULT_AUDIO_SOURCE)
            }
            audioRecordRef = audioRecord
            if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                audioRecord.startRecording()
            }
            check(audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "AudioRecord cant start recording, is audio input captured by another app?"
            }
            Log.d(TAG, "AudioRecord started")
            val startAnchor = Clock.System.now()
            val frameCount = params.chunkFrameCount
            var nextFrameIndex = 0L

            while (true) {
                val pcmChunk = when (params.audioFormat.encoding) {
                    AudioFormat.ENCODING_PCM_16BIT -> {
                        ByteArray(params.chunkSize).apply {
                            val read = audioRecord.read(
                                this,
                                0,
                                this.size,
                                AudioRecord.READ_BLOCKING
                            )
                            check(read >= 0) { "AudioRecord returned error code ($read)" }
                            check(read == size) { "AudioRecord read $read bytes, expected $size" }
                            soundLevelMeter.processNewChunk(this.toShortArray())
                        }
                    }

                    AudioFormat.ENCODING_PCM_FLOAT -> {
                        FloatArray(params.chunkSize / Float.SIZE_BYTES).apply {
                            val read = audioRecord.read(
                                this,
                                0,
                                this.size,
                                AudioRecord.READ_BLOCKING
                            )
                            check(read >= 0) { "AudioRecord returned error code ($read)" }
                            check(read == size) { "AudioRecord read $read floats, expected $size" }
                            soundLevelMeter.processNewChunk(this)
                        }.toByteArray()
                    }

                    else -> error("Unsupported encoding")
                }
                val chunk = PcmChunk(
                    data = pcmChunk,
                    audioFormat = params.audioFormat,
                    firstFrameIndex = nextFrameIndex,
                    anchorInstant = startAnchor,
                )
                nextFrameIndex += frameCount
                emit(Result.success(chunk))
                yield()
            }
        } finally {
            audioRecordRef?.release()
            Log.d(TAG, "AudioRecord released")
        }
    }
        .catch { cause ->
            Log.e(TAG, "Error during audio recording", cause)
            emit(Result.failure(cause))
        }
        .shareIn(
            scope = CoroutineScope(AudioRecordDispatcher + SupervisorJob()),
            started = SharingStarted.WhileSubscribed(RECORDER_SHARING_TIMEOUT_MS),
            replay = 0
        )


    // Returns a record that is already recording, or null if none of the preferred sources works
    private fun startPreferredMicrophoneRecord(config: SoundSourceConfig, bufferSize: Int): AudioRecord? {
        for (recorderSource in PREFERRED_MICROPHONE_SOURCES) {
            var audioRecord: AudioRecord? = null
            try {
                audioRecord = createAudioRecord(config, bufferSize, recorderSource)
                audioRecord.startRecording()
                if (audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    Log.d(TAG, "Using microphone audio source $recorderSource")
                    return audioRecord
                }
            } catch (e: Exception) {
                Log.w(TAG, "Microphone audio source $recorderSource is not available", e)
            }
            audioRecord?.release()
        }
        return null
    }

    // The recorder source is only used for microphone recording
    @SuppressLint("MissingPermission")
    private fun createAudioRecord(
        config: SoundSourceConfig,
        bufferSize: Int,
        recorderSource: Int,
    ): AudioRecord {
        val audioRecordBuilder = AudioRecord.Builder()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioRecordBuilder.setContext(appContext)
        }
        if (mediaProjection == null) {
            audioRecordBuilder.setAudioSource(recorderSource)
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                audioRecordBuilder.setAudioPlaybackCaptureConfig(captureConfig)
            } else {
                error("AudioPlaybackCapture API is available on Android 10+")
            }
        }
        return audioRecordBuilder
            .setAudioFormat(config.audioFormat)
            .setBufferSizeInBytes(bufferSize)
            .build()
    }

    companion object {
        // The default source runs noise suppression and gain control on many devices. They are
        // tuned for speech and treat background music as noise, so prefer the source that
        // requires both to be off while keeping the usual microphone gain
        private val PREFERRED_MICROPHONE_SOURCES = listOf(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        private const val DEFAULT_AUDIO_SOURCE = MediaRecorder.AudioSource.MIC
        private const val RECORDER_SHARING_TIMEOUT_MS = 0L
    }
}
