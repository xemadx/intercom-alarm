package ir.emad.intercomalarm

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.PI
import kotlin.math.sin

/**
 * Loud generated siren (no assets) on alarm stream + vibration.
 *
 * Vibration fix (v1.1): v1.0 used an infinitely repeating waveform
 * (repeat index 0) and relied on a single cancel() from whichever context
 * stopped the alarm — in practice the vibration kept going after stopping.
 * Now each buzz is a finite one-shot re-issued by a loop thread only while
 * [playing] is true, and stop() cancels the exact Vibrator instance that was
 * used plus the system default and legacy service, repeatedly. Even if a
 * cancel were missed, a buzz ends by itself within 600 ms.
 */
object AlarmPlayer {
    @Volatile private var tracks: List<AudioTrack> = emptyList()
    @Volatile private var thread: Thread? = null
    @Volatile private var vibThread: Thread? = null
    @Volatile private var vibrator: Vibrator? = null
    @Volatile var playing = false; private set
    /** Incremented on every start; stale timeouts/writers check it. */
    @Volatile var generation = 0; private set

    private fun defaultVibrator(ctx: Context): Vibrator? = try {
        if (Build.VERSION.SDK_INT >= 31)
            (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else @Suppress("DEPRECATION") ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    } catch (_: Exception) { null }

    @Suppress("DEPRECATION")
    private fun legacyVibrator(ctx: Context): Vibrator? = try {
        ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    } catch (_: Exception) { null }

    /** Single playback instance: synchronized + already-playing dedupe, so a
     *  second trigger (activity + notification + detector) can never stack
     *  a second siren on top of the first. */
    @Synchronized fun start(ctx: Context, vibrate: Boolean) {
        if (playing) return
        playing = true
        val gen = ++generation
        val appCtx = ctx.applicationContext
        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        am.setStreamVolume(AudioManager.STREAM_ALARM, max, 0)
        val sr = 44100
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        fun makeTrack(): AudioTrack = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(sr)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(minBuf, sr))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        // User-chosen alarm output: phone loudspeaker (default), Bluetooth
        // headset, or both (one track per device). Bluetooth absent -> speaker.
        val outputChoice = Prefs.getAlarmOutput(appCtx)
        val devices: List<AudioDeviceInfo?> = try {
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.isSink }
            val idxs = SpeakerChoice.chooseOutputs(outputs.map { it.type }, outputChoice)
            if (idxs.isEmpty()) listOf(null) else idxs.map { outputs[it] }
        } catch (_: Exception) { listOf(null) }
        val made = devices.map { dev ->
            makeTrack().also { t ->
                try {
                    if (dev != null && Build.VERSION.SDK_INT >= 23) t.preferredDevice = dev
                } catch (_: Exception) {}
                t.play()
            }
        }
        tracks = made
        try {
            @Suppress("DEPRECATION") am.isSpeakerphoneOn =
                outputChoice != AlarmOutput.BLUETOOTH
        } catch (_: Exception) {}
        thread = Thread {
            val chunk = ShortArray(sr / 10)
            var phase = 0.0
            var tick = 0
            // Non-blocking writes + generation check: a writer blocked in a
            // blocking write() could keep feeding the track after the stop
            // tap, making «قطع آلارم» look broken. Now stop is immediate.
            while (playing && gen == generation) {
                val freq = if ((tick / 4) % 2 == 0) 880.0 else 1320.0
                for (i in chunk.indices) {
                    phase += 2 * PI * freq / sr
                    chunk[i] = (sin(phase) * 0.95 * 32767).toInt().toShort()
                }
                tick++
                var wrote = 0
                for (t in made) {
                    try {
                        val w = t.write(chunk, 0, chunk.size, AudioTrack.WRITE_NON_BLOCKING)
                        if (w > 0) wrote = maxOf(wrote, w)
                    } catch (_: Exception) {}
                }
                if (wrote == 0) {
                    try { Thread.sleep(40) } catch (_: InterruptedException) { break }
                }
            }
        }.apply { isDaemon = true; start() }

        if (vibrate) {
            val vib = defaultVibrator(appCtx)
            vibrator = vib
            if (vib != null) {
                vibThread = Thread {
                    while (playing && gen == generation) {
                        try {
                            vib.vibrate(VibrationEffect.createOneShot(600, VibrationEffect.DEFAULT_AMPLITUDE))
                        } catch (_: Exception) { break }
                        try { Thread.sleep(850) } catch (_: InterruptedException) { break }
                    }
                }.apply { isDaemon = true; start() }
            }
        }
    }

    /** Stops tone AND vibration immediately, from any caller/context. Idempotent. */
    @Synchronized fun stop(ctx: Context) {
        playing = false
        vibThread?.interrupt(); vibThread = null
        thread?.interrupt(); thread = null
        // cancel every handle we might have vibrated through
        try { vibrator?.cancel() } catch (_: Exception) {}
        vibrator = null
        val appCtx = ctx.applicationContext
        try { defaultVibrator(appCtx)?.cancel() } catch (_: Exception) {}
        try { legacyVibrator(appCtx)?.cancel() } catch (_: Exception) {}
        // Silence synchronously (pause+flush), release off the caller's
        // thread so the stop tap never blocks on AudioTrack teardown.
        val old = tracks
        tracks = emptyList()
        for (t in old) {
            try { t.pause(); t.flush() } catch (_: Exception) {}
        }
        Thread {
            for (t in old) {
                try { t.stop() } catch (_: Exception) {}
                try { t.release() } catch (_: Exception) {}
            }
        }.apply { isDaemon = true; start() }
        try {
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            @Suppress("DEPRECATION") am.isSpeakerphoneOn = false
        } catch (_: Exception) {}
        // belt and braces: cancel again shortly after, in case a buzz was
        // being issued concurrently with the stop tap
        Thread {
            for (delay in longArrayOf(120, 350)) {
                try { Thread.sleep(delay) } catch (_: InterruptedException) { return@Thread }
                if (!playing) {
                    try { defaultVibrator(appCtx)?.cancel() } catch (_: Exception) {}
                    try { legacyVibrator(appCtx)?.cancel() } catch (_: Exception) {}
                }
            }
        }.apply { isDaemon = true; start() }
    }
}
