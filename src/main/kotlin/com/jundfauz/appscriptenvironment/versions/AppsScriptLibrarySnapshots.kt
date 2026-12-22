package com.jundfauz.appscriptenvironment.versions

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import org.jetbrains.annotations.TestOnly
import java.nio.file.Files
import java.nio.file.Path

/**
 * The code of library versions, downloaded once with clasp and shared by all projects. A version in Apps Script never
 * changes, so a downloaded one is never out of date.
 */
object AppsScriptLibrarySnapshots {

    @Volatile
    var clasp: ClaspClient = ClaspCli
        @TestOnly set

    private val root: Path
        get() = Path.of(PathManager.getSystemPath(), "apps-script-env", "versions")

    fun directory(scriptId: String, version: Int): Path = root.resolve(scriptId).resolve(version.toString())

    fun url(scriptId: String, version: Int): String =
        VfsUtilCore.pathToUrl(directory(scriptId, version).toString().replace('\\', '/'))

    fun isSnapshotUrl(url: String): Boolean =
        runCatching { Path.of(VfsUtilCore.urlToPath(url)).startsWith(root) }.getOrDefault(false)

    fun isDownloaded(scriptId: String, version: Int): Boolean = Files.isDirectory(directory(scriptId, version))

    /** Downloads the version unless it already is. Throws [ClaspException] when clasp cannot. */
    @Synchronized
    fun download(scriptId: String, version: Int) {
        if (isDownloaded(scriptId, version)) return
        val target = directory(scriptId, version)
        try {
            Files.createDirectories(target.parent)
            // Moved into place when complete, so a download that was cut off is never used.
            val staging = Files.createTempDirectory(target.parent, ".download-")
            try {
                clasp.download(scriptId, version, staging)
                Files.move(staging, target)
            } finally {
                if (Files.exists(staging)) NioFiles.deleteRecursively(staging)
            }
        } catch (e: java.io.IOException) {
            throw ClaspException(ClaspProblem.FAILED, "Cannot save the library: ${e.message}")
        }
    }

    /** Makes the files of a downloaded version known to the IDE. Not allowed under a read lock. */
    fun refreshFiles(scriptId: String, version: Int) {
        val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory(scriptId, version)) ?: return
        VfsUtil.markDirtyAndRefresh(false, true, true, file)
    }
}
