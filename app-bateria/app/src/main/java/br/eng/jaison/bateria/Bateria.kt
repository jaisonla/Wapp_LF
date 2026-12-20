package br.eng.jaison.bateria

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Configuração salva no app. */
class Config(ctx: Context) {
    private val p = ctx.getSharedPreferences("config", Context.MODE_PRIVATE)

    var portas: String
        get() = p.getString("portas", "") ?: ""
        set(v) = p.edit().putString("portas", v).apply()
    var chave: String
        get() = p.getString("chave", "") ?: ""
        set(v) = p.edit().putString("chave", v).apply()
    var notificar1: String
        get() = p.getString("notificar1", "") ?: ""
        set(v) = p.edit().putString("notificar1", v).apply()
    var notificar2: String
        get() = p.getString("notificar2", "") ?: ""
        set(v) = p.edit().putString("notificar2", v).apply()
    var limite: Int
        get() = p.getInt("limite", 25)
        set(v) = p.edit().putInt("limite", v).apply()
    var monitorar: Boolean
        get() = p.getBoolean("monitorar", true)
        set(v) = p.edit().putBoolean("monitorar", v).apply()
    var ultimoEnvio: String
        get() = p.getString("ultimoEnvio", "Nenhum envio ainda.") ?: ""
        set(v) = p.edit().putString("ultimoEnvio", v).apply()
    // Alarme no próprio celular
    var alarme: Boolean
        get() = p.getBoolean("alarme", true)
        set(v) = p.edit().putBoolean("alarme", v).apply()
    var alarmeLimite: Boolean
        get() = p.getBoolean("alarmeLimite", true)
        set(v) = p.edit().putBoolean("alarmeLimite", v).apply()
    var alarmeTomada: Boolean
        get() = p.getBoolean("alarmeTomada", false)
        set(v) = p.edit().putBoolean("alarmeTomada", v).apply()
    var silencioDe: String
        get() = p.getString("silencioDe", "") ?: ""
        set(v) = p.edit().putString("silencioDe", v).apply()
    var silencioAte: String
        get() = p.getString("silencioAte", "") ?: ""
        set(v) = p.edit().putString("silencioAte", v).apply()

    /** true se agora estiver dentro do horário de silêncio (ex.: 22:00 até 06:00). */
    fun emSilencio(): Boolean {
        val de = minutosDoDia(silencioDe) ?: return false
        val ate = minutosDoDia(silencioAte) ?: return false
        val c = java.util.Calendar.getInstance()
        val agora = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
        return if (de <= ate) agora in de until ate else agora >= de || agora < ate
    }

    var avisouLimite: Boolean
        get() = p.getBoolean("avisouLimite", false)
        set(v) = p.edit().putBoolean("avisouLimite", v).apply()

    fun listaPortas(): List<Int> =
        portas.split(',', ';', ' ').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..65535 }.distinct()

    fun listaNotificar(): List<String> =
        listOf(notificar1, notificar2).map { it.filter(Char::isDigit) }.filter { it.isNotEmpty() }.distinct()

    fun configurado() = listaPortas().isNotEmpty() && chave.isNotBlank()
}

/** Uma leitura da bateria. */
data class Leitura(
    val nivel: Int,
    val carregando: Boolean,
    val tomada: String,
    val temperatura: Double?,
    val saude: String
) {
    fun texto(): String {
        val t = when (tomada) {
            "ac" -> "na tomada"; "usb" -> "no USB"; "sem_fio" -> "carregador sem fio"; "dock" -> "na base"
            "nenhuma" -> "fora da tomada"; else -> "tomada desconhecida"
        }
        val temp = temperatura?.let { String.format(Locale("pt", "BR"), "%.1f °C", it) } ?: "temperatura —"
        return "$nivel% · ${if (carregando) "carregando" else "sem carregar"} · $t\n$temp · saúde: $saude"
    }
}

object Bateria {
    fun ler(ctx: Context): Leitura {
        val i: Intent? = ctx.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val nivelBruto = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val escala = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val nivel = if (nivelBruto >= 0 && escala > 0) Math.round(nivelBruto * 100f / escala)
        else (ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val temp = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val saude = i?.getIntExtra(BatteryManager.EXTRA_HEALTH, -1) ?: -1
        val tomada = when {
            plugged == 0 -> "nenhuma"
            plugged and BatteryManager.BATTERY_PLUGGED_AC != 0 -> "ac"
            plugged and BatteryManager.BATTERY_PLUGGED_USB != 0 -> "usb"
            plugged and BatteryManager.BATTERY_PLUGGED_WIRELESS != 0 -> "sem_fio"
            plugged and 8 != 0 -> "dock" // BATTERY_PLUGGED_DOCK (Android 13+)
            else -> "desconhecida"
        }
        return Leitura(
            nivel = nivel.coerceIn(0, 100),
            carregando = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            tomada = tomada,
            temperatura = if (temp == Int.MIN_VALUE) null else temp / 10.0,
            saude = when (saude) {
                BatteryManager.BATTERY_HEALTH_GOOD -> "boa"
                BatteryManager.BATTERY_HEALTH_OVERHEAT -> "superaquecida"
                BatteryManager.BATTERY_HEALTH_DEAD -> "morta"
                BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "sobretensão"
                BatteryManager.BATTERY_HEALTH_COLD -> "fria"
                BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "falha"
                else -> "desconhecida"
            }
        )
    }

    /** Agenda a leitura de hora em hora (não duplica se já estiver agendada). */
    fun agendar(ctx: Context) {
        val pedido = PeriodicWorkRequestBuilder<LeituraWorker>(1, TimeUnit.HOURS).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("bateria-hora", ExistingPeriodicWorkPolicy.KEEP, pedido)
    }
}

/** Envia a leitura para o robô em http://127.0.0.1:PORTA/bateria. Rode fora da thread principal. */
object Envio {
    data class Resultado(val porta: Int, val ok: Boolean, val texto: String)

