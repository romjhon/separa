package com.separa.app

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.security.MessageDigest

/**
 * Modelo UVR-MDX-NET-Inst_HQ_3 (Ultimate Vocal Remover): predice el instrumental;
 * la voz es mezcla − instrumental·compensate.
 */
object Modelo {
    const val NOMBRE = "UVR-MDX-NET-Inst_HQ_3.onnx"
    const val URL_DESCARGA =
        "https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models/UVR-MDX-NET-Inst_HQ_3.onnx"
    const val SHA256 = "317554b07fe1ea5279a77f2b1520a41ea4b93432560c4ffd08792c30fddf9adc"
    const val N_FFT = 6144
    const val HOP = 1024
    const val COMPENSATE = 1.022f
    const val TAMANO_MB = 64

    fun archivo(context: Context) = File(context.filesDir, NOMBRE)
    fun listo(context: Context) = archivo(context).length() > 1_000_000

    fun descargar(context: Context, check: () -> Unit, progreso: (Float) -> Unit) {
        var url = URL(URL_DESCARGA)
        var conn: HttpURLConnection
        var saltos = 0
        while (true) {
            conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "Separa-Android")
            val code = conn.responseCode
            if (code in 300..399 && saltos < 6) {
                val destino = conn.getHeaderField("Location") ?: throw IOException("Redirección sin destino")
                url = URL(url, destino)
                conn.disconnect()
                saltos++
                continue
            }
            if (code != 200) throw IOException("El servidor respondió $code")
            break
        }
        val total = conn.contentLengthLong
        conn.inputStream.use { guardar(context, it, total, check, progreso) }
        conn.disconnect()
    }

    /** Para quien ya tiene el archivo .onnx (por ejemplo, descargado en la computadora). */
    fun importar(context: Context, uri: Uri, check: () -> Unit, progreso: (Float) -> Unit) {
        val total = context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("No se pudo abrir el archivo")
        input.use { guardar(context, it, total, check, progreso) }
    }

    private fun guardar(context: Context, input: InputStream, total: Long, check: () -> Unit, progreso: (Float) -> Unit) {
        val parcial = File(context.filesDir, "$NOMBRE.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var leidos = 0L
        parcial.outputStream().use { out ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                check()
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                digest.update(buf, 0, n)
                leidos += n
                if (total > 0) progreso((leidos.toFloat() / total).coerceIn(0f, 1f))
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        if (hash != SHA256) {
            parcial.delete()
            throw IOException("El archivo del modelo no es el correcto o llegó incompleto. Intenta de nuevo.")
        }
        if (!parcial.renameTo(archivo(context))) throw IOException("No se pudo guardar el modelo")
    }
}

/** Ejecuta el modelo ONNX con ONNX Runtime (CPU, varios hilos). */
class OnnxModel(path: String) : MdxSeparator.Model, AutoCloseable {
    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    val dimF: Int
    val dimT: Int

    init {
        val opts = OrtSession.SessionOptions()
        opts.setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        session = env.createSession(path, opts)
        inputName = session.inputNames.first()
        val info = session.inputInfo[inputName]!!.info as TensorInfo
        if (info.type != OnnxJavaType.FLOAT) throw IOException("Modelo no compatible (se esperaba float32)")
        val shape = info.shape
        dimF = if (shape.size == 4 && shape[2] > 0) shape[2].toInt() else 3072
        dimT = if (shape.size == 4 && shape[3] > 0) shape[3].toInt() else 256
    }

    override fun run(input: FloatArray): FloatArray {
        val shape = longArrayOf(1, 4, dimF.toLong(), dimT.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val out = result.get(0) as OnnxTensor
                val fb = out.floatBuffer
                val arr = FloatArray(fb.remaining())
                fb.get(arr)
                return arr
            }
        }
    }

    override fun close() {
        session.close()
    }
}
