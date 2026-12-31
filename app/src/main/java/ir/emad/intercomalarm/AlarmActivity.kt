package ir.emad.intercomalarm

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

class AlarmActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#4A0E14"), Color.parseColor("#0B1E3D"))
            )
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(32), dp(32), dp(32), dp(32))
        }
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.app_icon)
            layoutParams = LinearLayout.LayoutParams(dp(150), dp(150)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; setMargins(0, 0, 0, dp(18))
            }
            contentDescription = "آیفون زنگ خورد"
        }
        root.addView(icon)
        // gentle pulse so it's obvious at a glance (user-triggered alarm screen)
        ObjectAnimator.ofPropertyValuesHolder(
            icon,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.08f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.08f)
        ).apply {
            duration = 450; repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE; start()
        }
        root.addView(TextView(this).apply {
            text = "🔔 آیفون زنگ خورد!"
            textSize = 38f; setTextColor(Color.parseColor("#FFBE51"))
            setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "یکی دم دره عماد"
            textSize = 22f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(40))
        })
        root.addView(Button(this).apply {
            text = "قطع آلارم ✋"
            textSize = 28f
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#D32F2F"))
            }
            setTextColor(Color.WHITE)
            minHeight = dp(84)
            setPadding(dp(48), dp(24), dp(48), dp(24))
            layoutParams = LinearLayout.LayoutParams(-1, -2)
            setOnClickListener { stopAndFinish() }
        })
        setContentView(root)
        // If the alarm was stopped elsewhere (notification action / timeout)
        // or this is a stale stacked instance, close instead of showing a
        // dead «قطع آلارم» screen over the real one.
        val handler = Handler(Looper.getMainLooper())
        handler.post(object : Runnable {
            override fun run() {
                if (!AlarmPlayer.playing) { finish(); return }
                handler.postDelayed(this, 400)
            }
        })
    }

    private fun stopAndFinish() {
        // Same single stop path as notification action and timeout:
        // silence + vibration off NOW, detector re-armed for the next ring.
        ListenService.stopAlarm(this)
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        stopAndFinish()
    }
}
