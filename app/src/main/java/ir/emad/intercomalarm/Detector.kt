package ir.emad.intercomalarm

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sqrt

/** Pure detection logic — no Android deps, unit-testable with synthetic PCM. */
object FrameAnalyzer {
    const val SAMPLE_RATE = 16000

    /** RMS level in dBFS (0 = full scale, silence ~ -96). */
    fun rmsDb(frame: ShortArray, length: Int = frame.size): Double {
        if (length == 0) return -96.0
        var sum = 0.0
        for (i in 0 until length) { val v = frame[i] / 32768.0; sum += v * v }
        val rms = sqrt(sum / length)
        return if (rms <= 1e-9) -96.0 else 20 * log10(rms)
    }

    /** Goertzel power at [freq] Hz, normalized 0..~1 for a pure sine at full scale. */
    fun goertzelPower(frame: ShortArray, length: Int, freq: Double, sampleRate: Int = SAMPLE_RATE): Double {
        if (length == 0) return 0.0
        val w = 2 * PI * freq / sampleRate
        val coeff = 2 * cos(w)
        var s0 = 0.0; var s1 = 0.0; var s2 = 0.0
        for (i in 0 until length) {
            s0 = frame[i] / 32768.0 + coeff * s1 - s2
            s2 = s1; s1 = s0
        }
        val power = s1 * s1 + s2 * s2 - coeff * s1 * s2
        return (4.0 * power) / (length.toDouble() * length)
    }

    /** Fraction of frame energy near [freq] (0..1). High for a tonal ring, low for noise/speech. */
    fun bandRatio(frame: ShortArray, length: Int, freq: Double): Double {
        var sum = 0.0
        for (i in 0 until length) { val v = frame[i] / 32768.0; sum += v * v }
        val total = sum / length // mean square
        if (total <= 1e-12) return 0.0
        // sine power at freq = amplitude^2/2 ; goertzelPower ~= amplitude^2
        val band = goertzelPower(frame, length, freq) / 2.0
        return (band / total).coerceIn(0.0, 1.0)
    }

    /** Dominant frequency in 300..4000 Hz by Goertzel scan (log steps + local refine). */
    fun dominantFreq(frame: ShortArray, length: Int): Double {
        var best = 0.0; var bestP = -1.0
        var f = 300.0
        while (f <= 4000.0) {
            val p = goertzelPower(frame, length, f)
            if (p > bestP) { bestP = p; best = f }
            f *= 1.03
        }
        var step = best * 0.03
        repeat(3) {
            for (cand in listOf(best - step, best + step)) {
                if (cand in 200.0..5000.0) {
                    val p = goertzelPower(frame, length, cand)
                    if (p > bestP) { bestP = p; best = cand }
                }
            }
            step /= 2
        }
        return best
    }
}

data class DetectorConfig(
    /** 0..100, higher = more sensitive (lower threshold). */
    val sensitivity: Int = 60,
    /** Calibrated ring frequency, 0 = threshold-only mode. */
    val ringFreqHz: Double = 0.0,
    val requiredHits: Int = 5,
    val windowMs: Long = 1800,
    val minSpanMs: Long = 350,
    val cooldownMs: Long = 30_000
) {
    /** dBFS threshold: sensitivity 0 -> -18 dB (only very loud), 100 -> -52 dB. */
    val thresholdDb: Double get() = -18.0 - (sensitivity.coerceIn(0, 100) / 100.0) * 34.0
}

/**
 * Stateful pattern detector. Feed frames with timestamps; returns true once
 * when a sustained ring-like pattern is seen, then cools down.
 */
class RingDetector(var config: DetectorConfig) {
    private val hitTimes = ArrayDeque<Long>()
    private var cooldownUntil = 0L
    var lastDb: Double = -96.0; private set
    var lastBandRatio: Double = 0.0; private set

    fun reset() { hitTimes.clear() }

    fun isHit(frame: ShortArray, length: Int): Boolean {
        val db = FrameAnalyzer.rmsDb(frame, length)
        lastDb = db
        return if (config.ringFreqHz > 0) {
            val ratio = FrameAnalyzer.bandRatio(frame, length, config.ringFreqHz)
            lastBandRatio = ratio
            // tonal match can be a bit quieter than plain threshold
            db >= config.thresholdDb - 6 && ratio >= 0.22
        } else {
            lastBandRatio = 0.0
            db >= config.thresholdDb
        }
    }

    /** Returns true exactly on the frame that completes the pattern. */
    fun feed(frame: ShortArray, length: Int, nowMs: Long): Boolean {
        if (nowMs < cooldownUntil) { lastDb = FrameAnalyzer.rmsDb(frame, length); return false }
        while (hitTimes.isNotEmpty() && nowMs - hitTimes.first() > config.windowMs) hitTimes.removeFirst()
        if (!isHit(frame, length)) return false
        hitTimes.addLast(nowMs)
        val span = if (hitTimes.size > 1) hitTimes.last() - hitTimes.first() else 0
        if (hitTimes.size >= config.requiredHits && span >= config.minSpanMs) {
            hitTimes.clear()
            cooldownUntil = nowMs + config.cooldownMs
            return true
        }
        return false
    }
}
