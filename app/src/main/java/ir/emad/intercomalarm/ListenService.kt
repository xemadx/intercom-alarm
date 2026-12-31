package ir.emad.intercomalarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock

class ListenService : Service() {
    companion object {
        const val ACTION_STOP = "ir.emad.intercomalarm.STOP"
        const val ACTION_STOP_ALARM = "ir.emad.intercomalarm.STOP_ALARM"
        /**
         * v1.3 double-alarm fix. The ONLY alarm sound is AlarmPlayer's siren.
         * The notification must be silent. The old "alarm" channel was created
         * by an earlier version WITH the system default sound, and Android
         * never lets an app change an existing channel's sound — so calling
         * createNotificationChannel("alarm", …setSound(null)) in v1.2 changed
         * nothing, and ~0.5 s after the alarm screen opened the heads-up
         * notification dinged on top of the siren (alarm ×2). Fix: delete the
         * old channel and post on a brand-new silent channel id.
         */
        const val ALARM_CHANNEL_ID = "alarm_silent_v3"
        const val LEGACY_ALARM_CHANNEL_ID = "alarm"
        const val NOTIFICATION_SILENT = true
        @Volatile var running = false
        @Volatile var lastDb = -96.0
        @Volatile var lastHit = false
        @Volatile var activeMicName = ""
        var onStateChanged: (() -> Unit)? = null
        @Volatile private var instance: ListenService? = null

        /**
         * THE one stop path (v1.2). Alarm-screen button, notification action
         * and auto-timeout all call this: silence + vibration off, alarm
         * notification cancelled, detector re-armed after a short grace so
         * the NEXT ring alarms again. Works even if listening is off
         * (test alarm).
         */
        fun stopAlarm(ctx: Context) {
            AlarmPlayer.stop(ctx)
            try {
                ctx.getSystemService(NotificationManager::class.java)?.cancel(2)
            } catch (_: Exception) {}
            instance?.onAlarmStopped()
        }
    }

    /** Alarm state truth: gated detection + re-arm on stop. */
    private val gate = AlarmGate()
    @Volatile private var pendingRearm = false

    private fun onAlarmStopped() {
        gate.stop(SystemClock.elapsedRealtime())
        pendingRearm = true // listening thread clears detector hits/cooldown
    }

