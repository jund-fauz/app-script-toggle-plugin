package com.jundfauz.appscriptenvironment.inspection

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jundfauz.appscriptenvironment.completion.AppsScriptGlobalImplicitUsageProvider
import com.jundfauz.appscriptenvironment.completion.AppsScriptGlobalReferencesSearcher
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibrarySymbolService
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility
import java.nio.file.Files
import java.nio.file.Path

/** Apps Script files share one global scope, so an import counts as used when any project file uses it. */
class AppsScriptCrossFileUsageTest : BasePlatformTestCase() {

    private lateinit var libraryDir: Path

    override fun setUp() {
        super.setUp()
        libraryDir = Files.createTempDirectory("apps-script-library").toRealPath()
        VfsRootAccess.allowRootAccess(testRootDisposable, libraryDir.toString())
        // Library sources usually live outside the project
        val source = addExternalFile(
            "master.js",
            "function initStorage(storage) { return storage }\nfunction response(body) { return initStorage(body) }\n" +
                "function getFileIdByName(name) { return name }\nconst\n  PasteNormal = 'PASTE_NORMAL',\n  longMonths = []"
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

    private fun checkOptimize(before: String, after: String) {
        myFixture.configureByText("Imports.js", before)
        myFixture.performEditorAction("OptimizeImports")
        assertEquals(after, myFixture.editor.document.text)
    }

    fun testImportUsedInOtherFileIsKept() {
        myFixture.addFileToProject("Other.js", "function run() {\n  return response(1)\n}")
        checkOptimize("const { response, initStorage } = MASTER\n", "const { response } = MASTER\n")
    }

    fun testAliasAndShorthandUsedInOtherFileAreKept() {
        myFixture.addFileToProject("Other.js", "function run() {\n  return { send, initStorage }\n}")
        checkOptimize(
            "const { initStorage, response: send } = MASTER\n",
            "const { initStorage, response: send } = MASTER\n"
        )
    }

    fun testUnrelatedSameNamesInOtherFileDoNotCount() {
        myFixture.addFileToProject(
            "Other.js",
            "// response\nfunction run(response) {\n  return response(MASTER.initStorage('initStorage'))\n}"
        )
        checkOptimize("const { initStorage, response } = MASTER\n", "")
    }

    fun testOtherFileWithItsOwnImportDoesNotCount() {
        myFixture.addFileToProject("Other.js", "const { response } = MASTER\nresponse(1)")
        checkOptimize("const { response } = MASTER\n", "")
    }

    private fun unusedWarnings(): List<String> {
        for (name in listOf("JSUnusedGlobalSymbolsInspection", "JSUnusedLocalSymbolsInspection")) {
            val cls = listOf("com.intellij.lang.javascript.inspections.", "com.intellij.lang.javascript.inspections.unusedsymbols.")
                .firstNotNullOf { runCatching { Class.forName(it + name) }.getOrNull() }
            myFixture.enableInspections(cls.getDeclaredConstructor().newInstance() as LocalInspectionTool)
        }
        return myFixture.doHighlighting().mapNotNull { it.description }.filter { "nused" in it }
    }

    fun testIdeDoesNotReportImportUsedInOtherFile() {
        myFixture.addFileToProject("Other.js", "function run() {\n  return send(response(1))\n}\nrun()")
        myFixture.configureByText("Imports.js", "const { response, response: send } = MASTER\n")
        assertEquals(emptyList<String>(), unusedWarnings())
    }

    fun testIdeStillReportsImportUsedNowhere() {
        myFixture.configureByText("Imports.js", "const { response: send } = MASTER\n")
        assertEquals(listOf("Unused constant send"), unusedWarnings())
    }

    private val nestedUsage =
        "function run() {\n  [1].forEach(n => {\n    request.copyPaste({ pasteType: PasteNormal })\n" +
            "    return getFileIdByName(longMonths.get(n))\n  })\n}\nrun()"

    fun testIdeDoesNotReportLibraryGlobalsUsedInOtherFile() {
        myFixture.addFileToProject("Other.js", nestedUsage)
        myFixture.configureByText("Imports.js", "const { getFileIdByName, longMonths, PasteNormal } = MASTER\n")
        assertEquals(emptyList<String>(), unusedWarnings())
    }

    fun testFindUsagesListsOtherFiles() {
        myFixture.addFileToProject("Other.js", nestedUsage)
        myFixture.configureByText("Imports.js", "const { getFileIdByName, PasteN<caret>ormal } = MASTER\n")
        val target = myFixture.elementAtCaret
        val files = myFixture.findUsages(target).mapNotNull { it.element?.containingFile?.name }
        assertTrue(files.toString(), "Other.js" in files)
    }

    private fun importedVariable(name: String): JSVariable =
        PsiTreeUtil.findChildrenOfType(myFixture.file, JSVariable::class.java).single { it.name == name }

    /** In the IDE these names resolve to the library declarations, so the result must not depend on resolve. */
    fun testOwnSearcherFindsUsagesInOtherFilesByName() {
        myFixture.addFileToProject("Other.js", nestedUsage)
        myFixture.configureByText("Imports.js", "const { getFileIdByName, PasteNormal, initStorage } = MASTER\n")
        fun refs(name: String): List<String> {
            val found = mutableListOf<String>()
            AppsScriptGlobalReferencesSearcher().processQuery(
                ReferencesSearch.SearchParameters(importedVariable(name), GlobalSearchScope.projectScope(project), false)
            ) { found += "${it.element.containingFile.name}:${it.element.text}"; true }
            return found
        }
        assertEquals(listOf("Other.js:PasteNormal"), refs("PasteNormal"))
        assertEquals(listOf("Other.js:getFileIdByName"), refs("getFileIdByName"))
        assertEquals(emptyList<String>(), refs("initStorage"))
    }

    fun testImplicitUsageOnlyForGlobalsUsedInOtherFiles() {
        myFixture.addFileToProject("Other.js", nestedUsage)
        myFixture.configureByText("Imports.js", "const { longMonths, initStorage } = MASTER\nfunction local() { const PasteNormal = 1 }\n")
        val provider = AppsScriptGlobalImplicitUsageProvider()
        assertTrue(provider.isImplicitUsage(importedVariable("longMonths")))
        assertFalse(provider.isImplicitUsage(importedVariable("initStorage")))
        // Not a global: a local of a function
        assertFalse(provider.isImplicitUsage(importedVariable("PasteNormal")))
    }
}
