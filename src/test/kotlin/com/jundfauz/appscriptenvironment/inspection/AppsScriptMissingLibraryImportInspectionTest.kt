package com.jundfauz.appscriptenvironment.inspection

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibrarySymbolService
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility

class AppsScriptMissingLibraryImportInspectionTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        val source = myFixture.addFileToProject(
            "lib/master.js",
            """
            class Storage {}
            const MAX_RETRY = 3
            /** @return {Storage} */
            function initStorage(storage) { return new Storage() }
            function response(body) { return initStorage(MAX_RETRY) }
            """.trimIndent()
        )
        val dts = myFixture.addFileToProject(
            "lib/index.d.ts",
            "declare global {\n  const MASTER: typeof globalThis\n}\nexport {}"
        )
        val config = AppsScriptLibraryConfig(
            name = "MASTER",
            visibility = LibraryVisibility.PROJECT,
            autoEnable = true,
            files = listOf(source, dts).mapTo(mutableListOf()) {
                LibraryFileEntry(url = it.virtualFile.url, type = LibraryFileType.DEBUG, isDirectory = false)
            }
        )
        val env = AppsScriptEnvironmentService.getInstance(project)
        env.saveAndSyncLibrary(config, previousName = null, syncActivationWithCurrentEnvironment = false)
        env.setLibraryActive("MASTER", true)
        AppsScriptLibrarySymbolService.getInstance(project).invalidateCache()
        myFixture.enableInspections(AppsScriptMissingLibraryImportInspection::class.java)
    }

    override fun tearDown() {
        try {
            AppsScriptEnvironmentService.getInstance(project).removeManagedLibrary("MASTER", deleteFromWebStorm = true)
            AppsScriptSettingsState.getInstance().removeLibrary("MASTER")
            AppsScriptLibrarySymbolService.getInstance(project).invalidateCache()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun check(text: String) {
        myFixture.configureByText("Kode.js", text.trimIndent())
        myFixture.checkHighlighting(false, false, false)
    }

    private fun error(kind: String, name: String) =
        "<error descr=\"$kind '$name' is not imported from library MASTER\">$name</error>"

    fun testMissingImportsAreErrors() = check(
        """
        function run() {
          ${error("Function", "initStorage")}({})
          const obj = { ${error("Function", "response")} }
          return new ${error("Class", "Storage")}(${error("Constant", "MAX_RETRY")}, obj)
        }
        """
    )

    fun testImportedQualifiedAndLocalNamesAreNotReported() = check(
        """
        const { initStorage, MAX_RETRY: retry } = MASTER
        /**
         * @param {Storage} store
         * @param {Function} response
         */
        function run(store, response) {
          const MAX_RETRY = retry
          const obj = { response: 1, initStorage }
          if (typeof Storage === 'undefined') return obj.response
          return response(initStorage(MAX_RETRY), MASTER.response(1))
        }
        """
    )

    fun testAliasedImportDoesNotCoverOriginalName() = check(
        """
        const { response: send } = MASTER
        send(1)
        ${error("Function", "response")}(1)
        """
    )

    fun testGlobalsOfOtherProjectFilesAreNotReported() {
        myFixture.addFileToProject("Imports.js", "const { response } = MASTER\nfunction initStorage() {}\nconst MAX_RETRY = 5")
        check("response(1)\ninitStorage(MAX_RETRY)")
    }

    fun testNestedDeclarationsOfOtherProjectFilesDoNotCount() {
        myFixture.addFileToProject("Other.js", "function other() {\n  const MAX_RETRY = 5\n  function response() {}\n}")
        check("${error("Function", "response")}(${error("Constant", "MAX_RETRY")})")
    }

    fun testLibrarySourceIsNotReported() {
        myFixture.configureFromTempProjectFile("lib/master.js")
        myFixture.checkHighlighting(false, false, false)
    }

    fun testInactiveLibraryIsNotReported() {
        AppsScriptEnvironmentService.getInstance(project).setLibraryActive("MASTER", false)
        check("response(1)")
    }

    private fun checkFix(before: String, after: String) {
        myFixture.configureByText("Fix.js", before)
        val fix = myFixture.findSingleIntention("Import 'response' from MASTER")
        myFixture.checkPreviewAndLaunchAction(fix)
        myFixture.checkResult(after)
    }

    fun testFixCreatesImport() = checkFix(
        "resp<caret>onse(1)",
        "const { response } = MASTER\n\nresponse(1)"
    )

    fun testFixMergesImport() = checkFix(
        "const { initStorage } = MASTER\ninitStorage(resp<caret>onse(1))",
        "const { initStorage, response } = MASTER\ninitStorage(response(1))"
    )

    fun testFixAddsNameNextToAliasAndRest() = checkFix(
        "const { response: send, ...rest } = MASTER\nresp<caret>onse(send, rest)",
        "const { response: send, response, ...rest } = MASTER\nresponse(send, rest)"
    )
}
