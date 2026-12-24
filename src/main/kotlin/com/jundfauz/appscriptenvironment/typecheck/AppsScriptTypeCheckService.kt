package com.jundfauz.appscriptenvironment.typecheck

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.javascript.nodejs.interpreter.NodeJsInterpreterManager
import com.intellij.javascript.nodejs.interpreter.local.NodeJsLocalInterpreter
import com.intellij.lang.javascript.ecmascript6.TypeScriptUtil
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.SystemInfo
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.TypeCheckMode
import com.jundfauz.appscriptenvironment.versions.ClaspCli
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** An error of the TypeScript compiler, at offsets of the file's text. With [warning] it works, but probably not as meant. */
data class AppsScriptTypeError(val start: Int, val end: Int, val code: Int, val message: String, val warning: Boolean = false)

/**
 * Runs `checker.cjs`, which checks the project with the TypeScript compiler bundled with WebStorm. The process is kept
 * running, so that after the first check only what changed is checked again.
 */
@Service(Service.Level.PROJECT)
class AppsScriptTypeCheckService(private val project: Project) : Disposable {

    private class Worker(val process: Process, val input: BufferedWriter) {
        val answers = ConcurrentHashMap<Int, CompletableFuture<JsonObject>>()
    }

    private val lock = Any()
    private var worker: Worker? = null
    private var failures = 0
    private var notified = false
    private var disposed = false
    private val ids = AtomicInteger()

    @Volatile
    private var answered = false

    /** Whether the compiler checks this project, so other checks of the same mistakes are not needed. */
    val isActive: Boolean
        get() = answered && AppsScriptSettingsState.getInstance().typeCheckMode != TypeCheckMode.OFF &&
            AppsScriptEnvironmentService.getInstance(project).isEnvironmentEnabled()

    /** The errors in the file of [request], or null when it could not be checked. */
    fun check(request: AppsScriptTypeCheckRequest): List<AppsScriptTypeError>? {
        val id = ids.incrementAndGet()
        val json = GSON.toJsonTree(request).asJsonObject.apply { addProperty("id", id) }
        val answer = CompletableFuture<JsonObject>()
        val current: Worker
        synchronized(lock) {
            current = startedWorker() ?: return null
            current.answers[id] = answer
            try {
                current.input.write(json.toString())
                current.input.newLine()
                current.input.flush()
            } catch (e: IOException) {
                stop(current, e.message.orEmpty())
                return null
            }
        }
        val result = try {
            await(current, answer) ?: return null
        } finally {
            current.answers.remove(id)
        }
        result.get("error")?.let {
            LOG.warn("Type checking ${request.file} failed: ${it.asString}")
            return null
        }
        synchronized(lock) { failures = 0 }
        if (!answered) {
            answered = true
            // Hides what other inspections reported while the compiler was starting.
            recheckOpenFiles()
        }
        return result.getAsJsonArray("diagnostics").map { GSON.fromJson(it, AppsScriptTypeError::class.java) }
    }

    private fun await(current: Worker, answer: CompletableFuture<JsonObject>): JsonObject? {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)
        while (true) {
            ProgressManager.checkCanceled()
            try {
                return answer.get(20, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                if (System.nanoTime() < deadline) continue
                synchronized(lock) { stop(current, "no answer in $TIMEOUT_SECONDS seconds") }
                return null
            } catch (_: java.util.concurrent.ExecutionException) {
                return null
            }
        }
    }

    private fun startedWorker(): Worker? {
        worker?.let { if (it.process.isAlive) return it else stop(it, "it exited with ${it.process.exitValue()}") }
        if (disposed || failures >= MAX_FAILURES) return null
        val node = findNode(project)
        if (node == null) {
            failures = MAX_FAILURES
            notify("Node.js was not found. Install it, or choose it in Settings > Languages & Frameworks > Node.js, then reopen the project.")
            return null
        }
        return try {
            val typeScript = TypeScriptUtil.getTypeScriptExternalFolderFile().resolve("typescript.js")
            val process = ProcessBuilder(node, scriptFile().toString(), typeScript.toString()).start()
            Worker(process, process.outputStream.bufferedWriter()).also { started ->
                worker = started
                thread(isDaemon = true, name = "Apps Script type checker") { readAnswers(started) }
                thread(isDaemon = true, name = "Apps Script type checker errors") {
                    runCatching { process.errorStream.bufferedReader().forEachLine { LOG.warn("Type checker: $it") } }
                }
            }
        } catch (e: IOException) {
            failures++
            LOG.warn("The type checker could not be started", e)
            null
        }
    }

