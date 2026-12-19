package app.gradx

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    private var remover: GradientRemover? = null
    private var source: Bitmap? = null
    private var result: Bitmap? = null
    private lateinit var preview: ImageView
    private lateinit var status: TextView
    private lateinit var empty: TextView

    private val pickModel = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { loadModel(it) }
    }
    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let {
            try {
                contentResolver.openInputStream(it)?.use { stream ->
                    source = BitmapFactory.decodeStream(stream)
                }
                result = null
                preview.setImageBitmap(source)
                empty.visibility = if (source == null) android.view.View.VISIBLE else android.view.View.GONE
                say(source?.let { bmp -> "Image loaded: ${bmp.width} × ${bmp.height}" } ?: "Could not decode image.")
            } catch (e: Exception) {
                say("Image error: ${e.message}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        preview = findViewById(R.id.preview)
        status = findViewById(R.id.status)
        empty = findViewById(R.id.empty)
        val divide = findViewById<CheckBox>(R.id.divide)

        findViewById<Button>(R.id.btnModel).setOnClickListener {
            pickModel.launch(arrayOf("application/octet-stream", "*/*"))
        }
        findViewById<Button>(R.id.btnImage).setOnClickListener { pickImage.launch("image/*") }
        findViewById<Button>(R.id.btnSave).setOnClickListener { save("PNG") }
        findViewById<Button>(R.id.btnJpeg).setOnClickListener { save("JPEG") }
        findViewById<Button>(R.id.btnTiff).setOnClickListener { save("TIFF") }
        findViewById<Button>(R.id.btnRun).setOnClickListener {
            val engine = remover
            val input = source
            if (engine == null || input == null) {
                say("Load a compatible ONNX model and image first.")
                return@setOnClickListener
            }
            val useDivision = divide.isChecked
            say("Processing…")
            thread {
                try {
                    val corrected = engine.process(input, useDivision)
                    runOnUiThread {
                        result = corrected
                        preview.setImageBitmap(corrected)
                        empty.visibility = android.view.View.GONE
                        say("Processing complete. Choose PNG, JPEG, or TIFF to export.")
                    }
                } catch (e: Throwable) {
                    runOnUiThread { say("Processing failed: ${e.message}") }
                }
            }
        }

        val bundledModel = File(filesDir, "model.onnx")
        thread {
            try {
                if (!bundledModel.exists() && assets.list("")?.contains("model.onnx") == true) {
                    val temporary = File(filesDir, "model.tmp")
                    assets.open("model.onnx").use { input ->
                        temporary.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (!temporary.renameTo(bundledModel)) temporary.copyTo(bundledModel, overwrite = true)
                }
                if (bundledModel.exists()) {
                    remover = GradientRemover(bundledModel.absolutePath)
                    runOnUiThread { say("Model ready. Choose an image.") }
                } else {
                    runOnUiThread { say("Choose a compatible GraXpert ONNX model.") }
                }
            } catch (e: Throwable) {
                runOnUiThread { say("Model initialization failed: ${e.message}") }
            }
        }
    }

    private fun loadModel(uri: Uri) {
        say("Copying and loading model…")
        thread {
            try {
                val file = File(filesDir, "model.onnx")
                contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                } ?: error("Cannot open selected model")
                val newEngine = GradientRemover(file.absolutePath)
                remover?.close()
                remover = newEngine
                runOnUiThread { say("Model ready.") }
            } catch (e: Throwable) {
                runOnUiThread { say("Model load failed: ${e.message}") }
            }
        }
    }

    private fun save(format: String) {
        val bitmap = result ?: return say("No processed image to export.")
        val extension = when (format) { "JPEG" -> "jpg"; "TIFF" -> "tif"; else -> "png" }
        val mime = when (format) { "JPEG" -> "image/jpeg"; "TIFF" -> "image/tiff"; else -> "image/png" }
        say("Exporting $format…")
        thread {
            var uri: Uri? = null
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "gradx_${System.currentTimeMillis()}.$extension")
                    put(MediaStore.Images.Media.MIME_TYPE, mime)
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/GradX")
                }
                uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("Could not create gallery entry")
                val saved = contentResolver.openOutputStream(uri!!)?.use { output ->
                    when (format) {
                        "JPEG" -> bitmap.compress(Bitmap.CompressFormat.JPEG, 95, output)
                        "TIFF" -> { writeTiff(bitmap, output); true }
                        else -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                    }
                } ?: false
                if (!saved) error("Encoder returned false")
                runOnUiThread { say("$format exported to Pictures/GradX.") }
            } catch (e: Throwable) {
                uri?.let { contentResolver.delete(it, null, null) }
                runOnUiThread { say("$format export failed: ${e.message}") }
            }
        }
    }

    /** Writes a baseline, little-endian, uncompressed 8-bit RGB TIFF. */
    private fun writeTiff(bitmap: Bitmap, output: OutputStream) {
        val width = bitmap.width
        val height = bitmap.height
        val entries = 11
        val ifdOffset = 8
        val bitsOffset = ifdOffset + 2 + entries * 12 + 4
        val pixelOffset = bitsOffset + 6
        val pixelBytes = width.toLong() * height.toLong() * 3L
        require(pixelBytes <= 0xFFFFFFFFL - pixelOffset) { "Image is too large for classic TIFF." }

        val header = ByteBuffer.allocate(pixelOffset).order(ByteOrder.LITTLE_ENDIAN)
        header.put('I'.code.toByte()).put('I'.code.toByte())
        header.putShort(42.toShort()).putInt(ifdOffset)
        header.position(ifdOffset)
        header.putShort(entries.toShort())
        fun entry(tag: Int, type: Int, count: Long, value: Long) {
            header.putShort(tag.toShort())
            header.putShort(type.toShort())
            header.putInt(count.toInt())
            header.putInt(value.toInt())
        }
        entry(256, 4, 1, width.toLong())       // ImageWidth
        entry(257, 4, 1, height.toLong())      // ImageLength
        entry(258, 3, 3, bitsOffset.toLong())  // BitsPerSample
        entry(259, 3, 1, 1)                    // No compression
        entry(262, 3, 1, 2)                    // RGB
        entry(273, 4, 1, pixelOffset.toLong()) // StripOffsets
        entry(277, 3, 1, 3)                    // SamplesPerPixel
        entry(278, 4, 1, height.toLong())      // RowsPerStrip
        entry(279, 4, 1, pixelBytes)           // StripByteCounts
        entry(284, 3, 1, 1)                    // Chunky planar layout
        entry(296, 3, 1, 2)                    // Inches
        header.putInt(0) // next IFD
        header.position(bitsOffset)
        header.putShort(8.toShort()).putShort(8.toShort()).putShort(8.toShort())
        output.write(header.array())

        val row = IntArray(width)
        val rgb = ByteArray(width * 3)
        for (y in 0 until height) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            var p = 0
            for (pixel in row) {
                rgb[p++] = ((pixel shr 16) and 0xFF).toByte()
                rgb[p++] = ((pixel shr 8) and 0xFF).toByte()
                rgb[p++] = (pixel and 0xFF).toByte()
            }
            output.write(rgb)
        }
    }

    private fun say(message: String) {
        runOnUiThread { status.text = message }
    }

    override fun onDestroy() {
        remover?.close()
        remover = null
        super.onDestroy()
    }
}
