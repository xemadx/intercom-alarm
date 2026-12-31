package ir.emad.intercomalarm

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/** Pure detection logic — no Android deps, unit-testable with synthetic PCM. */
object FrameAnalyzer {
    const val SAMPLE_RATE = 16000

    /** Log-spaced band centres (Hz) for the spectral profile. */
    val BAND_CENTERS: DoubleArray = DoubleArray(24) { i ->
        200.0 * (6400.0 / 200.0).pow(i / 23.0)
    }

    fun rmsDb(frame: ShortArray, length: Int = frame.size): Double {
        if (length == 0) return -96.0
        var sum = 0.0
        for (i in 0 until length) { val v = frame[i] / 32768.0; sum += v * v }
        val rms = sqrt(sum / length)
        return if (rms <= 1e-9) -96.0 else 20 * log10(rms)
    }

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

    fun bandRatio(frame: ShortArray, length: Int, freq: Double): Double {
        var sum = 0.0
        for (i in 0 until length) { val v = frame[i] / 32768.0; sum += v * v }
        val total = sum / length
        if (total <= 1e-12) return 0.0
        val band = goertzelPower(frame, length, freq) / 2.0
        return (band / total).coerceIn(0.0, 1.0)
    }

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

    /**
     * Spectral profile of one frame: fraction of tonal power in each of the
     * 24 log bands. Sums to ~1. This is the "exactly what it heard" fingerprint:
     * harmonics and timbre included, not just one dominant frequency.
     */
    fun bandVector(frame: ShortArray, length: Int): DoubleArray {
        val v = DoubleArray(BAND_CENTERS.size) { goertzelPower(frame, length, BAND_CENTERS[it]) }
        val sum = v.sum()
        if (sum <= 1e-12) return DoubleArray(BAND_CENTERS.size)
        for (i in v.indices) v[i] /= sum
        return v
    }

    fun cosine(a: DoubleArray, b: DoubleArray): Double {
        if (a.size != b.size) return 0.0
        var dot = 0.0; var na = 0.0; var nb = 0.0
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        if (na <= 1e-12 || nb <= 1e-12) return 0.0
        return (dot / (sqrt(na) * sqrt(nb))).coerceIn(0.0, 1.0)
    }
}

/** Learned ring fingerprint. v3 adds a quality grade (2=خوب 1=متوسط 0=ضعیف). */
data class RingProfile(
    val bands: DoubleArray,
    val peakDb: Double,
    val baselineDb: Double,
    val dominantFreqHz: Double,
    val quality: Int = 2
) {
    val qualityLabel: String get() = when (quality) {
        2 -> "خوب"; 1 -> "متوسط"; else -> "ضعیف ولی ذخیره شد"
    }

    fun encode(): String =
        "v3|$peakDb|$baselineDb|$dominantFreqHz|$quality|" +
            bands.joinToString(",") { "%.5f".format(it) }

    companion object {
        fun decode(s: String?): RingProfile? {
            if (s.isNullOrBlank()) return null
            return try {
                val p = s.split("|")
                when {
                    p.size == 6 && p[0] == "v3" -> {
                        val bands = p[5].split(",").map { it.toDouble() }.toDoubleArray()
                        if (bands.size != FrameAnalyzer.BAND_CENTERS.size) return null
                        RingProfile(bands, p[1].toDouble(), p[2].toDouble(),
                            p[3].toDouble(), p[4].toInt().coerceIn(0, 2))
                    }
                    p.size == 5 && p[0] == "v2" -> { // v1.1/v1.2 profiles still work
                        val bands = p[4].split(",").map { it.toDouble() }.toDoubleArray()
                        if (bands.size != FrameAnalyzer.BAND_CENTERS.size) return null
                        RingProfile(bands, p[1].toDouble(), p[2].toDouble(), p[3].toDouble(), 2)
                    }
                    else -> null
                }
            } catch (_: Exception) { null }
        }

        /**
         * Build a profile from ring-phase frames, or null if no ring was heard.
         *
         * v1.3 — forgiving learning. v1.1/v1.2 demanded a loud (≥-40 dB and
         * ≥ baseline+10), long (≥12 frames), perfectly consistent ring, so on
         * a real intercom — especially through a quiet narrowband Bluetooth
         * SCO mic — it kept saying «یاد نگرفتم، ضعیفه». Now the best captured
         * profile is accepted and graded خوب/متوسط/ضعیف instead of rejected.
         * Only pure silence, ambient-only sound (peak barely above the room
         * baseline — the v1.0 ~499 Hz bug), a 1–2 frame click, and broadband
         * noise (no tonal fingerprint) are still rejected.
         */
        fun learn(frames: List<ShortArray>, baselineDb: Double): RingProfile? {
            if (frames.isEmpty()) return null
            val dbs = frames.map { FrameAnalyzer.rmsDb(it, it.size) }
            val peak = dbs.max()
            if (peak < -62.0) return null                 // silence
            val margin = peak - baselineDb
            if (margin < 4.0) return null                  // ambient only, no ring
            // candidate ring frames: clearly above ambient, near the peak.
            // Auto-gain: everything is relative to baseline/peak, never an
            // absolute loudness bar a quiet SCO mic cannot reach.
            val candThreshold = maxOf(baselineDb + 2.5, peak - 14.0)
            val candIdx = dbs.indices.filter { dbs[it] >= candThreshold }
            if (candIdx.size < 3) return null              // click, not a ring
            // energy-weighted average fingerprint (loudest frames count most)
            val avg = DoubleArray(FrameAnalyzer.BAND_CENTERS.size)
            var wSum = 0.0
            val vectors = candIdx.map { FrameAnalyzer.bandVector(frames[it], frames[it].size) }
            for ((k, idx) in candIdx.withIndex()) {
                val w = 10.0.pow((dbs[idx] - peak) / 10.0)
                wSum += w
                for (i in avg.indices) avg[i] += vectors[k][i] * w
            }
            if (wSum <= 0) return null
            for (i in avg.indices) avg[i] /= wSum
            val sum = avg.sum(); if (sum > 0) for (i in avg.indices) avg[i] /= sum
            // tonality: a ring concentrates power in a few bands; averaged
            // broadband noise spreads it (top-3 ≈ 0.17) and is not a ring.
            val top3 = avg.sortedDescending().take(3).sum()
            if (top3 < 0.30) return null
            val consistent = vectors.count { FrameAnalyzer.cosine(it, avg) >= 0.60 }
            val consistency = consistent.toDouble() / vectors.size
            val quality = when {
                margin >= 10 && candIdx.size >= 10 && consistency >= 0.8 && top3 >= 0.60 -> 2
                margin >= 5 && candIdx.size >= 5 && top3 >= 0.45 -> 1
                else -> 0 // weak but saved — better than rejecting forever
            }
            val loudest = frames[candIdx.maxByOrNull { dbs[it] } ?: candIdx.first()]
            return RingProfile(avg, peak, baselineDb,
                FrameAnalyzer.dominantFreq(loudest, loudest.size), quality)
        }
    }

    override fun equals(other: Any?): Boolean =
        other is RingProfile && bands.contentEquals(other.bands) &&
            peakDb == other.peakDb && baselineDb == other.baselineDb
    override fun hashCode(): Int = bands.contentHashCode()
}

