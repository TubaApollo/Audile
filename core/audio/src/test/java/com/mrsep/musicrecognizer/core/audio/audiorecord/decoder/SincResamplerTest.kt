package com.mrsep.musicrecognizer.core.audio.audiorecord.decoder

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class SincResamplerTest {

    @Test
    fun `output length follows the sample rate ratio`() {
        assertEquals(16_000, SincResampler.resample(ShortArray(48_000), 1, 48_000, 16_000).size)
        assertEquals(16_000, SincResampler.resample(ShortArray(44_100), 1, 44_100, 16_000).size)
        assertEquals(32_000, SincResampler.resample(ShortArray(16_000), 1, 16_000, 32_000).size)
        assertEquals(0, SincResampler.resample(ShortArray(0), 1, 48_000, 16_000).size)
    }

    @Test
    fun `tones in the kept band pass unchanged`() {
        for (inputRate in INPUT_RATES) {
            for (frequency in intArrayOf(300, 1_000, 3_000, 5_500)) {
                val level = resampledLevelDb(frequency, inputRate, OUTPUT_RATE)
                assertEquals("$frequency Hz at $inputRate Hz", 0.0, level, 0.1)
            }
        }
    }

    @Test
    fun `tones above the new Nyquist frequency are removed`() {
        for (inputRate in INPUT_RATES) {
            for (frequency in intArrayOf(9_000, 10_500, 12_000, 15_000, 20_000)) {
                val level = resampledLevelDb(frequency, inputRate, OUTPUT_RATE)
                assertTrue("$frequency Hz at $inputRate Hz leaves $level dB", level < -70.0)
            }
        }
    }

    @Test
    fun `tone frequency is preserved`() {
        for (inputRate in INPUT_RATES) {
            val output = SincResampler.resample(tone(1_000, inputRate, 1.0), 1, inputRate, OUTPUT_RATE)
            var crossings = 0
            for (i in 1 until output.size) {
                if ((output[i - 1] < 0) != (output[i] < 0)) crossings++
            }
            // A 1 kHz tone changes its sign 2000 times per second
            assertEquals("at $inputRate Hz", 2_000.0, crossings.toDouble(), 4.0)
        }
    }

    @Test
    fun `upsampling keeps the tone`() {
        assertEquals(0.0, resampledLevelDb(1_000, 16_000, 48_000), 0.1)
    }

    @Test
    fun `channels are processed independently`() {
        val left = tone(1_000, 48_000, 0.25)
        val interleaved = ShortArray(left.size * 2) { i -> if (i % 2 == 0) left[i / 2] else 0 }
        val output = SincResampler.resample(interleaved, 2, 48_000, OUTPUT_RATE)
        val expectedLeft = SincResampler.resample(left, 1, 48_000, OUTPUT_RATE)
        assertEquals(expectedLeft.size * 2, output.size)
        assertArrayEquals(expectedLeft, ShortArray(expectedLeft.size) { i -> output[i * 2] })
        assertTrue(output.filterIndexed { i, _ -> i % 2 == 1 }.all { it == 0.toShort() })
    }

    @Test
    fun `same sample rate returns a copy`() {
        val input = tone(1_000, OUTPUT_RATE, 0.1)
        assertArrayEquals(input, SincResampler.resample(input, 1, OUTPUT_RATE, OUTPUT_RATE))
    }

    @Test
    fun `odd ratios are reported as unsupported`() {
        assertTrue(SincResampler.isSupported(48_000, 16_000))
        assertTrue(SincResampler.isSupported(44_100, 16_000))
        assertTrue(SincResampler.isSupported(22_050, 16_000))
        assertFalse(SincResampler.isSupported(16_000, 44_101))
        assertFalse(SincResampler.isSupported(0, 16_000))
    }

    private fun resampledLevelDb(frequency: Int, inputRate: Int, outputRate: Int): Double {
        val output = SincResampler.resample(tone(frequency, inputRate, 0.5), 1, inputRate, outputRate)
        // Skip the edges, where the filter runs over the bounds of the signal
        val from = output.size / 8
        val until = output.size - from
        var energy = 0.0
        for (i in from until until) energy += output[i].toDouble() * output[i]
        val rms = sqrt(energy / (until - from))
        return 20 * log10(maxOf(rms, 1e-9) / (AMPLITUDE / sqrt(2.0)))
    }

    private fun tone(frequency: Int, sampleRate: Int, seconds: Double): ShortArray {
        return ShortArray((sampleRate * seconds).toInt()) { i ->
            (AMPLITUDE * sin(2 * PI * frequency * i / sampleRate)).roundToInt().toShort()
        }
    }

    companion object {
        private const val OUTPUT_RATE = 16_000
        private const val AMPLITUDE = 10_000.0
        private val INPUT_RATES = intArrayOf(48_000, 44_100, 96_000)
    }
}