    private fun readAnswers(current: Worker) {
        runCatching {
            current.process.inputStream.bufferedReader().forEachLine { line ->
                val answer = JsonParser.parseString(line).asJsonObject
                current.answers.remove(answer.get("id").asInt)?.complete(answer)
            }
        }
        current.answers.values.forEach { it.completeExceptionally(IOException("The type checker stopped")) }
    }

    /** Call with [lock]. */
    private fun stop(current: Worker, reason: String) {
        if (worker !== current) return
        worker = null
        current.process.destroyForcibly()
        failures++
        LOG.warn("The type checker stopped: $reason")
        if (failures >= MAX_FAILURES) {
            answered = false
            notify("The TypeScript type checker keeps stopping: $reason. See idea.log for details.")
        }
    }

    private fun notify(message: String) {
        if (notified) return
        notified = true
        NotificationGroupManager.getInstance()
            .getNotificationGroup(AppsScriptEnvironmentService.NOTIFICATION_GROUP_ID)
            .createNotification("Apps Script types are not checked", message, NotificationType.WARNING)
            .notify(project)
    }

    private fun restart() {
        synchronized(lock) {
            failures = 0
            notified = false
            answered = false
        }
        recheckOpenFiles()
    }

    /** Later, because highlighting may not be restarted from inside it. */
    private fun recheckOpenFiles() {
        val application = ApplicationManager.getApplication()
        // the test fixture runs highlighting itself and fails when anything restarts it
        if (application.isUnitTestMode) return
        application.invokeLater({
            @Suppress("DEPRECATION")
            DaemonCodeAnalyzer.getInstance(project).restart()
        }, project.disposed)
    }

    override fun dispose() {
        synchronized(lock) {
            disposed = true
            worker?.process?.destroyForcibly()
            worker = null
        }
    }

    companion object {
        private val LOG = logger<AppsScriptTypeCheckService>()
        private val GSON = Gson()
        private const val TIMEOUT_SECONDS = 60L
        private const val MAX_FAILURES = 3

        @JvmStatic
        fun getInstance(project: Project): AppsScriptTypeCheckService =
            project.getService(AppsScriptTypeCheckService::class.java)

        /** Checks the open files of every project again, after the settings changed. */
        fun restartAll() = ProjectManager.getInstance().openProjects.forEach { getInstance(it).restart() }

        /** The project's Node.js, or else the one on the PATH or in a usual folder. */
        fun findNode(project: Project): String? {
            val configured = NodeJsInterpreterManager.getInstance(project).interpreter as? NodeJsLocalInterpreter
            configured?.interpreterSystemDependentPath?.takeIf { File(it).isFile }?.let { return it }
            val name = if (SystemInfo.isWindows) "node.exe" else "node"
            return ClaspCli.searchFolders().map { File(it, name) }.firstOrNull { it.isFile && it.canExecute() }?.path
        }

        /** `checker.cjs` as a file, which Node.js needs. */
        private fun scriptFile(): Path {
            val content = AppsScriptTypeCheckService::class.java.getResourceAsStream("/typecheck/checker.cjs")!!
                .use { it.readAllBytes() }
            val file = Path.of(PathManager.getSystemPath(), "apps-script-env", "typecheck", "checker.cjs")
            if (!Files.isRegularFile(file) || !Files.readAllBytes(file).contentEquals(content)) {
                Files.createDirectories(file.parent)
                Files.write(file, content)
            }
            return file
        }
    }
}
