package com.jundfauz.appscriptenvironment.settings

import com.intellij.util.xmlb.annotations.Attribute
import com.intellij.util.xmlb.annotations.Tag

/** The version of the managed library [library] that a project uses in place of the library's own files. */
@Tag("pin")
data class LibraryPin(
    @Attribute("library")
    var library: String = "",
    @Attribute("scriptId")
    var scriptId: String = "",
    @Attribute("version")
    var version: Int = 0
) {
    /** The name of this version in WebStorm's JavaScript libraries, next to [library] itself. */
    val modelName: String get() = "$library@$version"
}
