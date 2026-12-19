package com.jundfauz.appscriptenvironment.service

import com.intellij.lang.javascript.ecmascript6.TypeScriptUtil
import com.intellij.openapi.vfs.LocalFileSystem
import java.nio.file.Files
import kotlin.io.path.name

/**
 * The built-in types of ES2020, the JavaScript version of the Apps Script V8 runtime, as a JavaScript library. WebStorm
 * reads them from `"lib": ["ES2020"]` in a tsconfig.json; this library gives a project the same types without one.
 */
object AppsScriptEcmaScriptLibrary {

    const val LIBRARY_NAME = "Apps Script ES2020"

    private val LIB_FILE = Regex("""lib\.es20(1[5-9]|20)(\.[\w.]+)?\.d\.ts""")

    /**
     * The URLs of the `lib.es2015*.d.ts` to `lib.es2020*.d.ts` files bundled with WebStorm, without the `.full` files,
     * which add the DOM. Each file is found in the VFS, refreshing it if needed: call outside a read action that is not
     * a write action.
     */
    fun libraryFileUrls(): List<String> {
        val folder = runCatching { TypeScriptUtil.getTypeScriptExternalFolderFile() }.getOrNull() ?: return emptyList()
        if (!Files.isDirectory(folder)) return emptyList()
        val files = Files.list(folder).use { stream ->
            stream.filter { LIB_FILE.matches(it.name) && !it.name.endsWith(".full.d.ts") }.sorted().toList()
        }
        val fileSystem = LocalFileSystem.getInstance()
        return files.mapNotNull { fileSystem.refreshAndFindFileByNioFile(it)?.url }
    }
}