    fun enviar(ctx: Context, motivo: String, teste: Boolean = false): List<Resultado> {
        val cfg = Config(ctx)
        if (!cfg.configurado()) {
            cfg.ultimoEnvio = "${agora()} · não enviado: preencha porta e chave."
            return emptyList()
        }
        val l = Bateria.ler(ctx)
        val corpo = JSONObject().apply {
            put("nivel", l.nivel)
            put("carregando", l.carregando)
            put("tomada", l.tomada)
            if (l.temperatura != null) put("temperatura", l.temperatura)
            put("saude", l.saude)
            put("motivo", motivo)
            put("limite", cfg.limite)
            put("notificar", JSONArray(cfg.listaNotificar()))
            put("teste", teste)
            put("aparelho", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("app", versao(ctx))
        }.toString()

        val resultados = cfg.listaPortas().map { porta -> postar(porta, cfg.chave, corpo, teste) }
        cfg.ultimoEnvio = "${agora()} · ${rotulo(motivo)} · ${l.nivel}%\n" +
            resultados.joinToString("\n") { "Porta ${it.porta}: ${it.texto}" }
        return resultados
    }

    private fun postar(porta: Int, chave: String, corpo: String, teste: Boolean): Resultado {
        var c: HttpURLConnection? = null
        return try {
            c = (URL("http://127.0.0.1:$porta/bateria").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5000
                readTimeout = if (teste) 60000 else 15000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Authorization", "Bearer $chave")
            }
            c.outputStream.use { it.write(corpo.toByteArray(Charsets.UTF_8)) }
            val codigo = c.responseCode
            val resp = (if (codigo in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            val json = runCatching { JSONObject(resp) }.getOrNull()
            when {
                codigo in 200..299 -> {
                    val robo = json?.optString("robo").orEmpty().ifBlank { "robô" }
                    val whats = json?.optString("whatsapp").orEmpty()
                    var t = "✅ $robo recebeu" + if (whats.isNotBlank()) " (WhatsApp: $whats)" else ""
                    json?.optJSONObject("teste")?.let { te ->
                        val env = te.optJSONArray("enviado")?.length() ?: 0
                        val erros = te.optJSONArray("erros")
                        t += "\n   WhatsApp de teste: $env enviado(s)"
                        if (erros != null) for (k in 0 until erros.length()) t += "\n   ⚠️ ${erros.optString(k)}"
                    }
                    Resultado(porta, true, t)
                }
                codigo == 401 -> Resultado(porta, false, "❌ chave errada (401)")
                codigo == 503 -> Resultado(porta, false, "❌ robô sem BATERIA_TOKEN no .env (503)")
                codigo == 404 -> Resultado(porta, false, "❌ robô desatualizado: falta a rota /bateria (404)")
                else -> Resultado(porta, false, "❌ erro $codigo ${json?.optString("erro").orEmpty()}".trim())
            }
        } catch (e: java.net.ConnectException) {
            Resultado(porta, false, "❌ robô fora do ar nesta porta")
        } catch (e: java.net.SocketTimeoutException) {
            Resultado(porta, false, "❌ o robô não respondeu a tempo")
        } catch (e: Exception) {
            Resultado(porta, false, "❌ ${e.javaClass.simpleName}: ${e.message ?: ""}")
        } finally {
            c?.disconnect()
        }
    }

    private fun rotulo(m: String) = when (m) {
        "hora" -> "leitura de hora em hora"
        "tomada_conectada" -> "carregador ligado"
        "tomada_desconectada" -> "carregador tirado"
        "abaixo_limite" -> "abaixo do limite"
        "manual" -> "teste"
        "configuracao" -> "configuração salva"
        "inicio" -> "celular ligado"
        else -> m
    }

    private fun versao(ctx: Context) = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
    }.getOrNull() ?: "?"

    fun agora(): String = SimpleDateFormat("dd/MM HH:mm", Locale("pt", "BR")).format(Date())
}

/** "22:00" ou "22" → minutos desde meia-noite; vazio ou inválido → null. */
fun minutosDoDia(t: String): Int? {
    val m = Regex("^(\\d{1,2})(?::(\\d{2}))?$").find(t.trim()) ?: return null
    val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].ifEmpty { "0" }.toInt()
    return if (h in 0..23 && mi in 0..59) h * 60 + mi else null
}
