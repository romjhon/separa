package com.separa.app

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import java.io.File

data class Estado(
    val modeloListo: Boolean = false,
    val descargando: Boolean = false,
    val progresoDescarga: Float = 0f,
    val errorModelo: String? = null,
    val cancion: Uri? = null,
    val nombre: String? = null,
    val trabajando: Boolean = false,
    val etapa: String = "",
    val progreso: Float = 0f,
    val inicio: Long = 0L,
    val voz: Uri? = null,
    val instrumental: Uri? = null,
    val resumen: String? = null,
    val error: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx = app.applicationContext
    @Volatile private var st = Estado(modeloListo = Modelo.listo(ctx))
    private val _estado = MutableLiveData(st)
    val estado: LiveData<Estado> = _estado
    private var trabajo: Job? = null
    private var modelo: OnnxModel? = null
    @Volatile private var ultimoAviso = 0L

    private fun actual() = st
    private fun publicar(e: Estado) = avisar(true) { e }

    /** Cambia el estado; los avisos de progreso se limitan a ~7 por segundo. */
    private fun avisar(forzar: Boolean = false, cambio: (Estado) -> Estado) {
        val nuevo = synchronized(this) { cambio(st).also { st = it } }
        val ahora = SystemClock.elapsedRealtime()
        if (forzar || ahora - ultimoAviso >= 150) {
            ultimoAviso = ahora
            _estado.postValue(nuevo)
        }
    }

    fun descargarModelo() = obtenerModelo { check, prog -> Modelo.descargar(ctx, check, prog) }

    fun importarModelo(uri: Uri) = obtenerModelo { check, prog -> Modelo.importar(ctx, uri, check, prog) }

    private fun obtenerModelo(accion: (() -> Unit, (Float) -> Unit) -> Unit) {
        if (actual().descargando) return
        publicar(actual().copy(descargando = true, progresoDescarga = 0f, errorModelo = null))
        viewModelScope.launch(Dispatchers.IO) {
            val job = coroutineContext[Job]!!
            try {
                accion({ job.ensureActive() }) { p ->
                    avisar { it.copy(progresoDescarga = p) }
                }
                avisar(true) { it.copy(descargando = false, modeloListo = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                avisar(true) {
                    it.copy(descargando = false, errorModelo = "No se pudo obtener el modelo: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        }
    }

    fun elegirCancion(uri: Uri) {
        if (actual().trabajando) return
        publicar(actual().copy(cancion = uri, nombre = Archivos.nombre(ctx, uri), voz = null,
            instrumental = null, resumen = null, error = null))
    }

    fun separar() {
        val e = actual()
        val uri = e.cancion ?: return
        if (e.trabajando || !e.modeloListo) return
        val nombre = e.nombre ?: "cancion"
        publicar(e.copy(trabajando = true, etapa = "Leyendo la canción", progreso = 0f,
            inicio = SystemClock.elapsedRealtime(), voz = null, instrumental = null, resumen = null, error = null))

        trabajo = viewModelScope.launch(Dispatchers.Default) {
            val job = coroutineContext[Job]!!
            val check = { job.ensureActive() }
            val pcm = File(ctx.cacheDir, "mezcla.pcm")
            val vozWav = File(ctx.cacheDir, "voz.wav")
            val instWav = File(ctx.cacheDir, "instrumental.wav")
            val t0 = SystemClock.elapsedRealtime()
            try {
                val audio = AudioDecoder.decode(ctx, uri, pcm, check) { p ->
                    avisar { it.copy(etapa = "Leyendo la canción", progreso = p * 0.05f) }
                }

                avisar(true) { it.copy(etapa = "Preparando el modelo de IA", progreso = 0.05f) }
                val m = modelo ?: OnnxModel(Modelo.archivo(ctx).absolutePath).also { modelo = it }
                check()

                val sep = MdxSeparator(Modelo.N_FFT, Modelo.HOP, m.dimF, m.dimT, Modelo.COMPENSATE, 0.25f)
                WavWriter(instWav).use { inst ->
                    WavWriter(vozWav).use { voz ->
                        sep.separate(audio, audio.peak, m,
                            { il, ir, vl, vr -> inst.write(il, ir); voz.write(vl, vr) },
                            { p ->
                                check()
                                avisar { it.copy(etapa = "Separando la voz", progreso = 0.05f + p * 0.9f) }
                            })
                    }
                }

                avisar(true) { it.copy(etapa = "Guardando en Música/Separa", progreso = 0.97f) }
                val base = Archivos.base(nombre)
                val uInst = Archivos.guardarEnMusica(ctx, instWav, "$base - instrumental.wav")
                val uVoz = Archivos.guardarEnMusica(ctx, vozWav, "$base - voz.wav")
                val seg = (SystemClock.elapsedRealtime() - t0) / 1000
                val resumen = "${formatoTiempo(audio.durationSeconds.toLong())} de audio, separado en ${formatoTiempo(seg)}"
                avisar(true) {
                    it.copy(trabajando = false, progreso = 1f, etapa = "Listo", voz = uVoz, instrumental = uInst, resumen = resumen)
                }
            } catch (ex: CancellationException) {
                avisar(true) { it.copy(trabajando = false, etapa = "", progreso = 0f, error = "Cancelado.") }
            } catch (ex: OutOfMemoryError) {
                avisar(true) { it.copy(trabajando = false, error = "El teléfono se quedó sin memoria. Prueba con una canción más corta.") }
            } catch (ex: Exception) {
                avisar(true) { it.copy(trabajando = false, error = ex.message ?: ex.javaClass.simpleName) }
            } finally {
                pcm.delete(); vozWav.delete(); instWav.delete()
            }
        }
    }

    fun cancelar() {
        trabajo?.cancel()
    }

    override fun onCleared() {
        modelo?.close()
        super.onCleared()
    }
}

fun formatoTiempo(segundos: Long): String {
    val m = segundos / 60
    val s = segundos % 60
    return "%d:%02d".format(m, s)
}
