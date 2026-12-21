package com.filmcolorlab.engine

import android.content.Context
import android.opengl.GLES30
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class CubeLutData(
    val title: String,
    val size: Int,
    val rgbData: FloatArray
)

object CubeLutParser {

    fun parseFromAssets(context: Context, assetPath: String): CubeLutData {
        return context.assets.open(assetPath).use { parse(it) }
    }

    fun parseFromFile(file: File): CubeLutData {
        return file.inputStream().use { parse(it) }
    }

    fun parse(inputStream: InputStream): CubeLutData {
        var title = "Untitled LUT"
        var size = 0
        val values = ArrayList<Float>(33 * 33 * 33 * 3)

        BufferedReader(InputStreamReader(inputStream)).use { reader ->
            reader.lineSequence().forEach { rawLine ->
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) return@forEach
                when {
                    line.startsWith("TITLE", ignoreCase = true) -> {
                        title = line.substringAfter("TITLE").trim().trim('"')
                    }
                    line.startsWith("LUT_3D_SIZE", ignoreCase = true) -> {
                        size = line.split(Regex("\\s+")).getOrNull(1)?.toIntOrNull() ?: 0
                    }
                    line.startsWith("DOMAIN_MIN", ignoreCase = true) ||
                    line.startsWith("DOMAIN_MAX", ignoreCase = true) ||
                    line.startsWith("LUT_1D_SIZE", ignoreCase = true) -> {
                        // Standard domain [0,1] assumed for camera display LUTs
                    }
                    else -> {
                        val parts = line.split(Regex("\\s+"))
                        if (parts.size >= 3) {
                            val r = parts[0].toFloatOrNull()
                            val g = parts[1].toFloatOrNull()
                            val b = parts[2].toFloatOrNull()
                            if (r != null && g != null && b != null) {
                                values.add(r.coerceIn(0f, 1f))
                                values.add(g.coerceIn(0f, 1f))
                                values.add(b.coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }
        }

        require(size > 1) { "Invalid .cube file: LUT_3D_SIZE missing or <= 1" }
        val expected = size * size * size * 3
        require(values.size >= expected) {
            "Incomplete .cube LUT: expected $expected floats for ${size}^3, found ${values.size}"
        }

        val data = FloatArray(expected) { values[it] }
        return CubeLutData(title = title, size = size, rgbData = data)
    }

    /**
     * Uploads a parsed 3D LUT into an OpenGL ES 3.0 GL_TEXTURE_3D using GL_RGB16F for smooth precision.
     */
    fun uploadToGlTexture3D(lut: CubeLutData): Int {
        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        val texId = texIds[0]

        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)

        val buffer = ByteBuffer.allocateDirect(lut.rgbData.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        buffer.put(lut.rgbData)
        buffer.position(0)

        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D,
            0,
            GLES30.GL_RGB16F,
            lut.size,
            lut.size,
            lut.size,
            0,
            GLES30.GL_RGB,
            GLES30.GL_FLOAT,
            buffer
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        return texId
    }
}
