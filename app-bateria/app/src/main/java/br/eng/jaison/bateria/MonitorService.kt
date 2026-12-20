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
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

/**
 * Fica rodando com uma notificação fixa para saber na hora quando o carregador é ligado ou tirado
 * e quando a bateria passa abaixo do limite (o Android não entrega esses avisos a apps fechados).
 * Também toca o alarme no próprio celular.
 */
class MonitorService : Service() {
    private val fila = Executors.newSingleThreadExecutor()
    private val principal = Handler(Looper.getMainLooper())

    private var player: MediaPlayer? = null
    private var volumeAntes = -1
    private var testeAtivo = false
    private val pararSozinho = Runnable { pararAlarme() }

    private val receptor = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED -> { pararAlarme(); mandar("tomada_conectada") }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    mandar("tomada_desconectada")
                    val cfg = Config(this@MonitorService)
                    if (cfg.alarme && cfg.alarmeTomada) tocarAlarme("O celular do robô saiu da tomada.")
                }
                Intent.ACTION_BATTERY_CHANGED -> conferirLimite()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        criarCanais(this)
        ServiceCompat.startForeground(
            this, NOTIF_FIXA, notificacaoFixa(this),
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACAO_PARAR -> pararAlarme()
            ACAO_TESTAR -> tocarAlarme("Teste do alarme da bateria.", teste = true)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        pararAlarme()
        runCatching { unregisterReceiver(receptor) }
        fila.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun mandar(motivo: String) {
        fila.execute { runCatching { Envio.enviar(applicationContext, motivo) } }
    }

    /** Bateria abaixo do limite fora da tomada: manda leitura (uma vez por descida) e toca o alarme (repete a cada 15 min). */
    private fun conferirLimite() {
        val cfg = Config(this)
        val l = Bateria.ler(this)
        if (l.nivel < cfg.limite && !l.carregando) {
            if (!cfg.avisouLimite) {
                cfg.avisouLimite = true
                mandar("abaixo_limite")
            }
            if (cfg.alarme && cfg.alarmeLimite && player == null &&
                System.currentTimeMillis() - ultimoAlarmeMs >= REPETIR_MS) {
                tocarAlarme("Bateria em ${l.nivel}% e fora da tomada. Coloque o celular do robô para carregar.")
            }
        } else if (l.carregando || l.nivel >= cfg.limite) {
            cfg.avisouLimite = false
            if (l.carregando && !testeAtivo) pararAlarme()
        }
    }

    /* ---------- alarme ---------- */
    private fun tocarAlarme(texto: String, teste: Boolean = false) {
        val cfg = Config(this)
        if (!teste && cfg.emSilencio()) return
        if (player != null) return
        if (!teste) ultimoAlarmeMs = System.currentTimeMillis()
        testeAtivo = teste
        mensagemAlarme = texto
        tocando = true

        // Volume do alarme no máximo enquanto toca (volta ao anterior depois)
        val am = getSystemService(AudioManager::class.java)
        runCatching {
            volumeAntes = am.getStreamVolume(AudioManager.STREAM_ALARM)
            am.setStreamVolume(AudioManager.STREAM_ALARM, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        }
        val som = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                setDataSource(this@MonitorService, som)
                isLooping = true
                prepare()
                start()
            }
        }.getOrNull()
        vibrar(true)

        getSystemService(NotificationManager::class.java).notify(NOTIF_ALARME, notificacaoAlarme(this, texto))
        principal.removeCallbacks(pararSozinho)
        principal.postDelayed(pararSozinho, if (teste) 10_000L else DURACAO_MS)
    }

    private fun pararAlarme() {
        principal.removeCallbacks(pararSozinho)
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        vibrar(false)
        if (volumeAntes >= 0) {
            runCatching { getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, volumeAntes, 0) }
            volumeAntes = -1
        }
        getSystemService(NotificationManager::class.java).cancel(NOTIF_ALARME)
        testeAtivo = false
        tocando = false
    }

    @Suppress("DEPRECATION")
    private fun vibrar(ligar: Boolean) {
        val v: Vibrator = if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator
        else getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        if (!ligar) { v.cancel(); return }
        val padrao = longArrayOf(0, 800, 600)
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createWaveform(padrao, 0))
        else v.vibrate(padrao, 0)
    }

    companion object {
        private const val CANAL_FIXO = "monitor"
        private const val CANAL_ALARME = "alarme"
        private const val NOTIF_FIXA = 1
        private const val NOTIF_ALARME = 2
        const val ACAO_PARAR = "br.eng.jaison.bateria.PARAR"
        const val ACAO_TESTAR = "br.eng.jaison.bateria.TESTAR"
        private const val DURACAO_MS = 3 * 60_000L
        private const val REPETIR_MS = 15 * 60_000L

        @Volatile var tocando = false
        @Volatile var mensagemAlarme = ""
        @Volatile private var ultimoAlarmeMs = 0L

        fun iniciar(ctx: Context) {
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, MonitorService::class.java)) }
        }

        fun parar(ctx: Context) {
            ctx.stopService(Intent(ctx, MonitorService::class.java))
        }

        fun comando(ctx: Context, acao: String) {
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, MonitorService::class.java).setAction(acao)) }
        }

        private fun criarCanais(ctx: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = ctx.getSystemService(NotificationManager::class.java)
                nm.createNotificationChannel(NotificationChannel(CANAL_FIXO, "Monitor da bateria", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
                nm.createNotificationChannel(NotificationChannel(CANAL_ALARME, "Alarme da bateria", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(null, null)          // o som é tocado pelo próprio app, no canal de alarme
                    enableVibration(false)
                    setBypassDnd(true)
                })
            }
        }

        private fun notificacaoFixa(ctx: Context): Notification {
            val abrir = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return NotificationCompat.Builder(ctx, CANAL_FIXO)
                .setSmallIcon(R.drawable.ic_bateria)
                .setContentTitle("Bateria do Robô")
                .setContentText("Avisando o robô sobre carregador e bateria baixa")
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(abrir)
                .build()
        }

        private fun notificacaoAlarme(ctx: Context, texto: String): Notification {
            val tela = PendingIntent.getActivity(ctx, 1,
                Intent(ctx, AlarmeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val parar = PendingIntent.getService(ctx, 2,
                Intent(ctx, MonitorService::class.java).setAction(ACAO_PARAR),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            return NotificationCompat.Builder(ctx, CANAL_ALARME)
                .setSmallIcon(R.drawable.ic_bateria)
                .setContentTitle("🔋 Alarme da bateria")
                .setContentText(texto)
                .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setOngoing(true)
                .setFullScreenIntent(tela, true)
                .setContentIntent(tela)
                .addAction(0, "PARAR", parar)
                .build()
        }
    }
}