    private var recorder: AudioRecord? = null
    private var thread: Thread? = null
    @Volatile private var active = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopAll(); return START_NOT_STICKY }
            ACTION_STOP_ALARM -> { stopAlarm(this); return START_STICKY }
        }
        if (!running) startListening()
        return START_STICKY
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("listen_silent_v3", "شنود آیفون", NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null); enableVibration(false); setShowBadge(false)
        })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, ListenService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, "listen_silent_v3")
            .setContentTitle("آیفون‌یار در حال شنود است 🎧")
            .setContentText("صدا فقط روی همین گوشی پردازش می‌شود")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_media_pause, "توقف", stop)
            .setOngoing(true)
            .build()
    }

    private fun startListening() {
        instance = this
        gate.reset(); pendingRearm = false
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(1, notification())

        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "intercom:listen").apply { acquire() }

        val sr = FrameAnalyzer.SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, sr * 2))
        } catch (e: SecurityException) { stopAll(); return }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { stopAll(); return }
        recorder = rec
        // pick the mic the user chose (Bluetooth headset taped under the
        // intercom, wired headset, or phone mic) and route SCO if needed
        val resolved = MicDevices.resolve(this, Prefs.getMicSource(this))
        activeMicName = resolved.displayName
        val btRouted = MicDevices.startBluetoothRoute(this, resolved.device)
        MicDevices.applyPreferred(rec, resolved.device)
        active = true; running = true
        onStateChanged?.invoke()

        thread = Thread {
            if (btRouted) SystemClock.sleep(1500) // SCO takes a moment to connect
            try { rec.startRecording() } catch (_: Exception) {}
            val frame = ShortArray(1024) // 64ms
            var detector = newDetector()
            var cfgCheck = 0L
            while (active) {
                val n = rec.read(frame, 0, frame.size)
                if (n <= 0) continue
                val now = SystemClock.elapsedRealtime()
                if (now - cfgCheck > 1000) { cfgCheck = now; detector.config = config() }
                if (!gate.canDetect(now)) {
                    // Alarm sounding (or short grace after stop): do NOT feed
                    // the detector — the mic hears our own siren and v1.1
                    // re-fired it, so «قطع آلارم» appeared to do nothing.
                    lastDb = FrameAnalyzer.rmsDb(frame, n)
                    lastHit = false
                    continue
                }
                if (pendingRearm) { pendingRearm = false; detector.rearm() }
                val fired = detector.feed(frame, n, now)
                lastDb = detector.lastDb
                lastHit = detector.isHit(frame, n)
                if (fired) triggerAlarm()
            }
        }.apply { isDaemon = true; start() }
    }

    private fun config() = DetectorConfig(
        sensitivity = Prefs.getSensitivity(this),
        profile = Prefs.getProfile(this)
    )
    private fun newDetector() = RingDetector(config())

    private fun triggerAlarm() {
        if (!gate.tryFire(SystemClock.elapsedRealtime())) return
        AlarmPlayer.start(this, Prefs.getVibrate(this))
        val gen = AlarmPlayer.generation
        val nm = getSystemService(NotificationManager::class.java)
        // remove the legacy channel that still carries the default ding
        try { nm.deleteNotificationChannel(LEGACY_ALARM_CHANNEL_ID) } catch (_: Exception) {}
        nm.createNotificationChannel(NotificationChannel(ALARM_CHANNEL_ID, "آلارم آیفون", NotificationManager.IMPORTANCE_HIGH).apply {
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            enableVibration(false) // vibration is owned by AlarmPlayer so stop always cancels it
            setSound(null, null)   // silent: AlarmPlayer is the one sound source
            setShowBadge(false)
        })
        val alarmIntent = Intent(this, AlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val full = PendingIntent.getActivity(this, 2, alarmIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // notification «قطع آلارم» action -> same stop path as the button
        val stopPi = PendingIntent.getService(this, 3,
            Intent(this, ListenService::class.java).setAction(ACTION_STOP_ALARM),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notif = Notification.Builder(this, ALARM_CHANNEL_ID)
            .setContentTitle("🔔 آیفون زنگ خورد!")
            .setContentText("یکی دم دره — برای قطع آلارم بزن")
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .addAction(android.R.drawable.ic_media_pause, "قطع آلارم ✋", stopPi)
            .setAutoCancel(true)
            // belt and braces: no sound, no vibration, alert only once —
            // the siren from AlarmPlayer is the single alarm sound.
            // (Notification.Builder has no setSilent; silent channel +
            // null sound/vibrate + no defaults is the native equivalent.)
            .setSound(null)
            .setVibrate(null)
            .setDefaults(0)
            .setOnlyAlertOnce(true)
            .build()
        nm.notify(2, notif)
        // also try direct launch (works when app recently used / permission granted)
        try { startActivity(alarmIntent) } catch (_: Exception) {}
        // auto-stop after configured duration — generation-checked so a
        // stale timeout can never kill a NEWER alarm, and routed through
        // stopAlarm so detection re-arms for the next ring.
        val sec = Prefs.getAlarmSec(this)
        Thread {
            SystemClock.sleep(sec * 1000L)
            if (AlarmPlayer.playing && AlarmPlayer.generation == gen) stopAlarm(this)
        }.apply { isDaemon = true; start() }
    }

    private fun stopAll() {
        active = false; running = false
        if (instance === this) instance = null
        gate.reset()
        activeMicName = ""
        AlarmPlayer.stop(this)
        MicDevices.stopBluetoothRoute(this)
        try { recorder?.stop(); recorder?.release() } catch (_: Exception) {}
        recorder = null
        try { wakeLock?.release() } catch (_: Exception) {}
        onStateChanged?.invoke()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        active = false; running = false
        if (instance === this) instance = null
        gate.reset()
        AlarmPlayer.stop(this) // tone + vibration never outlive the service
        MicDevices.stopBluetoothRoute(this)
        try { recorder?.stop(); recorder?.release() } catch (_: Exception) {}
        try { wakeLock?.release() } catch (_: Exception) {}
        onStateChanged?.invoke()
        super.onDestroy()
    }
}
