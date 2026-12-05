package com.mrsep.musicrecognizer.core.audio.audiorecord.decoder

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sample rate converter built on a Kaiser-windowed sinc low-pass filter.
 *
 * Interpolating between neighbouring samples does not remove the content above the new Nyquist
 * frequency, so on downsampling it is folded back into the kept band, where it shows up as
 * spurious spectral peaks. At an integer ratio such as 48 kHz -> 16 kHz linear interpolation even
 * degenerates to dropping samples. This converter filters that content out before decimation.
 *
 * Operates on interleaved 16-bit PCM.
 */
internal object SincResampler {

    fun isSupported(inputSampleRate: Int, outputSampleRate: Int): Boolean {
        if (inputSampleRate <= 0 || outputSampleRate <= 0) return false
        val phaseCount = outputSampleRate / gcd(inputSampleRate, outputSampleRate)
        return phaseCount <= MAX_PHASE_COUNT
    }

    fun resample(
        input: ShortArray,
        channelCount: Int,
        inputSampleRate: Int,
        outputSampleRate: Int,
    ): ShortArray {
        require(channelCount > 0) { "Channel count must be positive" }
        require(isSupported(inputSampleRate, outputSampleRate)) {
            "Unsupported sample rate conversion: $inputSampleRate -> $outputSampleRate"
        }
        if (inputSampleRate == outputSampleRate) return input.copyOf()

        // An output frame n is located at n * inputStep / phaseCount input frames
        val divisor = gcd(inputSampleRate, outputSampleRate)
        val phaseCount = outputSampleRate / divisor
        val inputStep = inputSampleRate / divisor

        // Cutoff relative to the input Nyquist frequency
        val cutoff = min(1.0, outputSampleRate.toDouble() / inputSampleRate) * ROLLOFF
        val halfWidth = ZERO_CROSSINGS / cutoff
        val halfTapCount = ceil(halfWidth).toInt()
        val tapCount = halfTapCount * 2
        val coefficients = createCoefficients(phaseCount, tapCount, halfTapCount, cutoff, halfWidth)

        val inputFrames = input.size / channelCount
        val outputFrames = (inputFrames.toLong() * phaseCount / inputStep).toInt()
        val output = ShortArray(outputFrames * channelCount)

        for (frame in 0 until outputFrames) {
            val position = frame.toLong() * inputStep
            val firstInputFrame = (position / phaseCount).toInt() - halfTapCount + 1
            val coefficientOffset = (position % phaseCount).toInt() * tapCount
            // The input is treated as silence outside its bounds
            val tapFrom = maxOf(0, -firstInputFrame)
            val tapUntil = minOf(tapCount, inputFrames - firstInputFrame)
            for (channel in 0 until channelCount) {
                var sum = 0f
                var inputIndex = (firstInputFrame + tapFrom) * channelCount + channel
                for (tap in tapFrom until tapUntil) {
                    sum += coefficients[coefficientOffset + tap] * input[inputIndex]
                    inputIndex += channelCount
                }
                output[frame * channelCount + channel] = sum.roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
            }
        }
        return output
    }

    // One row of filter taps per fractional position of an output frame between two input frames
    private fun createCoefficients(
        phaseCount: Int,
        tapCount: Int,
        halfTapCount: Int,
        cutoff: Double,
        halfWidth: Double,
    ): FloatArray {
        val coefficients = FloatArray(phaseCount * tapCount)
        val phaseTaps = DoubleArray(tapCount)
        val windowNorm = besselI0(KAISER_BETA)
        for (phase in 0 until phaseCount) {
            val fraction = phase.toDouble() / phaseCount
            var sum = 0.0
            for (tap in 0 until tapCount) {
                // Distance from the output frame to the input frame of this tap
                val distance = fraction - (tap - halfTapCount + 1)
                val windowPosition = distance / halfWidth
                val value = if (abs(windowPosition) >= 1.0) {
                    0.0
                } else {
                    val window = besselI0(
                        KAISER_BETA * sqrt(1.0 - windowPosition * windowPosition)
                    ) / windowNorm
                    sinc(cutoff * distance) * window
                }
                phaseTaps[tap] = value
                sum += value
            }
            // Unity gain at DC for each phase
            for (tap in 0 until tapCount) {
                coefficients[phase * tapCount + tap] = (phaseTaps[tap] / sum).toFloat()
            }
        }
        return coefficients
    }

    private fun sinc(x: Double): Double {
        if (abs(x) < 1e-9) return 1.0
        val argument = PI * x
        return sin(argument) / argument
    }

    // Zeroth-order modified Bessel function of the first kind
    private fun besselI0(x: Double): Double {
        var sum = 1.0
        var term = 1.0
        var k = 1
        while (true) {
            term *= (x / 2.0) / k
            val squared = term * term
            sum += squared
            if (squared < 1e-14 * sum) return sum
            k++
        }
    }

    private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    // Filter half-width in zero crossings of the sinc
    private const val ZERO_CROSSINGS = 16

    // Keeps the transition band just below the new Nyquist frequency
    private const val ROLLOFF = 0.92

    // About 85 dB of stopband attenuation
    private const val KAISER_BETA = 8.6

    // Covers every common sample rate pair; odd ratios beyond that are left to the caller
    private const val MAX_PHASE_COUNT = 1024
}
