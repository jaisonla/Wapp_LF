package br.eng.jaison.bateria

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Celular ligado ou app atualizado: volta a agendar a leitura e o monitor do carregador. */
class InicioReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        Bateria.agendar(ctx)
        if (Config(ctx).monitorar) MonitorService.iniciar(ctx)
        val pendente = goAsync()
        Thread {
            try { Envio.enviar(ctx, "inicio") } finally { pendente.finish() }
        }.start()
    }
}
