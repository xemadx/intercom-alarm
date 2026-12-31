package ir.emad.intercomalarm

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class AlarmActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#3B0A0A"))
            layoutDirection = android.view.View.LAYOUT_DIRECTION_RTL
            setPadding(48, 48, 48, 48)
        }
        root.addView(TextView(this).apply {
            text = "🔔 آیفون زنگ خورد!"
            textSize = 40f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "یکی دم دره عماد"
            textSize = 22f; setTextColor(Color.parseColor("#FFCCCC")); gravity = Gravity.CENTER
            setPadding(0, 24, 0, 64)
        })
        root.addView(Button(this).apply {
            text = "قطع آلارم ✋"
            textSize = 28f
            setBackgroundColor(Color.parseColor("#D32F2F")); setTextColor(Color.WHITE)
            setPadding(48, 48, 48, 48)
            setOnClickListener { AlarmPlayer.stop(this@AlarmActivity); finish() }
        })
        setContentView(root)
    }
}