data class DetectorConfig(
    val sensitivity: Int = 60,
    /** Learned ring fingerprint; null = threshold-only mode. */
    val profile: RingProfile? = null,
    val requiredHits: Int = 5,
    val windowMs: Long = 1800,
    val minSpanMs: Long = 350,
    // v1.2: no long detector cooldown. The old 30 s cooldown was never reset
    // when the user stopped the alarm, so a second ring right after stopping
    // produced no alarm. Re-arming is owned by AlarmGate (short grace only).
    val cooldownMs: Long = 0
) {
    val thresholdDb: Double get() = -18.0 - (sensitivity.coerceIn(0, 100) / 100.0) * 34.0
}

class RingDetector(var config: DetectorConfig) {
    private val hitTimes = ArrayDeque<Long>()
    private var cooldownUntil = 0L
    var lastDb: Double = -96.0; private set
    var lastSimilarity: Double = 0.0; private set

    fun reset() { hitTimes.clear() }

    /** Clear all partial hits and any cooldown so the next ring can fire. */
    fun rearm() { hitTimes.clear(); cooldownUntil = 0L }

    fun isHit(frame: ShortArray, length: Int): Boolean {
        val db = FrameAnalyzer.rmsDb(frame, length)
        lastDb = db
        val p = config.profile
        return if (p != null) {
            val sim = FrameAnalyzer.cosine(FrameAnalyzer.bandVector(frame, length), p.bands)
            lastSimilarity = sim
            // v1.3: thresholds adapt to the learned profile's quality and to
            // how loud the ring actually was when learned. A quiet ring
            // learned at -49 dB through a Bluetooth mic must still be
            // detectable at -49 dB — the old absolute bar made learning and
            // detection disagree. Weaker profile -> slightly looser match.
            val simThreshold = when (p.quality) { 2 -> 0.78; 1 -> 0.72; else -> 0.65 }
            val marginNeeded = when (p.quality) { 2 -> 5.0; 1 -> 4.0; else -> 2.5 }
            val dbThreshold = maxOf(
                p.baselineDb + marginNeeded,
                minOf(config.thresholdDb - 6, p.peakDb - 8)
            )
            db >= dbThreshold && sim >= simThreshold
        } else {
            lastSimilarity = 0.0
            db >= config.thresholdDb
        }
    }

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

/**
 * Single source of truth for alarm state (v1.2 fix).
 *
 * v1.1 bugs this fixes:
 *  1. The detector kept listening while the siren played. After the 30 s
 *     cooldown expired the microphone heard the app's OWN siren, fired again
 *     and restarted the alarm — so tapping «قطع آلارم» looked like it did
 *     nothing. Now detection is gated off while alarming.
 *  2. The 30 s cooldown was never reset on stop, so the next ring produced
 *     no alarm. Now stopping (button, notification action, or timeout — all
 *     the same path) re-arms detection after a short grace period that lets
 *     the siren's echo die, and the next ring alarms again.
 */
class AlarmGate(private val graceMs: Long = 2_500) {
    @Volatile var alarming = false; private set
    @Volatile var rearmAtMs = 0L; private set

    /** True only when detection may run: not alarming and grace has passed. */
    fun canDetect(nowMs: Long): Boolean = !alarming && nowMs >= rearmAtMs

    /** Detector fired. Returns true if this call should start the alarm. */
    @Synchronized fun tryFire(nowMs: Long): Boolean {
        if (!canDetect(nowMs)) return false
        alarming = true
        return true
    }

    /**
     * Stop the alarm from ANY source (alarm-screen button, notification
     * action, auto-timeout). Returns true if an alarm was actually sounding.
     * Always re-arms: the next ring after the grace period alarms again.
     */
    @Synchronized fun stop(nowMs: Long): Boolean {
        val was = alarming
        alarming = false
        rearmAtMs = nowMs + graceMs
        return was
    }

    @Synchronized fun reset() { alarming = false; rearmAtMs = 0L }
}
