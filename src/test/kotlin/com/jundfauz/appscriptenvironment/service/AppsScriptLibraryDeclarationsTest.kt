package com.jundfauz.appscriptenvironment.service

import com.intellij.lang.javascript.inspections.JSUnresolvedReferenceInspection
import com.intellij.lang.javascript.psi.JSType
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.lang.javascript.psi.resolve.JSResolveUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibrarySymbolService
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility

class AppsScriptLibraryDeclarationsTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        myFixture.enableInspections(JSUnresolvedReferenceInspection::class.java)
    }

    override fun tearDown() {
        try {
            AppsScriptEnvironmentService.getInstance(project).removeManagedLibrary(LIBRARY, deleteFromWebStorm = true)
            AppsScriptSettingsState.getInstance().removeLibrary(LIBRARY)
            AppsScriptLibrarySymbolService.getInstance(project).invalidateCache()
        } finally {
            super.tearDown()
        }
    }

    fun testLibraryNameResolvesWithoutIndexDts() {
        activateLibrary(withIndexDts = false)
        assertLibraryNameResolves()
    }

    fun testLibraryNameResolvesNextToIndexDts() {
        activateLibrary(withIndexDts = true)
        assertLibraryNameResolves()
    }

    private fun assertLibraryNameResolves() {
        val file = myFixture.configureByText(
            "Client.js",
            """
            const { getColumnIndex } = $LIBRARY
            const index = getColumnIndex('A')
            const direct = $LIBRARY.getColumnIndex('A')
            """.trimIndent()
        )
        myFixture.checkHighlighting()

        val variables = PsiTreeUtil.findChildrenOfType(file, JSVariable::class.java)
        for (name in listOf("index", "direct")) {
            val type = JSResolveUtil.getElementJSType(variables.first { it.name == name })
            assertEquals(name, "number", type?.getTypeText(JSType.TypeTextFormat.SIMPLE))
        }
    }

    private fun activateLibrary(withIndexDts: Boolean) {
        val files = mutableListOf(
            myFixture.addFileToProject(
                "lib/DS-Column.js",
                """
                /**
                 * @param {string} column
                 * @return {number}
                 */
                function getColumnIndex(column) { return 0 }
                """.trimIndent()
            )
        )
        if (withIndexDts) {
            files += myFixture.addFileToProject(
                "lib/index.d.ts",
                "declare global {\n  const $LIBRARY: typeof globalThis\n}\nexport {}"
            )
        }
        val service = AppsScriptEnvironmentService.getInstance(project)
        service.saveAndSyncLibrary(
            AppsScriptLibraryConfig(
                name = LIBRARY,
                visibility = LibraryVisibility.PROJECT,
                autoEnable = true,
                files = files.mapTo(mutableListOf()) {
                    LibraryFileEntry(url = it.virtualFile.url, type = LibraryFileType.DEBUG, isDirectory = false)
                }
            ),
            syncActivationWithCurrentEnvironment = false
        )
        service.setLibraryActive(LIBRARY, true)
        AppsScriptLibrarySymbolService.getInstance(project).invalidateCache()
    }

    private companion object {
        const val LIBRARY = "MASTER"
    }
}
