package com.jundfauz.appscriptenvironment.versions

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.openapi.util.SystemInfo
import com.intellij.util.EnvironmentUtil
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

enum class ClaspProblem(val title: String) {
    MISSING("clasp is not installed"),
    OUTDATED("clasp is older than version 3"),
    NOT_LOGGED_IN("clasp is not logged in"),
    API_DISABLED("The Apps Script API is turned off for your account"),
    FAILED("clasp failed");

    /** Whether the steps of the setup guide solve it. */
    val needsSetup: Boolean get() = this != FAILED
}

class ClaspException(val problem: ClaspProblem, message: String = problem.title) : Exception(message)

/** A version of a library that exists in Apps Script. */
data class LibraryVersion(val number: Int, val description: String)

interface ClaspClient {
    /** Throws [ClaspException] unless clasp is installed, recent enough, and logged in. */
    fun checkSetup()

    fun listVersions(scriptId: String): List<LibraryVersion>

    /** Writes the files of [version] of the script to the existing, empty [directory]. */
    fun download(scriptId: String, version: Int, directory: Path)
}

/** Runs the user's own clasp (https://github.com/google/clasp), with the account it is logged in to. */
object ClaspCli : ClaspClient {

    private const val MIN_MAJOR_VERSION = 3
    private const val TIMEOUT_MS = 90_000

    override fun checkSetup() {
        val major = run(listOf("--version")).trim().substringBefore('.').toIntOrNull()
        if (major != null && major < MIN_MAJOR_VERSION) throw ClaspException(ClaspProblem.OUTDATED)
        val user = JsonParser.parseString(run(listOf("show-authorized-user", "--json"))) as? JsonObject
        if (user?.get("loggedIn")?.asBoolean == false) throw ClaspException(ClaspProblem.NOT_LOGGED_IN)
    }

    override fun listVersions(scriptId: String): List<LibraryVersion> =
        parseVersions(run(listOf("list-versions", scriptId, "--json")))

    override fun download(scriptId: String, version: Int, directory: Path) {
        val projectFile = directory.resolve(AppsScriptManifest.CLASP_FILE_NAME)
        val project = JsonObject().apply {
            addProperty("scriptId", scriptId)
            addProperty("rootDir", "")
        }
        Files.writeString(projectFile, project.toString())
        run(listOf("pull", "--versionNumber", version.toString(), "--json"), directory)
        Files.delete(projectFile)
    }

    fun parseVersions(json: String): List<LibraryVersion> = try {
        JsonParser.parseString(json).asJsonArray.map { it.asJsonObject }.map {
            LibraryVersion(it.get("versionNumber").asInt, it.get("description")?.asString.orEmpty())
        }.sortedByDescending { it.number }
    } catch (e: RuntimeException) {
        throw ClaspException(ClaspProblem.FAILED, "clasp returned an unexpected list of versions")
    }

    /** What a failed clasp run with [output] means. */
    fun failure(output: String): ClaspException {
        val message = output.trim()
        val problem = when {
            listOf("No credentials", "invalid_grant", "invalid_rapt", "not logged in", "Could not read API credentials")
                .any { message.contains(it, ignoreCase = true) } -> ClaspProblem.NOT_LOGGED_IN
            message.contains("has not enabled the Apps Script API", ignoreCase = true) -> ClaspProblem.API_DISABLED
            message.contains("unknown command", ignoreCase = true) ||
                message.contains("unknown option", ignoreCase = true) -> ClaspProblem.OUTDATED
            else -> ClaspProblem.FAILED
        }
        if (problem != ClaspProblem.FAILED) return ClaspException(problem)
        return ClaspException(problem, message.lines().last().take(300).ifBlank { problem.title })
    }

    private fun run(arguments: List<String>, directory: Path? = null): String {
        val folders = searchFolders()
        val executable = findExecutable(folders) ?: throw ClaspException(ClaspProblem.MISSING)
        val environment = EnvironmentUtil.getEnvironmentMap()
        val pathKey = environment.keys.firstOrNull { it.equals("PATH", ignoreCase = true) } ?: "PATH"
        val command = GeneralCommandLine(listOf(executable.path) + arguments)
            .withCharset(Charsets.UTF_8)
            // clasp is a Node.js script, and node is often next to it instead of on the PATH the IDE was started with.
            .withEnvironment(pathKey, folders.joinToString(File.pathSeparator))
            .withWorkingDirectory(directory ?: Path.of(System.getProperty("user.home")))
        val result = try {
            CapturingProcessHandler(command).runProcess(TIMEOUT_MS)
        } catch (e: com.intellij.execution.ExecutionException) {
            throw ClaspException(ClaspProblem.FAILED, e.message ?: ClaspProblem.FAILED.title)
        }
        if (result.isTimeout) throw ClaspException(ClaspProblem.FAILED, "clasp did not answer in time")
        if (result.exitCode != 0) throw failure(result.stderr.ifBlank { result.stdout })
        return result.stdout
    }

    private fun findExecutable(folders: List<String>): File? {
        // On Windows the file without an extension is a shell script, which cannot be started directly.
        val names = if (SystemInfo.isWindows) listOf("clasp.exe", "clasp.cmd") else listOf("clasp")
        return folders.asSequence().flatMap { folder -> names.asSequence().map { File(folder, it) } }
            .firstOrNull { it.isFile && it.canExecute() }
    }

    /** The PATH, followed by the folders npm, bun, pnpm, Volta, and fnm install to, for an IDE started without them. */
    internal fun searchFolders(): List<String> {
        val home = System.getProperty("user.home")
        val path = EnvironmentUtil.getValue("PATH").orEmpty().split(File.pathSeparator).filter { it.isNotBlank() }
        val known = if (SystemInfo.isWindows) {
            val roaming = EnvironmentUtil.getValue("APPDATA") ?: "$home/AppData/Roaming"
            val local = EnvironmentUtil.getValue("LOCALAPPDATA") ?: "$home/AppData/Local"
            val programs = EnvironmentUtil.getValue("ProgramFiles") ?: "C:/Program Files"
            listOf(
                "$roaming/npm", "$home/.bun/bin", "$local/pnpm", "$local/Volta/bin",
                "$roaming/fnm/aliases/default", "$programs/nodejs"
            )
        } else {
            listOf(
                "/usr/local/bin", "/opt/homebrew/bin", "$home/.npm-global/bin", "$home/.bun/bin",
                "$home/.local/share/pnpm", "$home/Library/pnpm", "$home/.volta/bin",
                "$home/.local/share/fnm/aliases/default/bin"
            )
        }
        return (path + known.filter { File(it).isDirectory }).distinct()
    }
}
