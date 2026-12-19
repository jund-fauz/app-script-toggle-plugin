package com.jundfauz.appscriptenvironment.service

import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility

class AppsScriptLibraryTypeHintsTest : BasePlatformTestCase() {

    fun testParameterTypeHintsSurviveLibraryChanges() {
        val library = myFixture.addFileToProject("library.d.ts", "declare const LIBRARY: string")
        val text = """
            class Request {
              /**
               * @param {string} type
               * @param {boolean} view
               * @return {Request}
               */
              toggle(type, view) { return this }
            }
        """.trimIndent()
        myFixture.configureByText("Kode.js", text)
        val expected = listOf("type", "view", ")")
        assertEquals(expected, hintedElements())

        val service = AppsScriptEnvironmentService.getInstance(project)
        try {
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
            assertEquals(expected, hintedElements())
            service.setLibraryActive(LIBRARY, false)
            assertEquals(expected, hintedElements())
        } finally {
            service.removeManagedLibrary(LIBRARY, deleteFromWebStorm = true)
            AppsScriptSettingsState.getInstance().removeLibrary(LIBRARY)
        }
    }

    /** The text each type hint of the `toggle` line is attached to. */
    private fun hintedElements(): List<String> {
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        myFixture.doHighlighting()
        val text = myFixture.file.text
        val start = text.indexOf("toggle(")
        return myFixture.editor.inlayModel.getInlineElementsInRange(start, text.indexOf('{', start))
            .map { Regex("""\w+$|\)$""").find(text.substring(0, it.offset))!!.value }
    }

    private companion object {
        const val LIBRARY = "HINTS"
    }
}
