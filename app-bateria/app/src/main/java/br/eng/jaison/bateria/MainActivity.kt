package br.eng.jaison.bateria

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat

/** Tela única: bateria agora, configuração (porta, chave, notificar, limite) e botão de teste. */
class MainActivity : Activity() {
    private lateinit var cfg: Config
    private lateinit var txtBateria: TextView
    private lateinit var txtUltimo: TextView
    private lateinit var edPortas: EditText
    private lateinit var edChave: EditText
    private lateinit var edNum1: EditText
    private lateinit var edNum2: EditText
    private lateinit var edLimite: EditText
    private lateinit var btTestar: Button
    private lateinit var edSilDe: EditText
    private lateinit var edSilAte: EditText
    private lateinit var btTelaCheia: Button

    private val receptor = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = atualizarBateria()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cfg = Config(this)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(28))
        }
        val rolagem = ScrollView(this).apply { addView(col) }
        // Android 15 desenha atrás das barras do sistema: afasta o conteúdo delas
        rolagem.setOnApplyWindowInsetsListener { v, ins ->
            @Suppress("DEPRECATION")
            v.setPadding(ins.systemWindowInsetLeft, ins.systemWindowInsetTop, ins.systemWindowInsetRight, ins.systemWindowInsetBottom)
            ins
        }
        setContentView(rolagem)

        col.addView(TextView(this).apply {
            text = "🔋 Bateria do Robô"; textSize = 24f; setTypeface(typeface, Typeface.BOLD)
        })

        col.addView(titulo("Bateria agora"))
        txtBateria = TextView(this).apply { textSize = 17f }
        col.addView(txtBateria)

        col.addView(titulo("Configuração"))
        edPortas = campo(col, "Porta do robô", "ex.: 3001 (várias: 3000, 3001)", InputType.TYPE_CLASS_TEXT)
        edChave = campo(col, "Chave", "BATERIA_TOKEN do .env do robô", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        edNum1 = campo(col, "Notificar 1", "WhatsApp com DDD, ex.: 69992944322", InputType.TYPE_CLASS_PHONE)
        edNum2 = campo(col, "Notificar 2", "opcional", InputType.TYPE_CLASS_PHONE)
        edLimite = campo(col, "Avisar abaixo de (%)", "25", InputType.TYPE_CLASS_NUMBER)

        edPortas.setText(cfg.portas); edChave.setText(cfg.chave)
        edNum1.setText(cfg.notificar1); edNum2.setText(cfg.notificar2)
        edLimite.setText(cfg.limite.toString())

        col.addView(botao("Salvar") { salvar(true) })
        btTestar = botao("Testar envio") { perguntarTeste() }
        col.addView(btTestar)

        col.addView(titulo("Último envio"))
        txtUltimo = TextView(this).apply { textSize = 15f }
        col.addView(txtUltimo)

        col.addView(titulo("Alarme no celular"))
        col.addView(chave("Tocar alarme no celular", cfg.alarme) { cfg.alarme = it })
        col.addView(chave("Quando a bateria ficar abaixo do limite", cfg.alarmeLimite) { cfg.alarmeLimite = it })
        col.addView(chave("Quando o carregador for tirado", cfg.alarmeTomada) { cfg.alarmeTomada = it })
        edSilDe = campo(col, "Silêncio das (opcional)", "ex.: 22:00", InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME)
        edSilAte = campo(col, "Silêncio até", "ex.: 06:00", InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME)
        edSilDe.setText(cfg.silencioDe); edSilAte.setText(cfg.silencioAte)
        col.addView(botao("Testar alarme (10 s)") {
            pedirNotificacao()
            MonitorService.comando(this, MonitorService.ACAO_TESTAR)
        })
        btTelaCheia = botao("Permitir alarme em tela cheia") { pedirTelaCheia() }
        col.addView(btTelaCheia)
        col.addView(TextView(this).apply {
            textSize = 13f; setPadding(0, dp(8), 0, 0)
            text = "Toca pelo canal de alarme (soa mesmo no silencioso), com volume no máximo e vibração, " +
                "até tocar em Parar ou pôr na tomada (no máximo 3 min). Se continuar baixa, repete a cada 15 min. " +
                "Precisa do \"Avisar na hora\" ligado. No horário de silêncio só vai o WhatsApp."
        })

        col.addView(titulo("Funcionamento"))
        col.addView(Switch(this).apply {
            text = "Avisar na hora quando o carregador sair ou a bateria passar do limite (notificação fixa)"
            isChecked = cfg.monitorar
            setOnCheckedChangeListener { _, ligado ->
                cfg.monitorar = ligado
                if (ligado) { pedirNotificacao(); MonitorService.iniciar(this@MainActivity) } else MonitorService.parar(this@MainActivity)
            }
        })
        col.addView(botao("Tirar da economia de bateria") { pedirSemOtimizacao() })
        col.addView(TextView(this).apply {
            textSize = 13f; setPadding(0, dp(12), 0, 0)
            text = "Além disso, o app manda a leitura sozinho de hora em hora. " +
                "O robô decide e avisa pelo WhatsApp os números acima quando a bateria fica abaixo do limite fora da tomada."
        })

        Bateria.agendar(this)
        if (cfg.monitorar && cfg.configurado()) { pedirNotificacao(); MonitorService.iniciar(this) }
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(this, receptor, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        atualizarBateria()
        txtUltimo.text = cfg.ultimoEnvio
        btTelaCheia.visibility = if (precisaTelaCheia()) android.view.View.VISIBLE else android.view.View.GONE
        if (!semOtimizacao()) txtUltimo.append("\n\n⚠️ O app ainda está na economia de bateria: toque em \"Tirar da economia de bateria\".")
    }

    override fun onPause() {
        runCatching { unregisterReceiver(receptor) }
        super.onPause()
    }

    private fun atualizarBateria() { txtBateria.text = Bateria.ler(this).texto() }

    private fun salvar(avisarRobo: Boolean): Boolean {
        val portas = edPortas.text.toString().split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        if (portas.isEmpty() || portas.any { p -> p.toIntOrNull()?.let { it in 1..65535 } != true }) {
            return erro("Porta inválida. Use números de 1 a 65535 (ex.: 3001).")
        }
        val chave = edChave.text.toString().trim()
        if (chave.length < 24) return erro("A chave tem que ter 24 caracteres ou mais (é o BATERIA_TOKEN do .env).")
        val nums = listOf(edNum1, edNum2).map { it.text.toString().filter(Char::isDigit) }
        for (n in nums) if (n.isNotEmpty() && n.length !in 10..13) return erro("Número \"$n\" inválido: use DDD + número (ex.: 69992944322).")
        if (nums.all { it.isEmpty() }) return erro("Preencha pelo menos o Notificar 1.")
        val limite = edLimite.text.toString().trim().toIntOrNull()
        if (limite == null || limite !in 5..95) return erro("O limite deve ser de 5 a 95 %.")
        val silDe = edSilDe.text.toString().trim(); val silAte = edSilAte.text.toString().trim()
        if ((silDe.isEmpty()) != (silAte.isEmpty())) return erro("Preencha os dois horários de silêncio, ou deixe os dois em branco.")
        if (silDe.isNotEmpty() && (minutosDoDia(silDe) == null || minutosDoDia(silAte) == null)) return erro("Horário de silêncio inválido. Use HH:MM, ex.: 22:00 e 06:00.")
        cfg.silencioDe = silDe; cfg.silencioAte = silAte

        cfg.portas = portas.joinToString(", ")
        cfg.chave = chave
        cfg.notificar1 = nums[0]; cfg.notificar2 = nums[1]
        cfg.limite = limite
        cfg.avisouLimite = false
        edPortas.setText(cfg.portas)

        Bateria.agendar(this)
        if (cfg.monitorar) MonitorService.iniciar(this)
        // Manda já para o robô guardar os números e o limite novos
        if (avisarRobo) enviarEmSegundoPlano("configuracao", false)
        Toast.makeText(this, "Salvo.", Toast.LENGTH_SHORT).show()
        return true
    }

    private fun perguntarTeste() {
        if (!salvar(false)) return
        AlertDialog.Builder(this)
            .setTitle("Testar envio")
            .setMessage("Mandar também uma mensagem de teste no WhatsApp para os números de Notificar?")
            .setPositiveButton("Sim, mandar WhatsApp") { _, _ -> enviarEmSegundoPlano("manual", true) }
            .setNegativeButton("Só testar a conexão") { _, _ -> enviarEmSegundoPlano("manual", false) }
            .setNeutralButton("Cancelar", null)
            .show()
    }

    private fun enviarEmSegundoPlano(motivo: String, teste: Boolean) {
        btTestar.isEnabled = false
        txtUltimo.text = if (teste) "Enviando… (o WhatsApp de teste pode levar uns 20 s)" else "Enviando…"
        Thread {
            Envio.enviar(applicationContext, motivo, teste)
            runOnUiThread {
                btTestar.isEnabled = true
                txtUltimo.text = cfg.ultimoEnvio
            }
        }.start()
    }

    private fun semOtimizacao(): Boolean =
        Build.VERSION.SDK_INT < 23 || (getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    @SuppressLint("BatteryLife")
    private fun pedirSemOtimizacao() {
        if (semOtimizacao()) { Toast.makeText(this, "Já está fora da economia de bateria.", Toast.LENGTH_SHORT).show(); return }
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }.onFailure { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    private fun precisaTelaCheia(): Boolean =
        Build.VERSION.SDK_INT >= 34 && !getSystemService(android.app.NotificationManager::class.java).canUseFullScreenIntent()

    private fun pedirTelaCheia() {
        if (Build.VERSION.SDK_INT >= 34) runCatching {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
        }
    }

    private fun chave(t: String, ligado: Boolean, mudou: (Boolean) -> Unit) = Switch(this).apply {
        text = t; isChecked = ligado; textSize = 15f
        setPadding(0, dp(6), 0, dp(6))
        setOnCheckedChangeListener { _, v -> mudou(v) }
    }

    private fun pedirNotificacao() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun erro(msg: String): Boolean {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show()
        return false
    }

    private fun titulo(t: String) = TextView(this).apply {
        text = t; textSize = 13f; setTypeface(typeface, Typeface.BOLD); isAllCaps = true
        setPadding(0, dp(22), 0, dp(6)); alpha = 0.7f
    }

    private fun campo(col: LinearLayout, rotulo: String, dica: String, tipo: Int): EditText {
        col.addView(TextView(this).apply { text = rotulo; textSize = 14f; setPadding(0, dp(10), 0, 0) })
        return EditText(this).apply {
            hint = dica; inputType = tipo; setSingleLine(true)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
            col.addView(this)
        }
    }

    private fun botao(t: String, acao: () -> Unit) = Button(this).apply {
        text = t
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) }
        setOnClickListener { acao() }
    }
}
