package org.pyin.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineSpeechUtteranceTest {
    @Test fun shortPauseAndQuietEndingStayInTheRecording() {
        val utterance = OfflineSpeech.Utterance()
        utterance.feed(800, 16)
        utterance.feed(0, 120)
        assertFalse(utterance.complete)
        utterance.feed(135, 34)
        utterance.feed(0, 99)
        utterance.feed(65, 3)
        val samples = checkNotNull(utterance.samplesForTranscription())
        assertEquals(272 * 320, samples.size)
        assertEquals(135 / 32768f, samples[(16 + 120) * 320], 0f)
        assertEquals(-65 / 32768f, samples.last(), 0f)
    }

    @Test fun stopsAfterPausingAndIgnoresSilentTakes() {
        val speech = OfflineSpeech.Utterance()
        speech.feed(135, 10)
        speech.feed(0, 199)
        assertFalse(speech.complete)
        speech.feed(0, 1)
        assertTrue(speech.complete)
        assertNotNull(speech.samplesForTranscription())

        val silence = OfflineSpeech.Utterance()
        silence.feed(0, 400)
        assertTrue(silence.complete)
        assertNull(silence.samplesForTranscription())
    }

    private fun OfflineSpeech.Utterance.feed(amplitude: Short, frames: Int) {
        val samples = ShortArray(320) { index -> if (index % 2 == 0) amplitude else (-amplitude).toShort() }
        repeat(frames) { append(samples, samples.size) }
    }
}
