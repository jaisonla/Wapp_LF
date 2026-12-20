package br.eng.jaison.bateria

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

/** Leitura de hora em hora (WorkManager). */
class LeituraWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        Envio.enviar(applicationContext, "hora")
        return Result.success() // se o robô estiver fora, tenta de novo na próxima hora
    }
}
