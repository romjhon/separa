package com.separa.app

import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator

class MainActivity : AppCompatActivity() {

    private val vm: MainViewModel by viewModels()
    private var player: MediaPlayer? = null
    private var sonando: Uri? = null
    private val reloj = android.os.Handler(android.os.Looper.getMainLooper())

    private lateinit var tarjetaModelo: View
    private lateinit var txtModelo: TextView
    private lateinit var btnDescargar: MaterialButton
    private lateinit var btnImportar: Button
    private lateinit var barraModelo: LinearProgressIndicator
    private lateinit var txtCancion: TextView
    private lateinit var btnElegir: MaterialButton
    private lateinit var btnSeparar: MaterialButton
    private lateinit var tarjetaProceso: View
    private lateinit var txtEtapa: TextView
    private lateinit var txtPct: TextView
    private lateinit var txtTiempo: TextView
    private lateinit var barra: LinearProgressIndicator
    private lateinit var btnCancelar: MaterialButton
    private lateinit var txtError: TextView
    private lateinit var tarjetaResultado: View
    private lateinit var txtResumen: TextView
    private lateinit var btnPlayVoz: MaterialButton
    private lateinit var btnPlayInst: MaterialButton
    private lateinit var btnCompartirVoz: MaterialButton
    private lateinit var btnCompartirInst: MaterialButton

    private val elegir = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { detener(); vm.elegirCancion(uri) }
    }
    private val importarModelo = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importarModelo(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tarjetaModelo = findViewById(R.id.tarjetaModelo)
        txtModelo = findViewById(R.id.txtModelo)
        btnDescargar = findViewById(R.id.btnDescargar)
        btnImportar = findViewById(R.id.btnImportar)
        barraModelo = findViewById(R.id.barraModelo)
        txtCancion = findViewById(R.id.txtCancion)
        btnElegir = findViewById(R.id.btnElegir)
        btnSeparar = findViewById(R.id.btnSeparar)
        tarjetaProceso = findViewById(R.id.tarjetaProceso)
        txtEtapa = findViewById(R.id.txtEtapa)
        txtPct = findViewById(R.id.txtPct)
        txtTiempo = findViewById(R.id.txtTiempo)
        barra = findViewById(R.id.barra)
        btnCancelar = findViewById(R.id.btnCancelar)
        txtError = findViewById(R.id.txtError)
        tarjetaResultado = findViewById(R.id.tarjetaResultado)
        txtResumen = findViewById(R.id.txtResumen)
        btnPlayVoz = findViewById(R.id.btnPlayVoz)
        btnPlayInst = findViewById(R.id.btnPlayInst)
        btnCompartirVoz = findViewById(R.id.btnCompartirVoz)
        btnCompartirInst = findViewById(R.id.btnCompartirInst)

        btnDescargar.setOnClickListener { vm.descargarModelo() }
        btnImportar.setOnClickListener { importarModelo.launch(arrayOf("*/*")) }
        btnElegir.setOnClickListener { elegir.launch(arrayOf("audio/*", "video/*")) }
        btnSeparar.setOnClickListener { detener(); vm.separar() }
        btnCancelar.setOnClickListener { vm.cancelar() }

        vm.estado.observe(this) { pintar(it) }
    }

    private fun pintar(e: Estado) {
        // Modelo
        tarjetaModelo.visibility = if (e.modeloListo) View.GONE else View.VISIBLE
        btnDescargar.isEnabled = !e.descargando
        btnImportar.isEnabled = !e.descargando
        barraModelo.visibility = if (e.descargando) View.VISIBLE else View.GONE
        barraModelo.setProgressCompat((e.progresoDescarga * 100).toInt(), true)
        txtModelo.text = when {
            e.descargando -> getString(R.string.modelo_descargando, (e.progresoDescarga * 100).toInt())
            e.errorModelo != null -> e.errorModelo
            else -> getString(R.string.modelo_falta, Modelo.TAMANO_MB)
        }

        // Canción
        txtCancion.text = e.nombre ?: getString(R.string.sin_cancion)
        btnElegir.isEnabled = !e.trabajando
        btnSeparar.isEnabled = e.modeloListo && e.cancion != null && !e.trabajando

        // Proceso
        tarjetaProceso.visibility = if (e.trabajando || e.error != null) View.VISIBLE else View.GONE
        txtEtapa.text = if (e.trabajando) e.etapa else getString(R.string.no_se_pudo)
        val pct = (e.progreso * 100).toInt()
        barra.visibility = if (e.trabajando) View.VISIBLE else View.GONE
        barra.setProgressCompat(pct, true)
        txtPct.text = if (e.trabajando) "$pct %" else ""
        btnCancelar.visibility = if (e.trabajando) View.VISIBLE else View.GONE
        txtError.visibility = if (e.error != null && !e.trabajando) View.VISIBLE else View.GONE
        txtError.text = e.error ?: ""
        if (e.trabajando) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            iniciarReloj(e.inicio)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            reloj.removeCallbacksAndMessages(null)
            txtTiempo.text = ""
        }

        // Resultado
        val listo = e.voz != null && e.instrumental != null
        tarjetaResultado.visibility = if (listo) View.VISIBLE else View.GONE
        if (listo) {
            txtResumen.text = e.resumen
            btnPlayVoz.setOnClickListener { alternar(e.voz!!) }
            btnPlayInst.setOnClickListener { alternar(e.instrumental!!) }
            btnCompartirVoz.setOnClickListener { compartir(e.voz!!) }
            btnCompartirInst.setOnClickListener { compartir(e.instrumental!!) }
            pintarBotonesPlay(e)
        }
    }

    private fun iniciarReloj(inicio: Long) {
        reloj.removeCallbacksAndMessages(null)
        val tick = object : Runnable {
            override fun run() {
                txtTiempo.text = formatoTiempo((SystemClock.elapsedRealtime() - inicio) / 1000)
                reloj.postDelayed(this, 1000)
            }
        }
        tick.run()
    }

    private fun pintarBotonesPlay(e: Estado = vm.estado.value ?: Estado()) {
        val vozSuena = sonando != null && sonando == e.voz
        val instSuena = sonando != null && sonando == e.instrumental
        btnPlayVoz.setText(if (vozSuena) R.string.pausar else R.string.escuchar)
        btnPlayInst.setText(if (instSuena) R.string.pausar else R.string.escuchar)
        btnPlayVoz.setIconResource(if (vozSuena) R.drawable.ic_pausa else R.drawable.ic_play)
        btnPlayInst.setIconResource(if (instSuena) R.drawable.ic_pausa else R.drawable.ic_play)
    }

    private fun alternar(uri: Uri) {
        if (sonando == uri) { detener(); return }
        detener()
        try {
            player = MediaPlayer().apply {
                setDataSource(this@MainActivity, uri)
                setOnCompletionListener { detener() }
                prepare()
                start()
            }
            sonando = uri
        } catch (ex: Exception) {
            Toast.makeText(this, getString(R.string.no_reproduce), Toast.LENGTH_SHORT).show()
            detener()
        }
        pintarBotonesPlay()
    }

    private fun detener() {
        player?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
        player = null
        sonando = null
        if (::btnPlayVoz.isInitialized) pintarBotonesPlay()
    }

    private fun compartir(uri: Uri) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, getString(R.string.compartir)))
    }

    override fun onStop() {
        super.onStop()
        detener()
    }

    override fun onDestroy() {
        reloj.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
