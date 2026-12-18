package app.gradx

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
import android.graphics.Bitmap

/**
 * Initial GraXpert-style inference pipeline from the supplied GradX starter.
 * Validate tensor layout, normalization, and correction against the exact upstream
 * model release before relying on scientific results.
 */
class GradientRemover(modelPath: String) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = env.createSession(modelPath, OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(4)
    })

    companion object { const val N = 256; const val SCALE = 0.04f }

    private fun median(values: FloatArray): Float {
        values.sort()
        return values[values.size / 2]
    }

    fun process(src: Bitmap, divide: Boolean): Bitmap {
        val w = src.width
        val h = src.height
        require(w > 0 && h > 0)
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        fun channel(pixel: Int, c: Int) = ((pixel shr (16 - 8 * c)) and 0xFF) / 255f

        val med = FloatArray(3)
        val mad = FloatArray(3)
        val count = ((h + 3) / 4) * ((w + 3) / 4)
        for (c in 0..2) {
            val samples = FloatArray(count)
            var i = 0
            for (y in 0 until h step 4) for (x in 0 until w step 4) {
                samples[i++] = channel(pixels[y * w + x], c)
            }
            med[c] = median(samples.copyOf())
            for (j in samples.indices) samples[j] = kotlin.math.abs(samples[j] - med[c])
            mad[c] = maxOf(median(samples), 1e-6f)
        }

        val input = FloatArray(N * N * 3)
        for (ty in 0 until N) {
            val y0 = ty * h / N
            val y1 = maxOf(y0 + 1, (ty + 1) * h / N)
            for (tx in 0 until N) {
                val x0 = tx * w / N
                val x1 = maxOf(x0 + 1, (tx + 1) * w / N)
                val sums = FloatArray(3)
                for (y in y0 until y1) for (x in x0 until x1) {
                    val p = pixels[y * w + x]
                    for (c in 0..2) sums[c] += channel(p, c)
                }
                val n = ((y1 - y0) * (x1 - x0)).toFloat()
                for (c in 0..2) input[(ty * N + tx) * 3 + c] =
                    (sums[c] / n - med[c]) / mad[c] * SCALE
            }
        }

        val background = Array(3) { FloatArray(N * N) }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input),
            longArrayOf(1, N.toLong(), N.toLong(), 3)).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                val output = result[0].value as Array<Array<Array<FloatArray>>>
                for (y in 0 until N) for (x in 0 until N) for (c in 0..2) {
                    background[c][y * N + x] =
                        output[0][y][x][c] / SCALE * mad[c] + med[c]
                }
            }
        }
        val bgMedian = FloatArray(3) { median(background[it].copyOf()) }
        val bgMean = FloatArray(3) { background[it].average().toFloat() }

        val x0s = IntArray(w)
        val x1s = IntArray(w)
        val wxs = FloatArray(w)
        for (x in 0 until w) {
            val f = ((x + 0.5f) * N / w - 0.5f).coerceIn(0f, N - 1f)
            x0s[x] = f.toInt()
            x1s[x] = minOf(x0s[x] + 1, N - 1)
            wxs[x] = f - x0s[x]
        }

        val outputPixels = IntArray(w * h)
        for (y in 0 until h) {
            val fy = ((y + 0.5f) * N / h - 0.5f).coerceIn(0f, N - 1f)
            val y0 = fy.toInt()
            val y1 = minOf(y0 + 1, N - 1)
            val wy = fy - y0
            for (x in 0 until w) {
                val p = pixels[y * w + x]
                var out = 0xFF shl 24
                for (c in 0..2) {
                    val b = background[c]
                    val top = b[y0 * N + x0s[x]] * (1 - wxs[x]) +
                        b[y0 * N + x1s[x]] * wxs[x]
                    val bottom = b[y1 * N + x0s[x]] * (1 - wxs[x]) +
                        b[y1 * N + x1s[x]] * wxs[x]
                    val bg = top * (1 - wy) + bottom * wy
                    val corrected = if (divide) {
                        channel(p, c) / maxOf(bg, 1e-4f) * bgMean[c]
                    } else {
                        channel(p, c) - bg + bgMedian[c]
                    }
                    out = out or ((corrected.coerceIn(0f, 1f) * 255f + 0.5f)
                        .toInt() shl (16 - 8 * c))
                }
                outputPixels[y * w + x] = out
            }
        }
        return Bitmap.createBitmap(outputPixels, w, h, Bitmap.Config.ARGB_8888)
    }

    override fun close() = session.close()
}
