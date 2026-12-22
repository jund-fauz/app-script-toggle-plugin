package com.jundfauz.appscriptenvironment.versions

import com.intellij.lang.javascript.library.JSLibraryManager
import com.intellij.lang.javascript.library.JSLibraryMappings
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibrarySymbolService
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptProjectState
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

class AppsScriptLibraryVersionTest : BasePlatformTestCase() {

    private val environment get() = AppsScriptEnvironmentService.getInstance(project)
    private val versions get() = AppsScriptLibraryVersionService.getInstance(project)
    private val clasp = FakeClasp()

    override fun setUp() {
        super.setUp()
        AppsScriptLibrarySnapshots.clasp = clasp
        val own = myFixture.addFileToProject("lib/Own.js", "function onlyInHead() {}\nfunction shared() {}")
        val types = myFixture.addFileToProject("lib/global.d.ts", "interface Array<T> { lazyFlat(): Array<T> }")
        environment.saveAndSyncLibrary(
            AppsScriptLibraryConfig(
                name = LIBRARY,
                visibility = LibraryVisibility.PROJECT,
                files = listOf(own, types).mapTo(mutableListOf()) {
                    LibraryFileEntry(url = it.virtualFile.url, type = LibraryFileType.DEBUG)
                }
            ),
            syncActivationWithCurrentEnvironment = false
        )
        environment.setLibraryActive(LIBRARY, true)
    }

    override fun tearDown() {
        try {
            environment.removeManagedLibrary(LIBRARY, deleteFromWebStorm = true)
            AppsScriptSettingsState.getInstance().removeLibrary(LIBRARY)
            AppsScriptLibrarySymbolService.getInstance(project).invalidateCache()
            // Removed while the project still exists; the shared light project keeps its state between tests.
            WriteAction.run<RuntimeException> {
                myFixture.tempDirFixture.getFile(AppsScriptManifest.FILE_NAME)?.delete(this)
            }
            refresh()
            assertTrue(AppsScriptProjectState.getInstance(project).state.libraryPins.isEmpty())
            val downloads = AppsScriptLibrarySnapshots.directory(SCRIPT_ID, 1).parent
            if (Files.exists(downloads)) NioFiles.deleteRecursively(downloads)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            AppsScriptLibrarySnapshots.clasp = ClaspCli
            super.tearDown()
        }
    }

    fun testUsesTheVersionOfTheManifest() {
        assertEquals(setOf("onlyInHead", "shared"), symbols())

        writeManifest("57")
        assertEquals(setOf("since57", "shared"), symbols())
        assertEquals("v57", versions.versionText(LIBRARY))
        assertEquals("$LIBRARY v57", environment.libraryLabel(LIBRARY))
        assertTrue(environment.isLibraryActive(LIBRARY))
        assertEquals(listOf(LIBRARY), environment.getActiveLibraryNames().filter { it.startsWith(LIBRARY) })
        assertFalse(mappings().isAssociatedWithProject(LIBRARY))
        assertEquals("Code.js", declaringFile("$LIBRARY.since57()", "since57"))
        assertNull(declaringFile("$LIBRARY.onlyInHead()", "onlyInHead"))
        assertEquals("global.d.ts", declaringFile("[[1]].lazyFlat()", "lazyFlat"))
        assertTrue(environment.getUnmanagedExistingJsLibraries().none { it.name.startsWith(LIBRARY) })

        writeManifest("58")
        assertEquals(setOf("since58", "shared"), symbols())
        assertFalse(mappings().isAssociatedWithProject("$LIBRARY@57"))

        writeManifest("58", developmentMode = true)
        assertEquals(setOf("onlyInHead", "shared"), symbols())
        assertEquals("HEAD", versions.versionText(LIBRARY))
        assertTrue(mappings().isAssociatedWithProject(LIBRARY))
    }

    fun testDownloadsAVersionOnce() {
        writeManifest("57")
        writeManifest("58")
        writeManifest("57")
        assertEquals(listOf(57, 58), clasp.downloads.toList())
        assertEquals(setOf("since57", "shared"), symbols())
    }

    fun testFallsBackToOwnFilesWhenClaspFails() {
        writeManifest("57")
        clasp.failure = ClaspException(ClaspProblem.NOT_LOGGED_IN)
        writeManifest("58")
        assertEquals(setOf("onlyInHead", "shared"), symbols())
        assertEquals("v58, not loaded", versions.versionText(LIBRARY))
        assertFalse(AppsScriptLibrarySnapshots.isDownloaded(SCRIPT_ID, 58))

        clasp.failure = null
        refresh()
        assertEquals(setOf("since58", "shared"), symbols())
    }

