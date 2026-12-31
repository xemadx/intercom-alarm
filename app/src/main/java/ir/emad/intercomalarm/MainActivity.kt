package ir.emad.intercomalarm

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var level: ProgressBar
    private lateinit var levelText: TextView
    private lateinit var toggleBtn: Button
    private lateinit var calibText: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            val db = ListenService.lastDb
            level.progress = ((db + 70) / 70 * 100).toInt().coerceIn(0, 100)
            levelText.text = if (ListenService.running)
                "سطح صدا: ${db.toInt()} dB" + if (ListenService.lastHit) "  ⚠️ صدای مشکوک به زنگ" else ""
            else "شنود خاموش است"
            refreshToggle()
            handler.postDelayed(this, 200)
        }
    }

    private fun tv(text: String, size: Float = 17f, color: String = "#EEEEEE") = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(Color.parseColor(color))
        setPadding(0, 14, 0, 6)
    }
    private fun bigBtn(text: String, bg: String) = Button(this).apply {
        this.text = text; textSize = 21f
        setBackgroundColor(Color.parseColor(bg)); setTextColor(Color.WHITE)
        setPadding(32, 36, 32, 36)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 16, 0, 8) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(44, 44, 44, 44)
        }
        root.addView(tv("🔔 آیفون‌یار", 32f).apply { gravity = Gravity.CENTER })
        root.addView(tv("گوشی یا هندزفری رو با چسب نزدیک آیفون بذار، شنود رو روشن کن؛ وقتی آیفون زنگ بخوره آلارم بلند می‌زنه.", 16f, "#BBBBBB"))
        root.addView(tv("🔒 بدون اینترنت، بدون ردیابی — صدای میکروفون هیچ‌وقت از گوشی بیرون نمی‌ره و ذخیره نمی‌شه.", 14f, "#8BC34A"))

        status = tv("", 18f, "#FFC107"); root.addView(status)
        level = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        root.addView(level)
        levelText = tv("", 15f, "#AAAAAA"); root.addView(levelText)

        toggleBtn = bigBtn("شروع شنود 🎧", "#2E7D32")
        toggleBtn.setOnClickListener { toggleListen() }
        root.addView(toggleBtn)

        root.addView(tv("🎯 یاد دادن صدای زنگ آیفون (پیشنهادی)", 19f))
        calibText = tv("", 15f, "#BBBBBB"); root.addView(calibText)
        root.addView(bigBtn("یاد بگیر: ۳ ثانیه گوش می‌دم، آیفون رو بزن", "#1565C0").apply {
            setOnClickListener { calibrate() }
        })
        root.addView(bigBtn("حذف کالیبراسیون (فقط بلندی صدا)", "#424242").apply {
            setOnClickListener {
                Prefs.setRingFreq(this@MainActivity, 0.0); refreshCalib()
                Toast.makeText(this@MainActivity, "حالت آستانه‌ای فعال شد", Toast.LENGTH_SHORT).show()
            }
        })

        root.addView(tv("حساسیت: ${Prefs.getSensitivity(this)}", 17f).also { it.tag = "sensLabel" })
        root.addView(SeekBar(this).apply {
            max = 100; progress = Prefs.getSensitivity(this@MainActivity)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    Prefs.setSensitivity(this@MainActivity, p)
                    (root.findViewWithTag<TextView>("sensLabel")).text = "حساسیت: $p" +
                        if (p > 80) " (زیاد — آلارم اشتباه بیشتر)" else if (p < 30) " (کم — فقط زنگ بلند)" else ""
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })

        root.addView(tv("مدت آلارم: ${Prefs.getAlarmSec(this)} ثانیه", 17f).also { it.tag = "alarmLabel" })
        root.addView(SeekBar(this).apply {
            max = 110; progress = Prefs.getAlarmSec(this@MainActivity) - 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    Prefs.setAlarmSec(this@MainActivity, p + 10)
                    (root.findViewWithTag<TextView>("alarmLabel")).text = "مدت آلارم: ${p + 10} ثانیه"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })

        root.addView(Switch(this).apply {
            text = "ویبره هنگام آلارم"; textSize = 17f; setTextColor(Color.WHITE)
            isChecked = Prefs.getVibrate(this@MainActivity)
            setOnCheckedChangeListener { _, v -> Prefs.setVibrate(this@MainActivity, v) }
            setPadding(0, 20, 0, 20)
        })

        root.addView(bigBtn("تست آلارم 🔊", "#6A1B9A").apply {
            setOnClickListener {
                AlarmPlayer.start(this@MainActivity, Prefs.getVibrate(this@MainActivity))
                startActivity(Intent(this@MainActivity, AlarmActivity::class.java))
            }
        })
        root.addView(tv("نکته: اگه همین گوشی نزدیک آیفون بمونه، آلارم از همین گوشی پخش می‌شه — برای حموم/دستشویی گوشی رو جایی بذار که صداش برسه، یا از گوشی قدیمی نزدیک آیفون استفاده کن. مصرف باتری شنود مداوم قابل توجهه؛ به شارژر وصلش کن.", 14f, "#999999"))

        setContentView(ScrollView(this).apply { addView(root) })
        refreshCalib(); refreshToggle()
        ListenService.onStateChanged = { runOnUiThread { refreshToggle() } }
    }

    private fun refreshCalib() {
        val f = Prefs.getRingFreq(this)
        calibText.text = if (f > 0) "✅ زنگ آیفون یاد گرفته شده: حدود ${f.toInt()} هرتز — تشخیص دقیق‌تر و آلارم اشتباه کمتر"
        else "هنوز یاد نگرفته — الان فقط با بلندی صدا تشخیص می‌ده (آلارم اشتباه بیشتر)"
    }

    private fun refreshToggle() {
        if (!::toggleBtn.isInitialized) return
        if (ListenService.running) {
            toggleBtn.text = "توقف شنود ⏹"; toggleBtn.setBackgroundColor(Color.parseColor("#B71C1C"))
            status.text = "🟢 در حال شنود… صفحه رو هم خاموش کنی کار می‌کنه"
        } else {
            toggleBtn.text = "شروع شنود 🎧"; toggleBtn.setBackgroundColor(Color.parseColor("#2E7D32"))
            status.text = "⚪ شنود خاموش است"
        }
    }

    private fun toggleListen() {
        if (ListenService.running) {
            startService(Intent(this, ListenService::class.java).setAction(ListenService.ACTION_STOP))
            return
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
    }

    private fun calibrate() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 11); return
        }
        if (ListenService.running) {
            Toast.makeText(this, "اول شنود رو متوقف کن، بعد یاد بده", Toast.LENGTH_LONG).show(); return
        }
        calibText.text = "🎧 دارم گوش می‌دم… همین الان آیفون رو بزن!"
        Thread {
            val sr = FrameAnalyzer.SAMPLE_RATE
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = AudioRecord(MediaRecorder.AudioSource.MIC, sr, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, sr * 2))
            val frames = mutableListOf<ShortArray>()
            try {
                rec.startRecording()
                val end = System.currentTimeMillis() + 3000
                while (System.currentTimeMillis() < end) {
                    val f = ShortArray(1024)
                    val n = rec.read(f, 0, f.size)
                    if (n > 0) frames.add(f.copyOf(n))
                }
            } catch (e: Exception) {
            } finally {
                try { rec.stop(); rec.release() } catch (_: Exception) {}
            }
            // loudest frames -> dominant freq median
            val loud = frames.sortedByDescending { FrameAnalyzer.rmsDb(it, it.size) }.take(8)
            val bestDb = loud.firstOrNull()?.let { FrameAnalyzer.rmsDb(it, it.size) } ?: -96.0
            runOnUiThread {
                if (bestDb < -45) {
                    calibText.text = "❌ صدای زنگی شنیده نشد (بلندترین: ${bestDb.toInt()} dB). گوشی رو نزدیک‌تر آیفون بذار و دوباره آیفون رو بزن."
                } else {
                    val freqs = loud.filter { FrameAnalyzer.rmsDb(it, it.size) > bestDb - 12 }
                        .map { FrameAnalyzer.dominantFreq(it, it.size) }.sorted()
                    val median = freqs[freqs.size / 2]
                    Prefs.setRingFreq(this, median)
                    refreshCalib()
                    Toast.makeText(this, "یاد گرفت ✅ ${median.toInt()} هرتز", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    override fun onResume() { super.onResume(); handler.post(ticker) }
    override fun onPause() { super.onPause(); handler.removeCallbacks(ticker) }
}
