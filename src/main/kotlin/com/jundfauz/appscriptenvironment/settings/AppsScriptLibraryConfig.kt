package com.jundfauz.appscriptenvironment.settings

import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.Tag
import com.intellij.util.xmlb.annotations.XCollection
import com.intellij.webcore.libraries.ScriptingLibraryModel

enum class LibraryVisibility {
    GLOBAL,
    PROJECT;

    fun toLibraryLevel(): ScriptingLibraryModel.LibraryLevel = when (this) {
        GLOBAL -> ScriptingLibraryModel.LibraryLevel.GLOBAL
        PROJECT -> ScriptingLibraryModel.LibraryLevel.PROJECT
    }

    companion object {
        fun fromLibraryLevel(level: ScriptingLibraryModel.LibraryLevel): LibraryVisibility = when (level) {
            ScriptingLibraryModel.LibraryLevel.PROJECT -> PROJECT
            else -> GLOBAL
        }
    }
}

enum class LibraryFileType(val displayName: String) {
    DEBUG("Debug"),
    RELEASE("Release");

    override fun toString(): String = displayName
}

@Tag("file")
data class LibraryFileEntry(
    @Attribute("url")
    var url: String = "",
    @Attribute("type")
    var type: LibraryFileType = LibraryFileType.DEBUG,
    @Attribute("directory")
    var isDirectory: Boolean = false
) {
    fun displayName(): String {
        val path = VfsUtilCore.urlToPath(url).trimEnd('/', '\\')
        val idx = maxOf(path.lastIndexOf('/'), path.lastIndexOf('\\'))
        return if (idx >= 0 && idx < path.length - 1) path.substring(idx + 1) else path
    }

    fun systemPath(): String = FileUtil.toSystemDependentName(VfsUtilCore.urlToPath(url))

    fun deepCopy(): LibraryFileEntry = copy()
}

@Tag("library")
data class AppsScriptLibraryConfig(
    @Attribute("name")
    var name: String = "",
    @Attribute("visibility")
    var visibility: LibraryVisibility = LibraryVisibility.GLOBAL,
    @Attribute("autoEnable")
    var autoEnable: Boolean = true,
    @XCollection(propertyElementName = "files")
    var files: MutableList<LibraryFileEntry> = mutableListOf(),
    @XCollection(propertyElementName = "docUrls", elementName = "url", valueAttributeName = "value")
    var docUrls: MutableList<String> = mutableListOf()
) {
    fun sourceFileUrls(): List<String> =
        files.filter { it.isDirectory || it.type == LibraryFileType.DEBUG }
            .map { it.url }
            .distinct()

    fun compactFileUrls(): List<String> =
        files.filter { !it.isDirectory && it.type == LibraryFileType.RELEASE }
            .map { it.url }
            .distinct()

    fun deepCopy(): AppsScriptLibraryConfig = AppsScriptLibraryConfig(
        name = name,
        visibility = visibility,
        autoEnable = autoEnable,
        files = files.map { it.deepCopy() }.toMutableList(),
        docUrls = docUrls.toMutableList()
    )
}