    fun testTurningTheLibraryOffAndOnKeepsTheVersion() {
        writeManifest("57")
        environment.setLibraryActive(LIBRARY, false)
        assertFalse(environment.isLibraryActive(LIBRARY))
        assertFalse(mappings().isAssociatedWithProject("$LIBRARY@57"))
        environment.setLibraryActive(LIBRARY, true)
        assertEquals(setOf("since57", "shared"), symbols())
    }

    fun testLostProjectStateIsRestored() {
        writeManifest("57")
        AppsScriptProjectState.getInstance(project).state.libraryPins = mutableListOf()
        refresh()
        assertEquals(setOf("since57", "shared"), symbols())
    }

    fun testRemovingTheLibraryRemovesItsVersions() {
        writeManifest("57")
        environment.removeManagedLibrary(LIBRARY, deleteFromWebStorm = true)
        val names = JSLibraryManager.getInstance(project).allLibraries.map { it.name }
        assertTrue(names.toString(), names.none { it.startsWith(LIBRARY) })
    }

    fun testRenamingTheLibraryDropsItsVersions() {
        writeManifest("57")
        val config = AppsScriptSettingsState.getInstance().findLibrary(LIBRARY)!!
        try {
            environment.saveAndSyncLibrary(config.deepCopy().apply { name = "RENAMED" }, previousName = LIBRARY)
            assertTrue(mappings().isAssociatedWithProject("RENAMED"))
            assertFalse(mappings().isAssociatedWithProject("$LIBRARY@57"))
            assertNull(environment.pinOf(LIBRARY))
        } finally {
            environment.removeManagedLibrary("RENAMED", deleteFromWebStorm = true)
        }
    }

    fun testChangingTheVersionWritesTheManifest() {
        writeManifest("57")
        assertTrue(versions.changeVersion(LIBRARY, 58))
        refresh()
        val text = VfsUtil.loadText(myFixture.tempDirFixture.getFile(AppsScriptManifest.FILE_NAME)!!)
        assertEquals(58, AppsScriptManifest.parseLibraries(text).single().version)
        assertEquals(setOf("since58", "shared"), symbols())
    }

    private fun writeManifest(version: String, developmentMode: Boolean = false) {
        val text = """{ "dependencies": { "libraries": [{ "userSymbol": "$LIBRARY", "libraryId": "$SCRIPT_ID",
            "version": "$version", "developmentMode": $developmentMode }] } }"""
        val file = myFixture.tempDirFixture.getFile(AppsScriptManifest.FILE_NAME)
        if (file == null) {
            myFixture.tempDirFixture.createFile(AppsScriptManifest.FILE_NAME, text)
        } else {
            WriteAction.run<RuntimeException> { VfsUtil.saveText(file, text) }
        }
        refresh()
    }

    private fun refresh() {
        val service = versions
        val future = ApplicationManager.getApplication().executeOnPooledThread { runBlocking { service.refresh() } }
        PlatformTestUtil.waitForFuture(future, 30_000)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun mappings() = JSLibraryMappings.getInstance(project)

    private fun symbols(): Set<String> =
        AppsScriptLibrarySymbolService.getInstance(project).getActiveLibrarySymbols(null)
            .filter { it.libraryName == LIBRARY }.map { it.name }.toSet() - "Array"

    /** The file that declares [name] as used in [code], or null when it is unresolved. */
    private fun declaringFile(code: String, name: String): String? {
        val file = myFixture.configureByText("Client-${System.nanoTime()}.js", code)
        return PsiTreeUtil.findChildrenOfType(file, JSReferenceExpression::class.java)
            .first { it.referenceName == name }.resolve()?.containingFile?.name
    }

    private class FakeClasp : ClaspClient {
        val downloads = CopyOnWriteArrayList<Int>()

        @Volatile
        var failure: ClaspException? = null

        override fun checkSetup() = Unit

        override fun listVersions(scriptId: String): List<LibraryVersion> = emptyList()

        override fun download(scriptId: String, version: Int, directory: Path) {
            failure?.let { throw it }
            downloads += version
            Files.writeString(directory.resolve("Code.js"), "function since$version() {}\nfunction shared() {}")
        }
    }

    private companion object {
        const val LIBRARY = "MASTER"
        const val SCRIPT_ID = "1VersionTestScript"
    }
}
