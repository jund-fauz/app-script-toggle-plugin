package com.jundfauz.appscriptenvironment.versions

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile

/** A library listed in `appsscript.json`. [version] is null when the project runs the library's latest code (HEAD). */
data class ManifestLibrary(val name: String, val scriptId: String, val version: Int?)

/** Reads and changes the libraries of `appsscript.json`, the file that decides which version Apps Script runs. */
object AppsScriptManifest {

    const val FILE_NAME = "appsscript.json"
    const val CLASP_FILE_NAME = ".clasp.json"

    /** Also keeps a script id out of file paths and command lines unless it looks like one. */
    private val SCRIPT_ID = Regex("""\w[\w-]*""")

    /** The manifest of [project]: in the `rootDir` of `.clasp.json`, the project folder, or its `src`. */
    fun findFile(project: Project): VirtualFile? {
        val root = project.guessProjectDir() ?: return null
        val claspRoot = root.findChild(CLASP_FILE_NAME)?.let { file ->
            val json = runCatching { parseObject(VfsUtilCore.loadText(file)) }.getOrNull()
            json?.string("rootDir") ?: json?.string("srcDir")
        }
        return sequenceOf(claspRoot?.replace('\\', '/')?.removePrefix("./"), "", "src")
            .filterNotNull()
            .mapNotNull { root.findFileByRelativePath(it)?.findChild(FILE_NAME) }
            .firstOrNull()
    }

    fun parseLibraries(text: String): List<ManifestLibrary> = runCatching {
        val libraries = parseObject(text)?.getAsJsonObject("dependencies")?.getAsJsonArray("libraries")
        libraries?.toList().orEmpty().mapNotNull { element ->
            val library = element as? JsonObject ?: return@mapNotNull null
            val name = library.string("userSymbol") ?: return@mapNotNull null
            val scriptId = library.string("libraryId")?.takeIf(SCRIPT_ID::matches) ?: return@mapNotNull null
            val developmentMode = library.string("developmentMode").toBoolean()
            val version = library.string("version")?.toIntOrNull()?.takeIf { it > 0 && !developmentMode }
            ManifestLibrary(name, scriptId, version)
        }
    }.getOrDefault(emptyList())

    /** The names of the advanced services the manifest turns on, such as `Sheets`. */
    fun parseServices(text: String): List<String> = runCatching {
        val services = parseObject(text)?.getAsJsonObject("dependencies")?.getAsJsonArray("enabledAdvancedServices")
        services?.toList().orEmpty().mapNotNull { (it as? JsonObject)?.string("userSymbol") }
    }.getOrDefault(emptyList())

    /**
     * [text] with the library [name] on [version], or on HEAD when null. The rest keeps its formatting. Null when the
     * library's entry cannot be changed.
     */
    fun withVersion(text: String, name: String, version: Int?): String? {
        val symbol = Regex(""""userSymbol"\s*:\s*"${Regex.escape(name)}"""")
        val entry = Regex("""\{[^{}]*\}""").findAll(text).firstOrNull { symbol.containsMatchIn(it.value) } ?: return null
        val changed = entry.value
            .withProperty("version", "\"${version ?: 0}\"")
            .withProperty("developmentMode", "${version == null}")
        val result = text.replaceRange(entry.range, changed)
        return result.takeIf { new -> parseLibraries(new).any { it.name == name && it.version == version } }
    }

    private fun String.withProperty(key: String, value: String): String {
        val property = Regex("""("$key"\s*:\s*)("[^"]*"|[^\s,}]+)""").find(this)
        if (property != null) return replaceRange(property.range, property.groupValues[1] + value)
        // Added in front of the first property, with the same whitespace.
        val indent = drop(1).takeWhile { it.isWhitespace() }
        return "{$indent\"$key\": $value,${drop(1)}"
    }

    private fun parseObject(text: String): JsonObject? = JsonParser.parseString(text) as? JsonObject

    private fun JsonObject.string(key: String): String? =
        get(key)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
}
