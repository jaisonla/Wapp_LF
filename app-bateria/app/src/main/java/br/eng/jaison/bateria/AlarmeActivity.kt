package br.eng.jaison.bateria

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Tela por cima de tudo enquanto o alarme toca, com o botão Parar. */
class AlarmeActivity : Activity() {
    private val h = Handler(Looper.getMainLooper())
    private val conferir = object : Runnable {
        override fun run() {
            if (!MonitorService.tocando) finish() else h.postDelayed(this, 1500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val d = resources.displayMetrics.density
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#B71C1C"))
            setPadding((24 * d).toInt(), (24 * d).toInt(), (24 * d).toInt(), (24 * d).toInt())
        }
        col.addView(TextView(this).apply {
            text = "🪫"; textSize = 72f; gravity = Gravity.CENTER
        })
        col.addView(TextView(this).apply {
            text = "Bateria do Robô"; textSize = 28f; setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
        })
        col.addView(TextView(this).apply {
            text = MonitorService.mensagemAlarme.ifBlank { "Alarme da bateria" }
            textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(0, (16 * d).toInt(), 0, (32 * d).toInt())
        })
        col.addView(Button(this).apply {
            text = "PARAR"; textSize = 26f
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (90 * d).toInt())
            setOnClickListener {
                MonitorService.comando(this@AlarmeActivity, MonitorService.ACAO_PARAR)
                finish()
            }
        })
        setContentView(col)
    }

    override fun onResume() { super.onResume(); h.postDelayed(conferir, 1500) }
    override fun onPause() { h.removeCallbacks(conferir); super.onPause() }
}
