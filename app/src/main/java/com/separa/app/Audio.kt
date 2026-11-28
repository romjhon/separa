package com.separa.app

import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel

const val SAMPLE_RATE = 44100

/** Audio decodificado a PCM 16 bits estéreo 44.1 kHz en un archivo mapeado en memoria (no ocupa el heap). */
class DecodedAudio(file: File, val peak: Float) : MdxSeparator.Source {
    private val buffer: ShortBuffer = RandomAccessFile(file, "r").use { raf ->
        raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
            .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    }
    private val frames: Int = buffer.capacity() / 2

    override fun length(): Int = frames
    override fun sample(channel: Int, index: Int): Float = buffer.get(2 * index + channel) / 32768f
    val durationSeconds: Float get() = frames / SAMPLE_RATE.toFloat()
}

object AudioDecoder {

    /**
     * Decodifica cualquier audio (o la pista de audio de un video) que Android sepa leer.
     * @param check se llama a menudo; lanza una excepción para cancelar.
     */
    fun decode(context: Context, uri: Uri, out: File, check: () -> Unit, progress: (Float) -> Unit): DecodedAudio {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)
        var track = -1
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) { track = i; break }
        }
        if (track < 0) {
            extractor.release()
            throw IOException("El archivo no tiene una pista de audio.")
        }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L

        var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var floatPcm = false

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val writer = PcmWriter(out)
        val resampler = Resampler(writer)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        try {
            while (!outputDone) {
                check()
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val inBuf = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(inBuf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        floatPcm = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    outIndex >= 0 -> {
                        if (info.size > 0) {
                            val buf = codec.getOutputBuffer(outIndex)!!
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            val pcm = buf.slice().order(ByteOrder.nativeOrder())
                            resampler.ratio = sampleRate.toDouble() / SAMPLE_RATE
                            if (floatPcm) {
                                val fb = pcm.asFloatBuffer()
                                val n = fb.remaining() / channels
                                for (i in 0 until n) {
                                    val l = fb.get(i * channels)
                                    val r = if (channels > 1) fb.get(i * channels + 1) else l
                                    resampler.push(l, r)
                                }
                            } else {
                                val sb = pcm.asShortBuffer()
                                val n = sb.remaining() / channels
                                for (i in 0 until n) {
                                    val l = sb.get(i * channels) / 32768f
                                    val r = if (channels > 1) sb.get(i * channels + 1) / 32768f else l
                                    resampler.push(l, r)
                                }
                            }
                            if (durationUs > 0) progress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                    }
                }
            }
        } finally {
            writer.close()
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            extractor.release()
        }
        if (writer.frames < SAMPLE_RATE / 2) throw IOException("El audio dura menos de medio segundo.")
        if (writer.peak < 1e-4f) throw IOException("El archivo está en silencio.")
        return DecodedAudio(out, writer.peak)
    }

    /** Remuestreo lineal a 44.1 kHz (suficiente para 48 kHz → 44.1 kHz en música). */
    private class Resampler(private val out: PcmWriter) {
        var ratio = 1.0
        private var index = 0L
        private var t = 0.0
        private var pl = 0f
        private var pr = 0f

        fun push(l: Float, r: Float) {
            if (ratio == 1.0) { out.write(l, r); return }
            while (t <= index) {
                if (index == 0L) out.write(l, r)
                else {
                    val frac = (t - (index - 1)).toFloat()
                    out.write(pl + (l - pl) * frac, pr + (r - pr) * frac)
                }
                t += ratio
            }
            pl = l; pr = r; index++
        }
    }

    private class PcmWriter(file: File) {
        private val stream = BufferedOutputStream(FileOutputStream(file), 1 shl 16)
        private val bb = ByteBuffer.allocate(8192).order(ByteOrder.LITTLE_ENDIAN)
        var frames = 0L
        var peak = 0f

        fun write(l: Float, r: Float) {
            val sl = toShort(l)
            val sr = toShort(r)
            bb.putShort(sl); bb.putShort(sr)
            if (!bb.hasRemaining()) flush()
            frames++
        }

        private fun toShort(v: Float): Short {
            val s = (v * 32768f).toInt().coerceIn(-32768, 32767)
            val a = kotlin.math.abs(s / 32768f)
            if (a > peak) peak = a
            return s.toShort()
        }

        private fun flush() {
            stream.write(bb.array(), 0, bb.position())
            bb.clear()
        }

        fun close() {
            flush()
            stream.close()
        }
    }
}

/** WAV 16 bits estéreo 44.1 kHz. */
class WavWriter(file: File) : AutoCloseable {
    private val raf = RandomAccessFile(file, "rw")
    private val bb = ByteBuffer.allocate(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
    private var dataBytes = 0L

    init {
        raf.setLength(0)
        raf.write(ByteArray(44))
    }

    fun write(l: Float, r: Float) {
        bb.putShort((l * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        bb.putShort((r * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        dataBytes += 4
        if (!bb.hasRemaining()) flush()
    }

    private fun flush() {
        raf.write(bb.array(), 0, bb.position())
        bb.clear()
    }

    override fun close() {
        flush()
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()); h.putInt((36 + dataBytes).toInt())
        h.put("WAVE".toByteArray()); h.put("fmt ".toByteArray())
        h.putInt(16); h.putShort(1); h.putShort(2)
        h.putInt(SAMPLE_RATE); h.putInt(SAMPLE_RATE * 4)
        h.putShort(4); h.putShort(16)
        h.put("data".toByteArray()); h.putInt(dataBytes.toInt())
        raf.seek(0)
        raf.write(h.array())
        raf.close()
    }
}

object Archivos {
    fun nombre(context: Context, uri: Uri): String {
        var name: String? = null
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0)
            }
        } catch (_: Exception) {}
        return name ?: uri.lastPathSegment ?: "cancion"
    }

    fun base(nombre: String): String =
        nombre.substringBeforeLast('.').replace(Regex("[\\\\/:*?\"<>|]"), "").trim().take(60).ifEmpty { "cancion" }

    /** Copia el WAV a Música/Separa (visible en cualquier reproductor). */
    fun guardarEnMusica(context: Context, origen: File, nombre: String): Uri {
        val cr = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, nombre)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/x-wav")
            put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Separa")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val coleccion = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = cr.insert(coleccion, values) ?: throw IOException("No se pudo crear el archivo en Música.")
        try {
            cr.openOutputStream(uri)!!.use { out -> origen.inputStream().use { it.copyTo(out, 1 shl 16) } }
            values.clear()
            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
            cr.update(uri, values, null, null)
        } catch (e: Exception) {
            cr.delete(uri, null, null)
            throw e
        }
        return uri
    }
}
