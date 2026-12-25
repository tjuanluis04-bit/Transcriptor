package com.transcriptor.app

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.FileDescriptor
import java.io.IOException
import java.nio.ByteOrder

/** El archivo no contiene una pista de audio que Android pueda leer. */
class NoAudioException(message: String) : IOException(message)

/**
 * Convierte el audio de cualquier video/audio que Android sepa leer (mp4, mkv, webm, mov, 3gp, mp3,
 * m4a, ogg, wav...) en PCM de 16 kHz, mono y 16 bits, entregado en bloques pequeños.
 */
class AudioDecoder(private val fd: FileDescriptor) {

    /** Duración total en microsegundos (0 si el contenedor no la declara). Disponible tras empezar. */
    var durationUs: Long = 0L
        private set

    /**
     * Decodifica desde [startUs] (relativo al inicio del audio), para reanudar un video largo sin
     * volver a transcribir lo ya hecho.
     */
    fun decode(startUs: Long, isCancelled: () -> Boolean, sink: (pcm: ShortArray, count: Int, positionUs: Long) -> Unit) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(fd)

            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    track = i
                    format = f
                    break
                }
            }
            if (track < 0 || format == null) throw NoAudioException("Este archivo no tiene audio")

            extractor.selectTrack(track)
            val baseUs = extractor.sampleTime.coerceAtLeast(0L) // algunos formatos no empiezan en 0
            val skipUntilUs = baseUs + startUs
            if (startUs > 0L) extractor.seekTo(skipUntilUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            if (format.containsKey(MediaFormat.KEY_DURATION)) durationUs = format.getLong(MediaFormat.KEY_DURATION)

            val mime = format.getString(MediaFormat.KEY_MIME) ?: throw NoAudioException("Audio no compatible")
            val decoder = try {
                MediaCodec.createDecoderByType(mime)
            } catch (e: Exception) {
                throw NoAudioException("Este teléfono no puede decodificar el audio ($mime)")
            }
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()

            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            var resampler = Resampler(format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
            var mono = FloatArray(4096)
            var out = ShortArray(resampler.capacity(mono.size))

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleLoops = 0

            while (!outputDone) {
                if (isCancelled()) throw JobCancelled()
                var progressed = false

                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(10_000L)
                    if (inIndex >= 0) {
                        val inBuf = decoder.getInputBuffer(inIndex)
                        val size = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                        if (size < 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                        progressed = true
                    }
                }

                val outIndex = decoder.dequeueOutputBuffer(info, 10_000L)
                if (outIndex >= 0) {
                    progressed = true
                    var produced = 0
                    if (info.size > 0) {
                        val buf = decoder.getOutputBuffer(outIndex)
                        if (buf != null) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            buf.order(ByteOrder.nativeOrder())
                            val bytesPerSample = if (floatPcm) 4 else 2
                            val frames = info.size / (bytesPerSample * channels)
                            if (frames > mono.size) {
                                mono = FloatArray(frames)
                                out = ShortArray(resampler.capacity(frames))
                            }
                            if (floatPcm) {
                                val fb = buf.asFloatBuffer()
                                for (i in 0 until frames) {
                                    var sum = 0f
                                    for (c in 0 until channels) sum += fb.get()
                                    mono[i] = sum / channels
                                }
                            } else {
                                val sb = buf.asShortBuffer()
                                for (i in 0 until frames) {
                                    var sum = 0
                                    for (c in 0 until channels) sum += sb.get().toInt()
                                    mono[i] = sum / (32768f * channels)
                                }
                            }
                            produced = resampler.process(mono, frames, out)
                            val pts = info.presentationTimeUs
                            if (startUs > 0L && pts < skipUntilUs) {
                                // Se descarta lo anterior al punto de reanudación (16 muestras por ms).
                                val skip = ((skipUntilUs - pts) * 16L / 1000L).toInt()
                                if (skip >= produced) {
                                    produced = 0
                                } else {
                                    System.arraycopy(out, skip, out, 0, produced - skip)
                                    produced -= skip
                                }
                            }
                        }
                    }
                    val ended = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val positionUs = info.presentationTimeUs
                    // Se devuelve el buffer al códec ANTES de entregar el audio: la transcripción puede
                    // tardar segundos y no conviene retener buffers del decodificador mientras tanto.
                    decoder.releaseOutputBuffer(outIndex, false)
                    if (produced > 0) sink(out, produced, positionUs)
                    if (ended) outputDone = true
                } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    progressed = true
                    val nf = decoder.outputFormat
                    channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    floatPcm = nf.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        nf.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    resampler = Resampler(nf.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                    out = ShortArray(resampler.capacity(mono.size))
                }

                if (progressed) {
                    idleLoops = 0
                } else if (++idleLoops > 3000) {
                    throw IOException("El decodificador de audio dejó de responder")
                }
            }
        } finally {
            try {
                codec?.stop()
            } catch (e: Exception) {
                // ya estaba detenido
            }
            try {
                codec?.release()
            } catch (e: Exception) {
                // nada que hacer
            }
            extractor.release()
        }
    }
}

/**
 * Remuestreo por promedio de área (equivale a un filtro paso bajo simple): suficiente para voz y
 * muy barato. Mantiene su estado entre llamadas, así que sirve para audio en streaming.
 */
class Resampler(inRate: Int, outRate: Int = 16_000) {
    private val ratio = inRate.toDouble() / outRate
    private var acc = 0.0
    private var pos = 0.0
    private var boundary = ratio

    /** Tamaño mínimo del arreglo de salida para [n] muestras de entrada. */
    fun capacity(n: Int): Int = (n / ratio).toInt() + 4

    fun process(input: FloatArray, n: Int, out: ShortArray): Int {
        var o = 0
        for (i in 0 until n) {
            val s = input[i].toDouble()
            var start = pos
            val end = pos + 1.0
            while (end >= boundary - 1e-9) {
                acc += s * (boundary - start)
                var v = acc / ratio * 32767.0
                if (v > 32767.0) v = 32767.0 else if (v < -32768.0) v = -32768.0
                out[o++] = v.toInt().toShort()
                acc = 0.0
                start = boundary
                boundary += ratio
            }
            acc += s * (end - start)
            pos = end
        }
        return o
    }
}
