package com.filmcolorlab.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.filmcolorlab.model.EditParameters
import com.filmcolorlab.model.FilmProfile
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

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, format.mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/FilmColorLab")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val outUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore insert failed")

        resolver.openOutputStream(outUri)?.use { out ->
            when (format) {
                ExportFormat.JPEG_100 -> bitmap.compress(Bitmap.CompressFormat.JPEG, 100, out)
                ExportFormat.JPEG_95 -> bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                ExportFormat.PNG -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } ?: error("Unable to open output stream")

        // Write EXIF metadata (JPEG supports full EXIF tags)
        if (format != ExportFormat.PNG) {
            resolver.openFileDescriptor(outUri, "rw")?.use { pfd ->
                val outExif = ExifInterface(pfd.fileDescriptor)
                sourceExifUri?.let { srcUri ->
                    resolver.openInputStream(srcUri)?.use { srcIn ->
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
                outExif.setAttribute(ExifInterface.TAG_SOFTWARE, "FilmColorLab (${profile.brand.displayName} - ${profile.name})")
                outExif.setAttribute(
                    ExifInterface.TAG_USER_COMMENT,
                    "Profile=${profile.id};Intensity=${params.intensity};EV=${params.exposureEv};MicroContrast=${profile.optics.microContrast + params.microContrastOffset};Grain=${profile.grain.amount + params.grainOffset}"
                )
                outExif.saveAttributes()
            }
        }

        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(outUri, values, null, null)
        outUri
    }
}
