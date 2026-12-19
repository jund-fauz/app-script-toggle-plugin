package com.jundfauz.appscriptenvironment.completion

import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility
import java.nio.file.Files
import java.nio.file.Path

/** Each library member is offered once: as an auto-import when it is not in scope, as a plain item when it is. */
class AppsScriptLibraryCompletionTest : BasePlatformTestCase() {

    private lateinit var libraryDir: Path

    override fun setUp() {
        super.setUp()
        libraryDir = Files.createTempDirectory("apps-script-library").toRealPath()
        VfsRootAccess.allowRootAccess(testRootDisposable, libraryDir.toString())
        // Library sources usually live outside the project
        val source = addExternalFile(
            "master.js",
            "function initStorage(storage) { return storage }\nfunction response(body) { return initStorage(body) }\nconst RESP_MAX = 3\nclass RespBox {}"
        )
        val dts = addExternalFile(
            "index.d.ts",
            "declare global {\n  const MASTER: typeof globalThis\n}\nexport {}"
        )
        val config = AppsScriptLibraryConfig(
            name = "MASTER",
            visibility = LibraryVisibility.PROJECT,
            autoEnable = true,
            files = listOf(source, dts).mapTo(mutableListOf()) {
                LibraryFileEntry(url = it.url, type = LibraryFileType.DEBUG, isDirectory = false)
            }
        )
        val env = AppsScriptEnvironmentService.getInstance(project)
        env.saveAndSyncLibrary(config, previousName = null, syncActivationWithCurrentEnvironment = false)
        env.setLibraryActive("MASTER", true)
        AppsScriptLibrarySymbolService.getInstance(project).invalidateCache()
    }

    private fun addExternalFile(name: String, text: String): VirtualFile {
        val path = libraryDir.resolve(name)
        Files.writeString(path, text)
        return LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
    }

    override fun tearDown() {
        try {
            AppsScriptEnvironmentService.getInstance(project).removeManagedLibrary("MASTER", deleteFromWebStorm = true)
            AppsScriptSettingsState.getInstance().removeLibrary("MASTER")
            AppsScriptLibrarySymbolService.getInstance(project).invalidateCache()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            libraryDir.toFile().deleteRecursively()
            super.tearDown()
        }
    }

    /** Completes at the caret and lists the items named [name]: `true` for an auto-import, `false` for a plain item. */
    private fun autoImportFlags(name: String, text: String): List<Boolean> {
        // Extra local keeps more than one match, otherwise the only item is inserted right away
        myFixture.configureByText("Kode.js", "const respOther1 = 1, respOther2 = 2, RESP_OTHER1 = 1, RESP_OTHER2 = 2\n$text")
        return myFixture.completeBasic().orEmpty().filter { it.lookupString == name }.map {
            val presentation = LookupElementPresentation()
            it.renderElement(presentation)
            presentation.tailText?.contains("auto-import from MASTER") == true
        }
    }

    fun testMissingMemberIsOfferedOnlyAsAutoImport() {
        assertEquals(listOf(true), autoImportFlags("response", "resp<caret>"))
        assertEquals(listOf(true), autoImportFlags("RESP_MAX", "RESP_<caret>"))
        assertEquals(listOf(true), autoImportFlags("RespBox", "new Resp<caret>"))
    }

    fun testImportedMemberIsOfferedOnlyAsPlainItem() =
        assertEquals(listOf(false), autoImportFlags("response", "const { response } = MASTER\nresp<caret>"))

    fun testMemberImportedInOtherFileIsOfferedOnlyAsPlainItem() {
        myFixture.addFileToProject("Other.js", "const { response } = MASTER")
        assertEquals(listOf(false), autoImportFlags("response", "resp<caret>"))
    }

    fun testNestedDeclarationInOtherFileDoesNotHideAutoImport() {
        myFixture.addFileToProject("Other.js", "function g() {\n  const RESP_MAX = 1\n  function response() {}\n}")
        assertEquals(listOf(true), autoImportFlags("response", "resp<caret>"))
        assertEquals(listOf(true), autoImportFlags("RESP_MAX", "RESP_<caret>"))
    }

    fun testAliasedImportStillOffersOriginalNameAsAutoImport() =
        assertEquals(listOf(true), autoImportFlags("response", "const { response: send } = MASTER\nresp<caret>"))

    fun testLocalShadowsAutoImport() {
        assertEquals(listOf(false), autoImportFlags("response", "function f(response) { resp<caret> }"))
        myFixture.addFileToProject("Other.js", "function g() {\n  const response = 1\n}")
        assertEquals(
            listOf(false),
            autoImportFlags("response", "function f() {\n  const response = 1\n  return resp<caret>\n}")
        )
    }

    fun testQualifiedMemberIsCompletedWithoutImport() {
        myFixture.configureByText("Kode.js", "MASTER.respon<caret>")
        myFixture.completeBasic()
        val text = myFixture.editor.document.text
        assertTrue(text, text.startsWith("MASTER.response"))
    }

    fun testSelectingAutoImportInsertsImport() {
        myFixture.configureByText("Kode.js", "respon<caret>")
        if (myFixture.completeBasic() != null) {
            myFixture.lookup.currentItem = myFixture.lookupElements!!.first { it.lookupString == "response" }
            myFixture.finishLookup('\n')
        }
        myFixture.checkResult("const { response } = MASTER\n\nresponse(<caret>)")
    }
}
