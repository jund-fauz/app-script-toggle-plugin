package com.internal.appsscript.codevision

import com.intellij.codeInsight.codeVision.ui.model.TextCodeVisionEntry
import com.intellij.codeInsight.hints.codeVision.DaemonBoundCodeVisionProvider
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.internal.appsscript.completion.AppsScriptLibrarySymbolService
import com.internal.appsscript.service.AppsScriptEnvironmentService
import com.internal.appsscript.settings.AppsScriptLibraryConfig
import com.internal.appsscript.settings.AppsScriptSettingsState
import com.internal.appsscript.settings.LibraryFileEntry
import com.internal.appsscript.settings.LibraryFileType
import com.internal.appsscript.settings.LibraryVisibility

class AppsScriptSpreadsheetCodeVisionTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        val source = myFixture.addFileToProject("lib/master.js", "function createRequest(title, sheet) {}")
        val env = AppsScriptEnvironmentService.getInstance(project)
        env.saveAndSyncLibrary(
            AppsScriptLibraryConfig(
                name = "MASTER",
                visibility = LibraryVisibility.PROJECT,
                autoEnable = true,
                files = mutableListOf(
                    LibraryFileEntry(url = source.virtualFile.url, type = LibraryFileType.DEBUG, isDirectory = false)
                )
            ),
            previousName = null,
            syncActivationWithCurrentEnvironment = false
        )
        env.setLibraryActive("MASTER", true)
        AppsScriptLibrarySymbolService.getInstance(project).invalidateCache()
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

    /** `first line the label is above -> label` */
    private fun labels(text: String): List<String> {
        myFixture.configureByText("Kode.js", text.trimIndent())
        val provider = DaemonBoundCodeVisionProvider.extensionPoint.extensionList
            .single { it.id == AppsScriptSpreadsheetCodeVisionProvider.ID }
        val document = myFixture.editor.document
        return provider.computeForEditor(myFixture.editor, myFixture.file).map { (range, entry) ->
            val line = document.getLineNumber(range.startOffset)
            val lineText = document.charsSequence.substring(document.getLineStartOffset(line), document.getLineEndOffset(line))
            "${lineText.trim()} -> ${(entry as TextCodeVisionEntry).text}"
        }
    }

    private fun check(text: String, vararg expected: String) = assertEquals(expected.toList(), labels(text))

    fun testLiteralAboveFunctionAfterJSDoc() = check(
        """
        /**
         * Doc
         */
        function run() {
          MASTER.createRequest('RU LM || MASTER 2026', 'A').run()
        }
        """,
        "function run() { -> Spreadsheet: RU LM || MASTER 2026"
    )

    fun testTemplateKeepsRuntimeValues() = check(
        """
        const { createRequest } = MASTER
        const YEAR = 2026, KIND = 'REKAP'
        function run() {
          brands.forEach(brand => {
            const title = `${'$'}{KIND} ${'$'}{ brand } ${'$'}{today.year}`
            createRequest(title)
          })
        }
        const arrow = () => createRequest('KU ' + today.month)
        """,
        "function run() { -> Spreadsheet: REKAP {brand} {today.year}",
        "const arrow = () => createRequest('KU ' + today.month) -> Spreadsheet: KU {today.month}"
    )

    fun testParameterUsesCallers() = check(
        """
        function all() {
          apply('A', 1)
          apply(`B ${'$'}{x}`)
          apply('C')
          apply('D')
        }
        function apply(title, row) {
          const request = MASTER.createRequest(title)
        }
        """,
        "function apply(title, row) { -> Spreadsheet: A, B {x}, C, +1 more"
    )

    fun testIdFromNameAndReassignedVariable() = check(
        """
        function byName() { MASTER.createRequest(MASTER.getFileIdByName('MASTER DATA')) }
        function generated() {
          let title, id
          title = 'ONE'
          id = generateSpreadsheet(title, '/folder')
          MASTER.createRequest(id)
          title = 'TWO'
        }
        """,
        "function byName() { MASTER.createRequest(MASTER.getFileIdByName('MASTER DATA')) } -> Spreadsheet: MASTER DATA",
        "function generated() { -> Spreadsheet: ONE, TWO"
    )

    fun testActiveSpreadsheet() = check(
        """
        function a() { MASTER.createRequest(null, 'X') }
        function b() { MASTER.createRequest() }
        """,
        "function a() { MASTER.createRequest(null, 'X') } -> Spreadsheet: (active)",
        "function b() { MASTER.createRequest() } -> Spreadsheet: (active)"
    )

    fun testUnknownNamesHaveNoLabel() = check(
        """
        function onInput(e) {
          const { spreadsheetId } = MASTER.getRemoteEventDetail(e)
          MASTER.createRequest(spreadsheetId)
        }
        function byId() { MASTER.createRequest('1AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCdE') }
        function recursive(title) { recursive(title); MASTER.createRequest(title) }
        function other() { MASTER.somethingElse('A') }
        """
    )

    fun testNothingWhenEnvironmentIsDisabled() {
        AppsScriptEnvironmentService.getInstance(project).setLibraryActive("MASTER", false)
        check("function run() { MASTER.createRequest('A') }")
    }
}
