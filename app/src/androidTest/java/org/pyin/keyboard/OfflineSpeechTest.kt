package org.pyin.keyboard

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

class OfflineSpeechTest : Instrumentation() {
    private var translation = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        translation = arguments?.getString("translation") == "true"
        start()
    }

    override fun onStart() {
        val result = runCatching {
            if (translation) {
                val result = OfflineTranslation(targetContext).translate("နေကောင်းလား", AtomicBoolean())
                check(result.any { it in 'a'..'z' || it in 'A'..'Z' })
                "Offline translation completed: $result"
            } else {
                decodeReferenceClip()
                "Reference clip decoded to Burmese. Both phrases survived a pause."
            }
        }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("stream", result.fold({ "$it\n" },
                { "Offline test failed: ${it.message}\n" }))
        })
    }

    private fun decodeReferenceClip() {
        val sample = context.assets.open("freococo-example.pcm").use { it.readBytes() }
        val pcm = ByteBuffer.wrap(sample).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val audio = ShortArray(pcm.remaining()).also { pcm.get(it) }
        val recognizer = OfflineSpeech(targetContext)
        val single = recognizer.transcribe(FloatArray(audio.size) { audio[it] / 32768f })
        val firstPhraseLength = single.count { it in 'က'..'အ' }
        check(firstPhraseLength >= 4) { "Expected Burmese words in the transcript" }

        val utterance = OfflineSpeech.Utterance()
        fun appendInFrames(samples: ShortArray) {
            for (offset in samples.indices step 320) {
                check(!utterance.complete) { "Recording ended before the second phrase" }
                val frame = samples.copyOfRange(offset, minOf(samples.size, offset + 320))
                utterance.append(frame, frame.size)
            }
        }
        appendInFrames(audio)
        appendInFrames(ShortArray(OfflineSpeech.rate * 24 / 10))
        appendInFrames(ShortArray(audio.size) { (audio[it] * .45).toInt().toShort() })
        val both = recognizer.transcribe(checkNotNull(utterance.samplesForTranscription()))
        check(both.count { it in 'က'..'အ' } >= firstPhraseLength * 3 / 2) {
            "Expected substantially more Burmese text after the second phrase"
        }
    }
}
