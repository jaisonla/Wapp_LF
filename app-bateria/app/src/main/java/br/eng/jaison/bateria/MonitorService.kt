package br.eng.jaison.bateria

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/**
 * Fica rodando com uma notificação fixa para saber na hora quando o carregador é ligado ou tirado
 * e quando a bateria passa abaixo do limite. O Android não entrega esses avisos a apps fechados.
 */
class MonitorService : Service() {
    private val fila = Executors.newSingleThreadExecutor()

    private val receptor = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED -> mandar("tomada_conectada")
                Intent.ACTION_POWER_DISCONNECTED -> mandar("tomada_desconectada")
                Intent.ACTION_BATTERY_CHANGED -> conferirLimite()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        criarCanal(this)
        ServiceCompat.startForeground(
            this, 1, notificacao(this),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        )
        val filtro = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        ContextCompat.registerReceiver(this, receptor, filtro, ContextCompat.RECEIVER_EXPORTED)
        Bateria.agendar(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        runCatching { unregisterReceiver(receptor) }
        fila.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun mandar(motivo: String) {
        fila.execute { runCatching { Envio.enviar(applicationContext, motivo) } }
    }

    /** Manda uma leitura extra quando a bateria cai abaixo do limite fora da tomada (uma vez por descida). */
    private fun conferirLimite() {
        val cfg = Config(this)
        val l = Bateria.ler(this)
        if (l.nivel < cfg.limite && !l.carregando) {
            if (!cfg.avisouLimite) {
                cfg.avisouLimite = true
                mandar("abaixo_limite")
            }
        } else if (l.carregando || l.nivel >= cfg.limite) {
            cfg.avisouLimite = false
        }
    }

    companion object {
        private const val CANAL = "monitor"

        fun iniciar(ctx: Context) {
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, MonitorService::class.java)) }
        }

        fun parar(ctx: Context) {
            ctx.stopService(Intent(ctx, MonitorService::class.java))
        }

        private fun criarCanal(ctx: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val canal = NotificationChannel(CANAL, "Monitor da bateria", NotificationManager.IMPORTANCE_LOW)
                canal.setShowBadge(false)
                ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(canal)
            }
        }

        private fun notificacao(ctx: Context): Notification {
            val abrir = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            return NotificationCompat.Builder(ctx, CANAL)
                .setSmallIcon(R.drawable.ic_bateria)
                .setContentTitle("Bateria do Robô")
                .setContentText("Avisando o robô sobre carregador e bateria baixa")
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(abrir)
                .build()
        }
    }
}
