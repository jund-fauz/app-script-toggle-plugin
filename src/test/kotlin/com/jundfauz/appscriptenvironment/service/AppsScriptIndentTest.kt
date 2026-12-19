package com.jundfauz.appscriptenvironment.service

import com.intellij.application.options.CodeStyle
import com.intellij.lang.javascript.JavascriptLanguage
import com.intellij.psi.codeStyle.CodeStyleSettingsManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptProjectState
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility

class AppsScriptIndentTest : BasePlatformTestCase() {

    private val service get() = AppsScriptEnvironmentService.getInstance(project)
    private val manager get() = CodeStyleSettingsManager.getInstance(project)
    private val state get() = AppsScriptProjectState.getInstance(project).state

    override fun setUp() {
        super.setUp()
        // the test framework's temporary settings would hide the project's own
        CodeStyle.dropTemporarySettings(project)
        val library = myFixture.addFileToProject("library.d.ts", "declare const LIBRARY: string")
        service.saveAndSyncLibrary(
            AppsScriptLibraryConfig(
                name = LIBRARY,
                visibility = LibraryVisibility.PROJECT,
                autoEnable = true,
                files = mutableListOf(
                    LibraryFileEntry(url = library.virtualFile.url, type = LibraryFileType.DEBUG, isDirectory = false)
                )
            )
        )
        service.setLibraryActive(LIBRARY, true)
    }

    override fun tearDown() {
        try {
            service.removeManagedLibrary(LIBRARY, deleteFromWebStorm = true)
            AppsScriptSettingsState.getInstance().removeLibrary(LIBRARY)
            loseProjectCodeStyle()
            state.hasIndentBackup = false
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun testIndentIsAppliedAgainWhenTheProjectCodeStyleIsLost() {
        assertEquals(4, indentSize())
        service.syncIndentForCurrentState()
        assertEquals(2, indentSize())

        loseProjectCodeStyle()
        assertEquals(4, indentSize())
        service.syncIndentForCurrentState()
        assertEquals(2, indentSize())
        assertEquals(4, state.originalIndentSize)
    }

    fun testIndentChangedInTheProjectCodeStyleIsKept() {
        service.syncIndentForCurrentState()
        manager.mainProjectCodeStyle!!.getCommonSettings(JavascriptLanguage).indentOptions!!.INDENT_SIZE = 3
        service.syncIndentForCurrentState()
        assertEquals(3, indentSize())
    }

    fun testReformatUsesTwoSpaces() {
        service.syncIndentForCurrentState()
        myFixture.configureByText(
            "Edit.js",
            "const {\n    a,\n    b\n} = MASTER\n\nfunction f() {\n    if (a) {\n        return b\n    }\n" +
                "    const request = createRequest(\n        `A`,\n        'B',\n    )\n}\n"
        )
        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(project) {
            com.intellij.psi.codeStyle.CodeStyleManager.getInstance(project).reformat(myFixture.file)
        }
        assertEquals(
            "const {\n  a,\n  b\n} = MASTER\n\nfunction f() {\n  if (a) {\n    return b\n  }\n" +
                "  const request = createRequest(\n    `A`,\n    'B',\n  )\n}\n",
            myFixture.editor.document.text
        )
    }

    private fun loseProjectCodeStyle() {
        manager.USE_PER_PROJECT_SETTINGS = false
        manager.mainProjectCodeStyle = null
    }

    private fun indentSize(): Int =
        CodeStyle.getSettings(project).getCommonSettings(JavascriptLanguage).indentOptions!!.INDENT_SIZE

    private companion object {
        const val LIBRARY = "INDENT"
    }
}
