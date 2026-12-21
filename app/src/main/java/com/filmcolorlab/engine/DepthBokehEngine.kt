package com.filmcolorlab.engine

import android.graphics.Bitmap
import android.graphics.Color
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Generates a soft foreground confidence mask via ML Kit Subject Segmentation
 * for optical-style background bokeh in both Camera Portrait mode and Photo Editor.
 */
class DepthBokehEngine {

    private val segmenter = SubjectSegmentation.getClient(
        SubjectSegmenterOptions.Builder()
            .enableForegroundConfidenceMask()
            .build()
    )

    suspend fun generateForegroundMask(source: Bitmap): Bitmap? = suspendCancellableCoroutine { cont ->
        val input = InputImage.fromBitmap(source, 0)
        segmenter.process(input)
            .addOnSuccessListener { result ->
                val mask = result.foregroundConfidenceMask
                if (mask == null) {
                    cont.resume(null)
                    return@addOnSuccessListener
                }
                val w = source.width
                val h = source.height
                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val pixels = IntArray(w * h)
                mask.rewind()
                for (i in 0 until w * h) {
                    val conf = (mask.get().coerceIn(0f, 1f) * 255f).toInt()
                    pixels[i] = Color.argb(255, conf, conf, conf)
                }
                out.setPixels(pixels, 0, w, 0, 0, w, h)
                cont.resume(out)
            }
            .addOnFailureListener {
                cont.resume(null)
            }
    }

    fun close() {
        segmenter.close()
    }
}
