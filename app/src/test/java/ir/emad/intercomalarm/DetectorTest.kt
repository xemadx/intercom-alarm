package ir.emad.intercomalarm

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class DetectorTest {
    private fun sine(freq: Double, amp: Double, n: Int = 1024, sr: Int = 16000): ShortArray =
        ShortArray(n) { (amp * 32767 * sin(2 * PI * freq * it / sr)).toInt().toShort() }

    private fun noise(amp: Double, n: Int = 1024, seed: Int = 1): ShortArray {
        val r = Random(seed)
        return ShortArray(n) { ((r.nextDouble() * 2 - 1) * amp * 32767).toInt().toShort() }
    }

    @Test fun silenceIsQuiet() {
        assertTrue(FrameAnalyzer.rmsDb(ShortArray(1024)) < -90)
    }

    @Test fun loudSineLevel() {
        val db = FrameAnalyzer.rmsDb(sine(1000.0, 0.5))
        assertTrue("db=$db", db in -10.0..-8.0)
    }

    @Test fun dominantFreqFindsTone() {
        val f = FrameAnalyzer.dominantFreq(sine(1320.0, 0.6), 1024)
        assertTrue("f=$f", f in 1250.0..1400.0)
    }

    @Test fun bandRatioHighForToneLowForNoise() {
        assertTrue(FrameAnalyzer.bandRatio(sine(1000.0, 0.6), 1024, 1000.0) > 0.8)
        assertTrue(FrameAnalyzer.bandRatio(noise(0.6), 1024, 1000.0) < 0.1)
    }

    @Test fun thresholdModeDetectsSustainedLoud() {
        val d = RingDetector(DetectorConfig(sensitivity = 60))
        var fired = false
        for (i in 0 until 20) if (d.feed(sine(900.0, 0.4), 1024, i * 64L)) fired = true
        assertTrue(fired)
    }

    @Test fun shortClickDoesNotFire() {
        val d = RingDetector(DetectorConfig(sensitivity = 60))
        var fired = false
        if (d.feed(sine(900.0, 0.9), 1024, 0)) fired = true
        for (i in 1 until 30) if (d.feed(ShortArray(1024), 1024, i * 64L)) fired = true
        assertFalse(fired)
    }

    @Test fun quietSoundDoesNotFire() {
        val d = RingDetector(DetectorConfig(sensitivity = 60))
        var fired = false
        for (i in 0 until 30) if (d.feed(sine(900.0, 0.001), 1024, i * 64L)) fired = true
        assertFalse(fired)
    }

    @Test fun calibratedModeRejectsWrongFreqNoise() {
        val d = RingDetector(DetectorConfig(sensitivity = 80, ringFreqHz = 1320.0))
        var fired = false
        for (i in 0 until 30) if (d.feed(noise(0.7, seed = i), 1024, i * 64L)) fired = true
        assertFalse("broadband noise must not fire calibrated detector", fired)
    }

    @Test fun calibratedModeDetectsRingTone() {
        val d = RingDetector(DetectorConfig(sensitivity = 60, ringFreqHz = 1320.0))
        var fired = false
        for (i in 0 until 20) if (d.feed(sine(1320.0, 0.25), 1024, i * 64L)) fired = true
        assertTrue(fired)
    }

    @Test fun cooldownPreventsRefire() {
        val d = RingDetector(DetectorConfig(sensitivity = 60, cooldownMs = 30_000))
        var count = 0
        for (i in 0 until 100) if (d.feed(sine(900.0, 0.4), 1024, i * 64L)) count++
        assertEquals(1, count)
    }
}
