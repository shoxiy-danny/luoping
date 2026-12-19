package app.luoping.drop

import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class ImageViewerActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_image)
        val path = intent.getStringExtra("path") ?: return finish()
        val name = intent.getStringExtra("name") ?: ""
        findViewById<TextView>(R.id.caption).text = name
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        val maxSide = 4096
        var sample = 1
        val w = opts.outWidth
        val h = opts.outHeight
        while (w / sample > maxSide || h / sample > maxSide) sample *= 2
        val bmp = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        if (bmp == null) {
            findViewById<TextView>(R.id.caption).text = "打不开这张图"
            return
        }
        findViewById<ZoomImageView>(R.id.image).setImageBitmap(bmp)
    }
}
