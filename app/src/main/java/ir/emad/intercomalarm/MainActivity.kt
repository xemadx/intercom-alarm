package ir.emad.intercomalarm

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    // palette from the app icon: navy / teal / gold
    private val navy = Color.parseColor("#0B1E3D")
    private val navyCard = Color.parseColor("#13294F")
    private val teal = Color.parseColor("#0FA3A3")
    private val gold = Color.parseColor("#FFBE51")
    private val ink = Color.parseColor("#F2F6FC")
    private val muted = Color.parseColor("#A9BCD6")
    private val danger = Color.parseColor("#D32F2F")
    private val green = Color.parseColor("#1E9E6A")

    private lateinit var status: TextView
    private lateinit var statusDot: TextView
    private lateinit var level: ProgressBar
    private lateinit var levelText: TextView
    private lateinit var toggleBtn: Button
    private lateinit var calibText: TextView
    private lateinit var learnBtn: Button
    private lateinit var micText: TextView
    private val micChips = mutableMapOf<MicSource, Button>()
    private val outputChips = mutableMapOf<AlarmOutput, Button>()
    private var dotAnim: ObjectAnimator? = null
    @Volatile private var learning = false
    @Volatile private var learnCancelled = false
    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            if (!learning) {
                val db = ListenService.lastDb
                level.progress = ((db + 70) / 70 * 100).toInt().coerceIn(0, 100)
                levelText.text = if (ListenService.running)
                    "سطح صدا: ${db.toInt()} dB" + if (ListenService.lastHit) "  ⚠️ شبیه زنگه!" else ""
                else "شنود خاموشه"
            }
            if (::micText.isInitialized && ListenService.running && ListenService.activeMicName.isNotEmpty())
                micText.text = "میکروفون فعال: ${ListenService.activeMicName}"
            refreshToggle()
            handler.postDelayed(this, 200)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(bg: Int, radiusDp: Int = 18, stroke: Int? = null) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(bg)
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun tv(text: String, size: Float = 16f, color: Int = ink, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setLineSpacing(0f, 1.25f)
        }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(navyCard, 22, Color.parseColor("#1E3A66"))
        setPadding(dp(20), dp(18), dp(20), dp(18))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(8)) }
    }

    private fun bigBtn(text: String, bg: Int, fg: Int = Color.WHITE) = Button(this).apply {
        this.text = text; textSize = 19f
        setTypeface(typeface, Typeface.BOLD)
        background = rounded(bg, 16)
        setTextColor(fg)
        minHeight = dp(60)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(4)) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val migrated = Prefs.migrateOldCalibration(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#0E2A52"), navy)
            )
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(20), dp(24), dp(20), dp(28))
        }

        // ---- header with app icon ----
        root.addView(ImageView(this).apply {
            setImageResource(R.drawable.app_icon)
            layoutParams = LinearLayout.LayoutParams(dp(104), dp(104)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, 0, 0, dp(6))
            }
            contentDescription = "آیفون‌یار"
        })
        root.addView(tv("آیفون‌یار", 32f, gold, bold = true).apply { gravity = Gravity.CENTER })
        root.addView(tv("گوشی رو نزدیک آیفون بذار و شنود رو روشن کن؛\nوقتی زنگ خورد، آلارم بلند می‌زنه تا از دستش ندی.",
            15f, muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(8)) })

        // ---- listening card ----
        val listenCard = card()
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = tv("●", 18f, muted)
        status = tv("", 18f, ink, bold = true).apply { setPadding(dp(8), 0, 0, 0) }
        statusRow.addView(statusDot); statusRow.addView(status)
        listenCard.addView(statusRow)
        level = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = ColorStateList.valueOf(teal)
            progressBackgroundTintList = ColorStateList.valueOf(Color.parseColor("#24406E"))
            layoutParams = LinearLayout.LayoutParams(-1, dp(14)).apply { setMargins(0, dp(14), 0, dp(4)) }
        }
        listenCard.addView(level)
        levelText = tv("", 14f, muted)
        listenCard.addView(levelText)
        toggleBtn = bigBtn("شروع شنود 🎧", green)
        toggleBtn.setOnClickListener { toggleListen() }
        listenCard.addView(toggleBtn)
        listenCard.addView(tv("🎤 میکروفون شنود", 16f, gold, bold = true).apply {
            setPadding(0, dp(14), 0, dp(2))
        })
        listenCard.addView(tv("هندزفری بلوتوثی رو زیر آیفون بچسبون و اینجا «بلوتوثی» رو انتخاب کن؛ " +
            "صدای زنگ از میکروفون هندزفری به گوشی می‌رسه؛ خروجی آلارم رو پایین تو تنظیمات انتخاب کن (پیش‌فرض: بلندگوی گوشی).", 13f, muted))
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, dp(2)) }
        }
        for (src in MicSource.values()) {
            val chip = Button(this).apply {
                text = when (src) {
                    MicSource.AUTO -> "خودکار"
                    MicSource.PHONE -> "گوشی"
                    MicSource.BLUETOOTH -> "بلوتوثی 🎧"
                    MicSource.WIRED -> "سیمی"
                }
                textSize = 14f; minHeight = dp(48)
                setPadding(dp(6), dp(8), dp(6), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), 0, dp(3), 0) }
                setOnClickListener { selectMic(src) }
            }
            micChips[src] = chip
            chipRow.addView(chip)
        }
        listenCard.addView(chipRow)
        micText = tv("", 14f, muted)
        listenCard.addView(micText)
        root.addView(listenCard)

        // ---- learn card ----
        val learnCard = card()
        learnCard.addView(tv("🎯 یاد دادن صدای زنگ آیفون", 19f, gold, bold = true))
        calibText = tv("", 15f, muted).apply { setPadding(0, dp(6), 0, dp(4)) }
        learnCard.addView(calibText)
        learnBtn = bigBtn("یاد بگیر — الان آیفون رو می‌زنم", teal, Color.parseColor("#04222B"))
        learnBtn.setOnClickListener { if (learning) learnCancelled = true else calibrate() }
        learnCard.addView(learnBtn)
        learnCard.addView(bigBtn("حذف یادگیری (فقط بلندی صدا)", Color.parseColor("#24406E"), muted).apply {
            textSize = 15f; minHeight = dp(48)
            setOnClickListener {
                Prefs.clearCalibration(this@MainActivity); refreshCalib()
                Toast.makeText(this@MainActivity, "یادگیری حذف شد", Toast.LENGTH_SHORT).show()
            }
        })
        root.addView(learnCard)

        // ---- settings card ----
        val setCard = card()
        setCard.addView(tv("⚙️ تنظیمات", 19f, gold, bold = true))
        val sensLabel = tv("", 16f).apply { setPadding(0, dp(12), 0, 0) }
        fun sensText(p: Int) = "حساسیت: $p" +
            if (p > 80) " (زیاد — آلارم اشتباه بیشتر)" else if (p < 30) " (کم — فقط زنگ بلند)" else ""
        sensLabel.text = sensText(Prefs.getSensitivity(this))
        setCard.addView(sensLabel)
        setCard.addView(SeekBar(this).apply {
            max = 100; progress = Prefs.getSensitivity(this@MainActivity)
            progressTintList = ColorStateList.valueOf(gold)
            thumbTintList = ColorStateList.valueOf(gold)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    Prefs.setSensitivity(this@MainActivity, p); sensLabel.text = sensText(p)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        val alarmLabel = tv("مدت آلارم: ${Prefs.getAlarmSec(this)} ثانیه", 16f)
            .apply { setPadding(0, dp(10), 0, 0) }
        setCard.addView(alarmLabel)
        setCard.addView(SeekBar(this).apply {
            max = 110; progress = Prefs.getAlarmSec(this@MainActivity) - 10
            progressTintList = ColorStateList.valueOf(gold)
            thumbTintList = ColorStateList.valueOf(gold)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    Prefs.setAlarmSec(this@MainActivity, p + 10)
                    alarmLabel.text = "مدت آلارم: ${p + 10} ثانیه"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        setCard.addView(tv("🔊 خروجی صدای آلارم", 16f).apply { setPadding(0, dp(14), 0, dp(2)) })
        val outRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, dp(2)) }
        }
        for (out in AlarmOutput.values()) {
            val chip = Button(this).apply {
                text = SpeakerChoice.label(out)
                textSize = 14f; minHeight = dp(48)
                setPadding(dp(6), dp(8), dp(6), dp(8))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), 0, dp(3), 0) }
                setOnClickListener {
                    Prefs.setAlarmOutput(this@MainActivity, out); refreshOutputChips()
                }
            }
            outputChips[out] = chip
            outRow.addView(chip)
        }
        setCard.addView(outRow)
        setCard.addView(Switch(this).apply {
            text = "ویبره هنگام آلارم"; textSize = 16f; setTextColor(ink)
            isChecked = Prefs.getVibrate(this@MainActivity)
            setOnCheckedChangeListener { _, v -> Prefs.setVibrate(this@MainActivity, v) }
            setPadding(0, dp(14), 0, dp(4))
            minHeight = dp(48)
        })
        root.addView(setCard)

        root.addView(bigBtn("تست آلارم 🔊", gold, Color.parseColor("#3A2703")).apply {
            setOnClickListener {
                AlarmPlayer.start(this@MainActivity, Prefs.getVibrate(this@MainActivity))
                startActivity(Intent(this@MainActivity, AlarmActivity::class.java))
            }
        })
        root.addView(tv(
            "🔒 بدون اینترنت و ردیابی؛ صدا فقط روی همین گوشی پردازش می‌شه و ذخیره نمی‌شه.\n" +
            "🔋 شنود مداوم باتری می‌خوره؛ گوشی نزدیک آیفون رو به شارژر وصل کن.",
            13f, muted).apply { setPadding(dp(4), dp(14), dp(4), 0) })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(navy); addView(root)
        })
        refreshCalib(migrated); refreshToggle(); refreshMicChips(); refreshOutputChips()
        ListenService.onStateChanged = { runOnUiThread { refreshToggle() } }
    }

    private fun refreshCalib(migrated: Boolean = false) {
        val p = Prefs.getProfile(this)
        calibText.text = when {
            p != null -> "✅ صدای زنگت رو یاد گرفته (حدود ${p.dominantFreqHz.toInt()} هرتز، " +
                "کیفیت: ${p.qualityLabel}) — فقط همون صدا آلارم می‌زنه، نه هر صدای بلندی." +
                if (p.quality == 0) " اگه خواستی دقیق‌تر بشه، گوشی رو نزدیک‌تر آیفون بذار و دوباره یاد بده." else ""
            migrated -> "⚠️ یادگیری قبلی اشتباه بود و حذف شد. یک بار دیگه «یاد بگیر» رو بزن " +
                "و وقتی گفت، آیفون رو بزن تا دقیقاً همون صدا رو یاد بگیره."
            else -> "هنوز یاد نگرفته — الان فقط با بلندی صدا تشخیص می‌ده و ممکنه اشتباه آلارم بزنه. " +
                "یادش بده تا دقیق بشه."
        }
    }

    private fun refreshToggle() {
        if (!::toggleBtn.isInitialized) return
        if (ListenService.running) {
            toggleBtn.text = "توقف شنود ⏹"
            toggleBtn.background = rounded(danger, 16)
            status.text = "در حال شنود… صفحه رو خاموش کنی هم کار می‌کنه"
            statusDot.setTextColor(green)
            if (dotAnim == null) {
                dotAnim = ObjectAnimator.ofFloat(statusDot, "alpha", 1f, 0.25f).apply {
                    duration = 700; repeatCount = ValueAnimator.INFINITE
                    repeatMode = ValueAnimator.REVERSE
                    interpolator = AccelerateDecelerateInterpolator(); start()
                }
            }
        } else {
            toggleBtn.text = "شروع شنود 🎧"
            toggleBtn.background = rounded(green, 16)
            status.text = "شنود خاموشه"
            statusDot.setTextColor(muted)
            dotAnim?.cancel(); dotAnim = null; statusDot.alpha = 1f
        }
    }

    private fun selectMic(src: MicSource) {
        Prefs.setMicSource(this, src)
        if ((src == MicSource.BLUETOOTH || src == MicSource.AUTO) && Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 12)
        }
        refreshMicChips()
        if (ListenService.running)
            Toast.makeText(this, "شنود رو متوقف و دوباره شروع کن تا میکروفون عوض بشه", Toast.LENGTH_LONG).show()
    }

    private fun refreshMicChips() {
        val current = Prefs.getMicSource(this)
        for ((src, chip) in micChips) {
            val selected = src == current
            chip.background = rounded(if (selected) gold else Color.parseColor("#24406E"), 14)
            chip.setTextColor(if (selected) Color.parseColor("#3A2703") else muted)
            chip.setTypeface(chip.typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
        if (!ListenService.running) {
            val resolved = MicDevices.resolve(this, current)
            micText.text = if (resolved.fellBack) resolved.displayName
                else "میکروفون انتخاب‌شده: ${resolved.displayName}"
        }
    }

    private fun refreshOutputChips() {
        val current = Prefs.getAlarmOutput(this)
        for ((out, chip) in outputChips) {
            val selected = out == current
            chip.background = rounded(if (selected) gold else Color.parseColor("#24406E"), 14)
            chip.setTextColor(if (selected) Color.parseColor("#3A2703") else muted)
            chip.setTypeface(chip.typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    private fun toggleListen() {
        if (ListenService.running) {
            startService(Intent(this, ListenService::class.java).setAction(ListenService.ACTION_STOP))
            return
        }
        if (learning) {
            Toast.makeText(this, "اول یادگیری تموم بشه", Toast.LENGTH_SHORT).show(); return
        }
        val need = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isNotEmpty()) { requestPermissions(need.toTypedArray(), 10); return }
        startListen()
    }

    private fun startListen() {
        val i = Intent(this, ListenService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        Toast.makeText(this, "شنود شروع شد 🎧", Toast.LENGTH_SHORT).show()
    }

    override fun onRequestPermissionsResult(req: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(req, perms, res)
        if (req == 10) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startListen()
            else Toast.makeText(this, "بدون اجازه‌ی میکروفون نمی‌تونه گوش بده", Toast.LENGTH_LONG).show()
        }
        if (req == 12) refreshMicChips()
        if (req == 11 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            calibrate()
    }

    /**
     * Learn flow with clear states:
     *  1) 1.5 s ambient baseline («ساکت…») — so room sound is never learned;
     *  2) up to 10 s waiting for the ring with countdown + live level;
     *  3) success only on a loud, sustained, consistent ring fingerprint,
     *     otherwise a clear failure message and the old state is kept.
     */
    private fun calibrate() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 11); return
        }
        if (ListenService.running) {
            Toast.makeText(this, "اول شنود رو متوقف کن، بعد یاد بده", Toast.LENGTH_LONG).show(); return
        }
        learning = true; learnCancelled = false
        learnBtn.text = "لغو یادگیری ✋"
        learnBtn.background = rounded(danger, 16)
        calibText.text = "🎧 ۱) ساکت باش… دارم صدای محیط رو می‌سنجم"

        Thread {
            val sr = FrameAnalyzer.SAMPLE_RATE
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, sr * 2))
            var profile: RingProfile? = null
            var peakDb = -96.0
            val resolved = MicDevices.resolve(this@MainActivity, Prefs.getMicSource(this@MainActivity))
            val btRouted = MicDevices.startBluetoothRoute(this@MainActivity, resolved.device)
            MicDevices.applyPreferred(rec, resolved.device)
            try {
                if (btRouted) {
                    runOnUiThread { calibText.text = "🎧 در حال وصل شدن به میکروفون بلوتوثی…" }
                    Thread.sleep(1500)
                }
                rec.startRecording()
                // phase 1: ambient baseline
                val baseDbs = mutableListOf<Double>()
                val baseEnd = System.currentTimeMillis() + 1500
                while (System.currentTimeMillis() < baseEnd && !learnCancelled) {
                    val f = ShortArray(1024); val n = rec.read(f, 0, f.size)
                    if (n > 0) {
                        val db = FrameAnalyzer.rmsDb(f, n); baseDbs.add(db)
                        runOnUiThread {
                            level.progress = ((db + 70) / 70 * 100).toInt().coerceIn(0, 100)
                            levelText.text = "صدای محیط: ${db.toInt()} dB"
                        }
                    }
                }
                // lower quartile, not median: if the ring (or a noise) starts
                // during the baseline phase it must not inflate the baseline
                // and make the real ring look "too weak" by comparison
                val baseline = if (baseDbs.isEmpty()) -55.0
                    else baseDbs.sorted()[baseDbs.size / 4]
                // phase 2: wait for the ring
                val frames = mutableListOf<ShortArray>()
                val ringEnd = System.currentTimeMillis() + 10_000
                var lastShownSec = -1
                while (System.currentTimeMillis() < ringEnd && !learnCancelled) {
                    val f = ShortArray(1024); val n = rec.read(f, 0, f.size)
                    if (n <= 0) continue
                    frames.add(f.copyOf(n))
                    val db = FrameAnalyzer.rmsDb(f, n)
                    if (db > peakDb) peakDb = db
                    val remainSec = ((ringEnd - System.currentTimeMillis()) / 1000).toInt() + 1
                    if (remainSec != lastShownSec || db > baseline + 3) {
                        lastShownSec = remainSec
                        val hearing = db > baseline + 3
                        // halfway with nothing heard yet: guide, don't fail —
                        // still listening, user can move closer and ring again
                        // without restarting the whole flow
                        val tooQuiet = remainSec <= 5 && peakDb < baseline + 4
                        runOnUiThread {
                            level.progress = ((db + 70) / 70 * 100).toInt().coerceIn(0, 100)
                            levelText.text = "سطح صدا: ${db.toInt()} dB"
                            calibText.text = when {
                                hearing -> "🔔 دارم می‌شنومش… ادامه بده!"
                                tooQuiet -> "🔉 صداش ضعیفه… گوشی یا هندزفری رو نزدیک‌تر آیفون بذار " +
                                    "و دوباره زنگ بزن ($remainSec ثانیه وقت داری)"
                                else -> "🎧 ۲) الان آیفون رو بزن! ($remainSec ثانیه وقت داری)"
                            }
                        }
                    }
                    // enough ring captured? finish early on a decent profile;
                    // a weak one keeps collecting to the end, then is saved
                    // anyway (ضعیف ولی ذخیره شد) instead of rejected
                    if (frames.size >= 12 && frames.size % 4 == 0) {
                        val candidate = RingProfile.learn(frames, baseline)
                        if (candidate != null && candidate.quality >= 1) {
                            profile = candidate; break
                        }
                    }
                }
                if (profile == null && !learnCancelled) profile = RingProfile.learn(frames, baseline)
            } catch (_: Exception) {
            } finally {
                try { rec.stop(); rec.release() } catch (_: Exception) {}
                MicDevices.stopBluetoothRoute(this@MainActivity)
            }
            val result = profile
            runOnUiThread {
                learning = false
                learnBtn.text = "یاد بگیر — الان آیفون رو می‌زنم"
                learnBtn.background = rounded(teal, 16)
                when {
                    learnCancelled -> refreshCalib()
                    result != null -> {
                        Prefs.setProfile(this, result)
                        refreshCalib()
                        Toast.makeText(this,
                            "یاد گرفت ✅ (کیفیت: ${result.qualityLabel})", Toast.LENGTH_LONG).show()
                    }
                    else -> calibText.text =
                        "❌ اصلاً صدای زنگی شنیده نشد. (بلندترین صدا: ${peakDb.toInt()} dB) " +
                        "گوشی یا هندزفری رو بچسبون نزدیک آیفون و دوباره «یاد بگیر» رو بزن؛ " +
                        "وقتی گفت «الان بزن»، زنگ رو بزن و نگه دار."
                }
            }
        }.start()
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(ticker) }
}
