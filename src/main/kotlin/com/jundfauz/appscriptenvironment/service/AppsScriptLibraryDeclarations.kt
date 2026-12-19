package com.jundfauz.appscriptenvironment.service

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import java.nio.file.Files
import java.nio.file.Path

/**
 * The declaration of the name a client project calls a library by, such as `MASTER`, written by the plugin so the
 * library needs no `index.d.ts` of its own. In Apps Script that name comes from `appsscript.json`, which WebStorm does
 * not read; without a declaration `const { log } = MASTER` reports `MASTER` as unresolved.
 */
object AppsScriptLibraryDeclarations {

    private val IDENTIFIER = Regex("""[A-Za-z_$][\w$]*""")

    private val directory: Path
        get() = Path.of(PathManager.getSystemPath(), "apps-script-env", "declarations")

    /** The text of the declaration of [libraryName]: every global of the library, under that name. */
    fun declarationText(libraryName: String): String = "declare const $libraryName: typeof globalThis\n"

    /** Whether [url] is a declaration this object writes, which belongs to no library's own files. */
    fun isDeclarationUrl(url: String): Boolean {
        val path = runCatching { Path.of(VfsUtilCore.urlToPath(url)) }.getOrNull() ?: return false
        return path.parent == directory
    }

    /**
     * The URL of the declaration of [libraryName], written if missing or out of date and known to the VFS. Null when
     * the name is not a JavaScript identifier, or the file cannot be written.
     */
    fun ensureDeclarationUrl(libraryName: String): String? {
        if (!IDENTIFIER.matches(libraryName)) return null
        val file = directory.resolve("$libraryName.d.ts")
        val text = declarationText(libraryName)
        return runCatching {
            val written = !Files.isRegularFile(file) || Files.readString(file) != text
            if (written) {
                Files.createDirectories(directory)
                Files.writeString(file, text)
            }
            val virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file) ?: return null
            if (written) virtualFile.refresh(false, false)
            virtualFile.url
        }.getOrNull()
    }
}
