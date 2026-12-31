package ir.emad.intercomalarm

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

class DetectorTest {
    private fun sine(freq: Double, amp: Double, n: Int = 1024, sr: Int = 16000): ShortArray =
        ShortArray(n) { (amp * 32767 * sin(2 * PI * freq * it / sr)).toInt().toShort() }

    private fun twoTone(f1: Double, f2: Double, amp: Double, n: Int = 1024): ShortArray =
        ShortArray(n) {
            (amp * 32767 * (0.6 * sin(2 * PI * f1 * it / 16000) +
                0.4 * sin(2 * PI * f2 * it / 16000))).toInt().toShort()
        }

    private fun noise(amp: Double, n: Int = 1024, seed: Int = 1): ShortArray {
        val r = Random(seed)
        return ShortArray(n) { ((r.nextDouble() * 2 - 1) * amp * 32767).toInt().toShort() }
    }

    private fun frames(gen: (Int) -> ShortArray, count: Int = 30) = (0 until count).map(gen)

    @Test fun silenceIsQuiet() {
        assertTrue(FrameAnalyzer.rmsDb(ShortArray(1024)) < -90)
    }

    @Test fun loudSineLevel() {
        val db = FrameAnalyzer.rmsDb(sine(1000.0, 0.5))
        assertTrue("db=$db", db in -10.0..-8.0)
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

    @Test fun cooldownPreventsRefire() {
        val d = RingDetector(DetectorConfig(sensitivity = 60, cooldownMs = 30_000))
        var count = 0
        for (i in 0 until 100) if (d.feed(sine(900.0, 0.4), 1024, i * 64L)) count++
        assertEquals(1, count)
    }

    // ---- v1.1 learning: exactly what it heard, ambient rejected ----

    @Test fun learnRejectsAmbientRoomSound() {
        // v1.0 bug: room ambience ~-43 dB "learned" as ~499 Hz.
        // Quiet 499 Hz tone at about -43 dB over a -45 dB baseline must fail.
        val ambient = frames({ sine(499.0, 0.01) })
        assertNull(RingProfile.learn(ambient, baselineDb = -45.0))
    }

    @Test fun learnRejectsSilence() {
        assertNull(RingProfile.learn(frames({ ShortArray(1024) }), baselineDb = -55.0))
    }

    // ---- v1.3 forgiving learning: quiet/short/SCO rings must learn ----

    @Test fun learnAcceptsQuietRing() {
        // ~-49 dB ring over -55 baseline: v1.2 rejected this as «ضعیفه»
        val p = RingProfile.learn(frames({ sine(1200.0, 0.005) }), baselineDb = -55.0)
        assertNotNull("quiet ring must learn", p)
        assertTrue("quality=${p!!.quality}", p.quality >= 1)
    }

    @Test fun learnAcceptsShortRingAsWeak() {
        // only ~0.26 s of ring, then silence: saved as weak, not rejected
        val blip = frames({ if (it < 4) sine(1200.0, 0.6) else ShortArray(1024) })
        val p = RingProfile.learn(blip, baselineDb = -55.0)
        assertNotNull("short ring must be saved", p)
        assertEquals(0, p!!.quality)
        assertEquals("ضعیف ولی ذخیره شد", p.qualityLabel)
    }

    @Test fun learnRejectsClick() {
        val click = frames({ if (it < 2) sine(1200.0, 0.9) else ShortArray(1024) })
        assertNull(RingProfile.learn(click, baselineDb = -55.0))
    }

    @Test fun learnAcceptsScoBandlimitedQuietRing() {
        // Bluetooth SCO: narrowband (fundamental + weak harmonic), quiet,
        // with mic hiss — the exact case that kept failing on the real phone
        val sco = frames({ i ->
            val r = Random(100 + i)
            ShortArray(1024) {
                (32767 * (0.015 * sin(2 * PI * 1200.0 * it / 16000) +
                    0.006 * sin(2 * PI * 2400.0 * it / 16000) +
                    (r.nextDouble() * 2 - 1) * 0.003)).toInt().toShort()
            }
        })
        val p = RingProfile.learn(sco, baselineDb = -52.0)
        assertNotNull("SCO ring must learn (peak would be ~-39 dB)", p)
        // and detection with that profile fires on the same quiet SCO ring
        val d = RingDetector(DetectorConfig(sensitivity = 60, profile = p))
        var fired = false
        for (i in 0 until 20) if (d.feed(sco[i % sco.size], 1024, i * 64L)) fired = true
        assertTrue("learned SCO ring must be detected", fired)
    }

    @Test fun weakProfileStillDetectsItsRingNotAmbient() {
        val quiet = frames({ sine(1200.0, 0.005) }) // ~-49 dB
        val p = RingProfile.learn(quiet, baselineDb = -55.0)!!
        val d = RingDetector(DetectorConfig(sensitivity = 60, profile = p))
        var fired = false
        for (i in 0 until 20) if (d.feed(sine(1200.0, 0.005), 1024, i * 64L)) fired = true
        assertTrue("ring at learned loudness must fire", fired)
        val d2 = RingDetector(DetectorConfig(sensitivity = 60, profile = p))
        var fired2 = false
        for (i in 0 until 30) if (d2.feed(sine(1200.0, 0.001), 1024, 100_000 + i * 64L)) fired2 = true
        assertFalse("ambient-level sound must not fire", fired2)
    }

    @Test fun qualityEncodeDecodeAndV2Compat() {
        val p = RingProfile.learn(frames({ if (it < 4) sine(1200.0, 0.6) else ShortArray(1024) }),
            baselineDb = -55.0)!!
        val q = RingProfile.decode(p.encode())
        assertNotNull(q); assertEquals(p.quality, q!!.quality)
        // v1.2-encoded profile (v2 format) still decodes, quality defaults good
        val v2 = "v2|-12.0|-52.0|880.0|" + p.bands.joinToString(",") { "%.5f".format(it) }
        val old = RingProfile.decode(v2)
        assertNotNull(old); assertEquals(2, old!!.quality)
    }

    @Test fun learnRejectsLoudNoise() {
        val n = frames({ noise(0.7, seed = it) })
        assertNull("broadband noise is not a ring fingerprint", RingProfile.learn(n, baselineDb = -55.0))
    }

    @Test fun learnAcceptsLoudSustainedRing() {
        val ring = frames({ twoTone(880.0, 1760.0, 0.55) })
        val p = RingProfile.learn(ring, baselineDb = -52.0)
        assertNotNull(p)
        assertTrue("peak=${p!!.peakDb}", p.peakDb > -20)
    }

    @Test fun profileMatchesSameRingRejectsOthers() {
        val p = RingProfile.learn(frames({ twoTone(880.0, 1760.0, 0.55) }), baselineDb = -52.0)!!
        val d = RingDetector(DetectorConfig(sensitivity = 60, profile = p))
        // same ring, a bit quieter -> fires
        var fired = false
        for (i in 0 until 20) if (d.feed(twoTone(880.0, 1760.0, 0.3), 1024, i * 64L)) fired = true
        assertTrue("same ring must fire", fired)
        // wrong-frequency loud tone -> no fire
        val d2 = RingDetector(DetectorConfig(sensitivity = 60, profile = p))
        var fired2 = false
        for (i in 0 until 30) if (d2.feed(sine(499.0, 0.6), 1024, 100_000 + i * 64L)) fired2 = true
        assertFalse("wrong freq must not fire (sim=${d2.lastSimilarity})", fired2)
        // loud broadband noise -> no fire
        val d3 = RingDetector(DetectorConfig(sensitivity = 60, profile = p))
        var fired3 = false
        for (i in 0 until 30) if (d3.feed(noise(0.7, seed = i), 1024, 200_000 + i * 64L)) fired3 = true
        assertFalse("noise must not fire (sim=${d3.lastSimilarity})", fired3)
        // ambient-level same-ish sound -> no fire (too quiet vs baseline)
        val d4 = RingDetector(DetectorConfig(sensitivity = 60, profile = p))
        var fired4 = false
        for (i in 0 until 30) if (d4.feed(twoTone(880.0, 1760.0, 0.004), 1024, 300_000 + i * 64L)) fired4 = true
        assertFalse("quiet ambience must not fire", fired4)
    }

    @Test fun profileEncodeDecodeRoundTrip() {
        val p = RingProfile.learn(frames({ sine(1320.0, 0.5) }), baselineDb = -50.0)!!
        val q = RingProfile.decode(p.encode())
        assertNotNull(q)
        assertEquals(p.peakDb, q!!.peakDb, 0.001)
        assertTrue(FrameAnalyzer.cosine(p.bands, q.bands) > 0.999)
        assertNull(RingProfile.decode(null))
        assertNull(RingProfile.decode("garbage"))
    }

    // ---- microphone source choice (Bluetooth headset under intercom) ----

    @Test fun micChoiceAutoPrefersBluetooth() {
        val types = listOf(MicChoice.TYPE_BUILTIN_MIC, MicChoice.TYPE_BLUETOOTH_SCO)
        assertEquals(1, MicChoice.choose(types, MicSource.AUTO))
        assertEquals(1, MicChoice.choose(types, MicSource.BLUETOOTH))
        assertEquals(0, MicChoice.choose(types, MicSource.PHONE))
    }

    @Test fun micChoiceBleAndWired() {
        val types = listOf(MicChoice.TYPE_BUILTIN_MIC, MicChoice.TYPE_WIRED_HEADSET)
        assertEquals(1, MicChoice.choose(types, MicSource.AUTO))
        assertEquals(1, MicChoice.choose(types, MicSource.WIRED))
        val ble = listOf(MicChoice.TYPE_BUILTIN_MIC, MicChoice.TYPE_BLE_HEADSET)
        assertEquals(1, MicChoice.choose(ble, MicSource.BLUETOOTH))
    }

    @Test fun alarmSpeakerChoicePicksLoudspeakerNotHeadset() {
        // outputs: earpiece, bluetooth headset, builtin speaker
        val types = listOf(1, 7, SpeakerChoice.TYPE_BUILTIN_SPEAKER)
        assertEquals(2, SpeakerChoice.choose(types))
        assertEquals(-1, SpeakerChoice.choose(listOf(1, 7)))
    }

    @Test fun alarmOutputChoiceSpeakerBluetoothBoth() {
        val types = listOf(1, 8, SpeakerChoice.TYPE_BUILTIN_SPEAKER) // earpiece, A2DP, speaker
        assertEquals(listOf(2), SpeakerChoice.chooseOutputs(types, AlarmOutput.SPEAKER))
        assertEquals(listOf(1), SpeakerChoice.chooseOutputs(types, AlarmOutput.BLUETOOTH))
        assertEquals(listOf(2, 1), SpeakerChoice.chooseOutputs(types, AlarmOutput.BOTH))
        // bluetooth absent -> speaker fallback, never silent
        val noBt = listOf(1, SpeakerChoice.TYPE_BUILTIN_SPEAKER)
        assertEquals(listOf(1), SpeakerChoice.chooseOutputs(noBt, AlarmOutput.BLUETOOTH))
        assertEquals(listOf(1), SpeakerChoice.chooseOutputs(noBt, AlarmOutput.BOTH))
    }

    @Test fun micChoiceMissingExplicitFallsBack() {
        val types = listOf(MicChoice.TYPE_BUILTIN_MIC)
        assertEquals(-1, MicChoice.choose(types, MicSource.BLUETOOTH))
        assertEquals(-1, MicChoice.choose(types, MicSource.WIRED))
        assertEquals(0, MicChoice.choose(types, MicSource.AUTO))
        assertEquals(-1, MicChoice.choose(emptyList(), MicSource.AUTO))
    }

    // ---- v1.2 regression: stop button + next ring must alarm again ----

    /** Mirrors ListenService loop: gate first, rearm once, then feed. */
    private class Sim(val detector: RingDetector, val gate: AlarmGate) {
        var pendingRearm = false
        var alarms = 0
        fun frame(f: ShortArray, now: Long) {
            if (!gate.canDetect(now)) return // siren/grace: detector not fed
            if (pendingRearm) { pendingRearm = false; detector.rearm() }
            if (detector.feed(f, f.size, now) && gate.tryFire(now)) alarms++
        }
        fun ring(fromMs: Long, frames: Int = 20, f: ShortArray) {
            for (i in 0 until frames) frame(f, fromMs + i * 64L)
        }
        /** The one stop path: button / notification action / timeout. */
        fun stopAlarm(now: Long) { gate.stop(now); pendingRearm = true }
    }

    @Test fun ringStopRingAlarmsAgain() {
        val sim = Sim(RingDetector(DetectorConfig(sensitivity = 60)), AlarmGate())
        val ring = sine(900.0, 0.4)
        sim.ring(0, f = ring)
        assertEquals("first ring alarms", 1, sim.alarms)
        assertTrue(sim.gate.alarming)
        // while siren plays, mic hears the siren itself: must NOT re-fire
        // (v1.1 bug: re-fire after cooldown made stop look broken)
        sim.ring(40_000, frames = 100, f = sine(880.0, 0.9))
        assertEquals("own siren must not re-fire", 1, sim.alarms)
        // user taps قطع آلارم at t=50s
        sim.stopAlarm(50_000)
        assertFalse(sim.gate.alarming)
        // immediate echo within grace: no alarm
        sim.ring(50_500, frames = 10, f = ring)
        assertEquals("grace blocks echo", 1, sim.alarms)
        // next real ring after grace: MUST alarm again (v1.1: 30s cooldown
        // was never reset, so this produced nothing)
        sim.ring(53_000, f = ring)
        assertEquals("second ring alarms again", 2, sim.alarms)
        // and a third cycle too
        sim.stopAlarm(60_000)
        sim.ring(63_000, f = ring)
        assertEquals("third ring alarms again", 3, sim.alarms)
    }

    @Test fun timeoutStopRearmsForNextRing() {
        val sim = Sim(RingDetector(DetectorConfig(sensitivity = 60)), AlarmGate())
        val ring = sine(900.0, 0.4)
        sim.ring(0, f = ring)
        assertEquals(1, sim.alarms)
        sim.stopAlarm(60_000) // auto-timeout path, same stopAlarm()
        sim.ring(63_000, f = ring)
        assertEquals("ring after timeout alarms", 2, sim.alarms)
    }

    // ---- v1.3 regression: ONE alarm sound, never alarm x2 ----

    @Test fun alarmNotificationIsSilentOnNewChannel() {
        // The legacy "alarm" channel carries the system default ding and
        // Android will not let us change it; posting there = siren + ding.
        assertTrue(ListenService.NOTIFICATION_SILENT)
        assertTrue(ListenService.ALARM_CHANNEL_ID != ListenService.LEGACY_ALARM_CHANNEL_ID)
    }

    @Test fun duplicateTriggersProduceSingleAlarm() {
        // detector + activity + notification all racing: gate fires once
        val g = AlarmGate()
        var starts = 0
        repeat(5) { if (g.tryFire(1_000L + it * 100)) starts++ }
        assertEquals("exactly one alarm start", 1, starts)
        g.stop(5_000)
        assertTrue("next ring after stop fires again", g.tryFire(8_000))
    }

    @Test fun gateStopWhenIdleStillRearms() {
        val g = AlarmGate()
        assertFalse(g.stop(1_000))
        assertFalse(g.canDetect(2_000)) // grace
        assertTrue(g.canDetect(4_000))
        assertTrue(g.tryFire(4_000))
        assertFalse("no double fire while alarming", g.tryFire(5_000))
    }
}
