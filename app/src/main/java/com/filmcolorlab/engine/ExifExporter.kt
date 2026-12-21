package com.filmcolorlab.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.filmcolorlab.model.EditParameters
import com.filmcolorlab.model.FilmProfile
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ExifExporter {

    enum class ExportFormat(val mime: String, val ext: String) {
        JPEG_100("image/jpeg", "jpg"),
        JPEG_95("image/jpeg", "jpg"),
        PNG("image/png", "png")
    }

    fun saveProcessedBitmap(
        context: Context,
        bitmap: Bitmap,
        profile: FilmProfile,
        params: EditParameters,
        format: ExportFormat = ExportFormat.JPEG_95,
        sourceExifUri: Uri? = null
    ): Result<Uri> = runCatching {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "FCL_${profile.brand.name}_${profile.id}_$timestamp.${format.ext}"

        // 1. Write compressed image + EXIF to a private temp file first (100% reliable on all Android versions)
        val tempFile = File(context.cacheDir, "export_$timestamp.${format.ext}")
        try {
            tempFile.outputStream().use { out ->
                val ok = when (format) {
                    ExportFormat.JPEG_100 -> bitmap.compress(Bitmap.CompressFormat.JPEG, 100, out)
                    ExportFormat.JPEG_95 -> bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                    ExportFormat.PNG -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (!ok) error("Bitmap compression failed")
            }

            // 2. Write EXIF directly on the local temp file (no MediaStore rw descriptor issues)
            if (format != ExportFormat.PNG) {
                runCatching {
                    val outExif = ExifInterface(tempFile.absolutePath)
                    sourceExifUri?.let { srcUri ->
                        context.contentResolver.openInputStream(srcUri)?.use { srcIn ->
                            val srcExif = ExifInterface(srcIn)
                            listOf(
                                ExifInterface.TAG_F_NUMBER,
                                ExifInterface.TAG_EXPOSURE_TIME,
                                ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
                                ExifInterface.TAG_FOCAL_LENGTH,
                                ExifInterface.TAG_DATETIME_ORIGINAL
                            ).forEach { tag ->
                                srcExif.getAttribute(tag)?.let { outExif.setAttribute(tag, it) }
                            }
                        }
                    }
                    outExif.setAttribute(
                        ExifInterface.TAG_SOFTWARE,
                        "FilmColorLab (${profile.brand.displayName} - ${profile.name})"
                    )
                    outExif.setAttribute(
                        ExifInterface.TAG_USER_COMMENT,
                        "Profile=${profile.id};Intensity=${params.intensity};EV=${params.exposureEv};Grain=${profile.grain.amount + params.grainOffset}"
                    )
                    outExif.saveAttributes()
                }
            }

            // 3. Publish cleanly to MediaStore Pictures/FilmColorLab
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, format.mime)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/FilmColorLab")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }

            val outUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore insert failed")

            resolver.openOutputStream(outUri)?.use { out ->
                tempFile.inputStream().use { input -> input.copyTo(out) }
            } ?: error("Unable to open MediaStore output stream")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                resolver.update(outUri, done, null, null)
            }
            outUri
        } finally {
            tempFile.delete()
        }
    }
}
