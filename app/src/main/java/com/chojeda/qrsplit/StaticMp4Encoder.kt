package com.chojeda.qrsplit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

object StaticMp4Encoder {
    private data class EncoderChoice(val name: String, val colorFormat: Int)

    fun fitToFrame(source: Bitmap, width: Int, height: Int): Bitmap {
        val safeWidth = width and -2
        val safeHeight = height and -2
        require(safeWidth >= 2 && safeHeight >= 2) { "La resolución debe ser par y mayor que cero." }
        val result = Bitmap.createBitmap(safeWidth, safeHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawColor(Color.BLACK)
        val scale = min(safeWidth.toFloat() / source.width, safeHeight.toFloat() / source.height)
        val drawWidth = source.width * scale
        val drawHeight = source.height * scale
        val left = (safeWidth - drawWidth) / 2f
        val top = (safeHeight - drawHeight) / 2f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, null, RectF(left, top, left + drawWidth, top + drawHeight), paint)
        return result
    }

    @Throws(IOException::class)
    fun encode(bitmap: Bitmap, output: File, width: Int, height: Int, fps: Int, seconds: Int) {
        require(width % 2 == 0 && height % 2 == 0) { "El ancho y el alto deben ser pares." }
        val choice = chooseEncoder(width, height)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, choice.colorFormat)
            setInteger(MediaFormat.KEY_BIT_RATE, max(600_000, width * height * 2))
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, width * height * 3 / 2)
        }

        output.parentFile?.mkdirs()
        val codec = MediaCodec.createByCodecName(choice.name)
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var codecStarted = false
        var trackIndex = -1
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            codecStarted = true
            muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val yuv = bitmapToYuv420(bitmap, choice.colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar)
            val frameCount = (fps * seconds).coerceAtLeast(12)
            var frameIndex = 0
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()
            val deadline = SystemClock.elapsedRealtime() + 60_000L

            while (!outputDone) {
                if (SystemClock.elapsedRealtime() > deadline) {
                    throw IOException("El codificador tardó demasiado en generar el vídeo.")
                }

                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10_000L)
                    if (inputIndex >= 0) {
                        val input = codec.getInputBuffer(inputIndex)
                            ?: throw IOException("No se pudo acceder al búfer del codificador.")
                        input.clear()
                        if (frameIndex < frameCount) {
                            if (input.remaining() < yuv.size) {
                                throw IOException("El búfer de vídeo es menor que el fotograma solicitado.")
                            }
                            input.put(yuv)
                            val presentationTime = frameIndex * 1_000_000L / fps
                            codec.queueInputBuffer(inputIndex, 0, yuv.size, presentationTime, 0)
                            frameIndex++
                        } else {
                            val presentationTime = frameCount * 1_000_000L / fps
                            codec.queueInputBuffer(
                                inputIndex, 0, 0, presentationTime, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            inputDone = true
                        }
                    }
                }

                val outputIndex = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (muxerStarted) throw IOException("El codificador cambió el formato más de una vez.")
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    outputIndex >= 0 -> {
                        val encoded = codec.getOutputBuffer(outputIndex)
                        if (encoded != null && info.size > 0) {
                            if (!muxerStarted) throw IOException("El codificador no entregó el formato de salida.")
                            encoded.position(info.offset)
                            encoded.limit(info.offset + info.size)
                            muxer.writeSampleData(trackIndex, encoded, info)
                        }
                        val endOfStream = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        codec.releaseOutputBuffer(outputIndex, false)
                        if (endOfStream) outputDone = true
                    }
                }
            }

            if (!muxerStarted || !output.exists() || output.length() == 0L) {
                throw IOException("No se pudo crear el archivo MP4.")
            }
        } finally {
            try { if (codecStarted) codec.stop() } catch (_: Exception) {}
            try { codec.release() } catch (_: Exception) {}
            try { if (muxerStarted) muxer?.stop() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
        }
    }

    private fun chooseEncoder(width: Int, height: Int): EncoderChoice {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        for (codec in codecs) {
            if (!codec.isEncoder || codec.supportedTypes.none { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) }) {
                continue
            }
            try {
                val capabilities = codec.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                val formats = capabilities.colorFormats.toSet()
                val color = when {
                    formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) ->
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                    formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) ->
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
                    else -> null
                }
                val videoCaps = capabilities.videoCapabilities
                if (color != null && videoCaps.areSizeAndRateSupported(width, height, 12.0)) {
                    return EncoderChoice(codec.name, color)
                }
            } catch (_: Exception) {
                // Try the next AVC encoder.
            }
        }
        throw IOException("Este teléfono no expone un codificador H.264 compatible con entrada YUV.")
    }

    private fun bitmapToYuv420(bitmap: Bitmap, semiPlanar: Boolean): ByteArray {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val ySize = width * height
        val chromaSize = ySize / 4
        val output = ByteArray(ySize + chromaSize * 2)

        for (row in 0 until height) {
            for (column in 0 until width) {
                val color = pixels[row * width + column]
                val r = Color.red(color)
                val g = Color.green(color)
                val b = Color.blue(color)
                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                output[row * width + column] = y.coerceIn(0, 255).toByte()
            }
        }

        if (semiPlanar) {
            var chromaIndex = ySize
            for (row in 0 until height step 2) {
                for (column in 0 until width step 2) {
                    val (u, v) = averageChroma(pixels, width, height, column, row)
                    output[chromaIndex++] = u.toByte()
                    output[chromaIndex++] = v.toByte()
                }
            }
        } else {
            var uIndex = ySize
            var vIndex = ySize + chromaSize
            for (row in 0 until height step 2) {
                for (column in 0 until width step 2) {
                    val (u, v) = averageChroma(pixels, width, height, column, row)
                    output[uIndex++] = u.toByte()
                    output[vIndex++] = v.toByte()
                }
            }
        }
        return output
    }

    private fun averageChroma(
        pixels: IntArray,
        width: Int,
        height: Int,
        x: Int,
        y: Int
    ): Pair<Int, Int> {
        var totalU = 0
        var totalV = 0
        var count = 0
        for (dy in 0..1) {
            for (dx in 0..1) {
                val px = (x + dx).coerceAtMost(width - 1)
                val py = (y + dy).coerceAtMost(height - 1)
                val color = pixels[py * width + px]
                val r = Color.red(color)
                val g = Color.green(color)
                val b = Color.blue(color)
                totalU += (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255)
                totalV += (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255)
                count++
            }
        }
        return Pair(totalU / count, totalV / count)
    }
}
