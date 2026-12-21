package com.filmcolorlab.data

import android.content.Context
import android.net.Uri
import com.filmcolorlab.model.FilmProfile
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class ProfileRepository(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val customRecipesDir: File
        get() = File(context.filesDir, "custom_recipes").apply { mkdirs() }

    private val customLutsDir: File
        get() = File(context.filesDir, "custom_luts").apply { mkdirs() }

    fun loadAllProfiles(): List<FilmProfile> {
        val builtIn = loadBuiltInProfiles()
        val custom = loadCustomRecipes()
        return builtIn + custom
    }

    fun loadBuiltInProfiles(): List<FilmProfile> {
        val text = context.assets.open("profiles/film_profiles.json").bufferedReader().use { it.readText() }
        return json.decodeFromString(text)
    }

    fun loadCustomRecipes(): List<FilmProfile> {
        return customRecipesDir.listFiles { f -> f.extension == "json" }
            ?.mapNotNull { file ->
                runCatching { json.decodeFromString<FilmProfile>(file.readText()) }.getOrNull()
            }
            ?.sortedBy { it.name }
            ?: emptyList()
    }

    fun saveCustomRecipe(profile: FilmProfile): File {
        val safeName = profile.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val file = File(customRecipesDir, "$safeName.json")
        file.writeText(json.encodeToString(profile))
        return file
    }

    fun deleteCustomRecipe(profileId: String): Boolean {
        val safeName = profileId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return File(customRecipesDir, "$safeName.json").delete()
    }

    fun exportRecipeToJson(profile: FilmProfile): String = json.encodeToString(profile)

    fun importRecipeFromUri(uri: Uri): Result<FilmProfile> = runCatching {
        val raw = context.contentResolver.openInputStream(uri)
            ?.bufferedReader()
            ?.use { it.readText() }
            ?: error("Unable to read recipe file")
        val parsed = json.decodeFromString<FilmProfile>(raw)
        saveCustomRecipe(parsed)
        parsed
    }

    fun importCubeLutFromUri(uri: Uri, displayName: String): Result<File> = runCatching {
        val safeName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .let { if (it.endsWith(".cube", ignoreCase = true)) it else "$it.cube" }
        val dest = File(customLutsDir, safeName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        } ?: error("Unable to read .cube LUT file")
        dest
    }
}
