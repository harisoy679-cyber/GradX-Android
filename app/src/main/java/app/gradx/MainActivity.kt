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
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    private var remover: GradientRemover? = null
    private var source: Bitmap? = null
    private var result: Bitmap? = null
    private lateinit var preview: ImageView
    private lateinit var status: TextView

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
        val divide = findViewById<CheckBox>(R.id.divide)

        findViewById<Button>(R.id.btnModel).setOnClickListener {
            pickModel.launch(arrayOf("application/octet-stream", "*/*"))
        }
        findViewById<Button>(R.id.btnImage).setOnClickListener { pickImage.launch("image/*") }
        findViewById<Button>(R.id.btnSave).setOnClickListener { save() }
        findViewById<Button>(R.id.btnRun).setOnClickListener {
            val engine = remover
            val input = source
            if (engine == null || input == null) {
                say("Load a compatible ONNX model and image first.")
                return@setOnClickListener
            }
            say("Processing…")
            thread {
                try {
                    val corrected = engine.process(input, divide.isChecked)
                    runOnUiThread {
                        result = corrected
                        preview.setImageBitmap(corrected)
                        say("Processing complete.")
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

    private fun save() {
        val bitmap = result ?: return say("No processed image to save.")
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "gradx_${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/GradX")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return say("Could not create gallery entry.")
        val saved = contentResolver.openOutputStream(uri)?.use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        } ?: false
        say(if (saved) "Saved to Pictures/GradX." else "Image save failed.")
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
