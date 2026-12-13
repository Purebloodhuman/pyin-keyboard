package org.pyin.keyboard

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean

internal class OfflineSpeech(private val context: Context) {
    class Capture {
        val stop = AtomicBoolean()
        val cancel = AtomicBoolean()
    }

    @SuppressLint("MissingPermission")
    fun recognize(capture: Capture, processing: () -> Unit): String? {
        val frame = ShortArray(320)
        val utterance = Utterance()
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minBuffer > 0)
        val recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, 1280))
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            if (capture.cancel.get()) return null
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            while (!utterance.complete && !capture.stop.get() && !capture.cancel.get()) {
                val count = recorder.read(frame, 0, minOf(frame.size, utterance.remaining))
                check(count >= 0)
                if (count > 0) utterance.append(frame, count)
            }
        } finally {
            try {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
            } finally {
                recorder.release()
            }
        }
        if (capture.cancel.get()) return null
        val samples = utterance.samplesForTranscription() ?: return null
        processing()
        return transcribe(samples)
    }

    internal class Utterance {
        private val samples = FloatArray(20 * rate)
        private var size = 0
        private var voiced = 0
        private var lastVoice = 0
        private var strongestFramePower = 0.0

        val remaining: Int get() = samples.size - size
        val complete: Boolean
            get() = remaining == 0 || if (voiced >= rate * 8 / 100) {
                size - lastVoice >= rate * 4
            } else {
                size >= rate * 8
            }

        fun append(frame: ShortArray, count: Int) {
            var squared = 0.0
            for (index in 0 until count) {
                val sample = frame[index] / 32768f
                samples[size++] = sample
                squared += sample * sample
            }
            val power = squared / count
            strongestFramePower = maxOf(power, strongestFramePower)
            if (power >= 0.003 * 0.003) {
                voiced += count
                lastVoice = size
            }
        }

        fun samplesForTranscription(): FloatArray? {
            if (size < rate * 45 / 100 || strongestFramePower < 0.001 * 0.001) return null
            // A quiet word at the end may not trip voice detection. Preserve the entire recording.
            return samples.copyOf(size)
        }
    }

    fun transcribe(samples: FloatArray): String {
        val model = File(context.noBackupFilesDir, "freococo-e5041e67.onnx")
        if (!model.exists()) {
            val temporary = File.createTempFile("freococo-", ".part", context.noBackupFilesDir)
            try {
                context.assets.open("freococo.onnx").use { input ->
                    temporary.outputStream().use { input.copyTo(it) }
                }
                check(temporary.renameTo(model) || model.exists())
            } finally {
                temporary.delete()
            }
        }
        val vocab = context.assets.open("vocab.json").bufferedReader().use { JSONObject(it.readText()) }
        val words = vocab.keys().asSequence().associateBy { vocab.getInt(it).toLong() }
        val env = OrtEnvironment.getEnvironment()
        val frames = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setMemoryPatternOptimization(false)
            env.createSession(model.absolutePath, options).use { session ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(samples), longArrayOf(1, samples.size.toLong())).use { input ->
                    session.run(mapOf("audio" to input), setOf("ids")).use { result ->
                        val buffer = (result[0] as OnnxTensor).longBuffer
                        LongArray(buffer.remaining()).also { buffer.get(it) }
                    }
                }
            }
        }
        return buildString {
            var previous = -1L
            for (frame in frames) {
                if (frame != previous && frame != 0L) append(if (frame == 1L) "\uFFFD" else words.getValue(frame))
                previous = frame
            }
        }.trim()
    }

    companion object { const val rate = 16000 }
}
