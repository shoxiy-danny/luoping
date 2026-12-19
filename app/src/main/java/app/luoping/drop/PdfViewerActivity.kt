package app.luoping.drop

import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File

class PdfViewerActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_pdf)
        val path = intent.getStringExtra("path") ?: return finish()
        val view = findViewById<PdfScrollView>(R.id.doc)
        try {
            val descriptor = ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(descriptor)
            view.setDocument(renderer, descriptor)
        } catch (_: Exception) {
            Toast.makeText(this, "打不开这个 PDF", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onDestroy() {
        findViewById<PdfScrollView>(R.id.doc).release()
        super.onDestroy()
    }
}
