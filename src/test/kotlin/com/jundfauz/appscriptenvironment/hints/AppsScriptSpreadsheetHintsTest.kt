package com.jundfauz.appscriptenvironment.hints

import com.intellij.codeInsight.hints.declarative.impl.inlayRenderer.DeclarativeInlayRendererBase
import com.intellij.codeInsight.hints.declarative.impl.views.TextInlayPresentationEntry
import com.intellij.openapi.editor.Inlay
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibrarySymbolService
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility

class AppsScriptSpreadsheetHintsTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        val source = myFixture.addFileToProject("lib/master.js", """
            var All = 'ALL', Monthly = 'MONTHLY', Daily = 'DAILY', Cabang = initArray(['JKT', 'SMG', 'SBY'])
            function initArray(array) {}
            function range(from, until) {}
            function createRequest(title, sheet, options) {}
            """.trimIndent())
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

    private var fileCount = 0

    /** The labels from top to bottom, each as `line it is above -> label`. */
    private fun labels(text: String): List<String> {
        // in a file of the same name the inlay pass may take the new text for the one it has already handled
        myFixture.configureByText("Kode${fileCount++}.js", text.trimIndent())
        myFixture.doHighlighting()
        val editor = myFixture.editor
        val document = editor.document
        return editor.inlayModel.getBlockElementsInRange(0, document.textLength)
            .filter { it.renderer is DeclarativeInlayRendererBase<*> }
            .sortedBy { it.bounds!!.y }
            .map { inlay ->
                val line = document.getLineNumber(inlay.offset)
                val lineText = document.charsSequence
                    .substring(document.getLineStartOffset(line), document.getLineEndOffset(line))
                "${lineText.trim()} -> ${textOf(inlay)}"
            }
    }

    private fun textOf(inlay: Inlay<*>): String = (inlay.renderer as DeclarativeInlayRendererBase<*>)
        .presentationLists
        // not visible from Kotlin, though public in the bytecode
        .flatMap { (it.javaClass.getMethod("getEntries").invoke(it) as Array<*>).toList() }
        .joinToString("") { (it as TextInlayPresentationEntry).text }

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
        "function run() { -> Spreadsheet: RU LM || MASTER 2026",
        "function run() { -> Sheet: A"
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
        function a() { MASTER.createRequest(null) }
        function b() { MASTER.createRequest() }
        """,
        "function a() { MASTER.createRequest(null) } -> Spreadsheet: (active)",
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

    private fun checkSheet(arguments: String, expected: String?, before: String = "") = check(
        "$before\nfunction run() {\n  MASTER.createRequest('A', $arguments)\n}",
        *listOfNotNull("Spreadsheet: A", expected?.let { "Sheet: $it" }).map { "function run() { -> $it" }.toTypedArray()
    )

    fun testSheetNames() {
        checkSheet("'DATA'", "DATA")
        checkSheet("['1', 'LAKU']", "1, LAKU")
        checkSheet("'DATA, REKAP'", "DATA, REKAP")
        checkSheet("1", "1")
        checkSheet("today.shortMonth", "{today.shortMonth}")
        checkSheet("null", null)
        checkSheet("sheet", null, "const { sheet } = other()")
    }

    fun testSheetConstantsShowTheirValue() {
        checkSheet("MASTER.Monthly", "JAN, FEB, MAR, APR, MEI, JUN, JUL, AGS, SEP, OKT, NOV, DES")
        checkSheet("Daily", "1-31", "const { Daily } = MASTER")
        checkSheet("MASTER.All", "ALL")
        checkSheet("MASTER.Cabang", "JKT, SMG, SBY")
        checkSheet("[...MASTER.Cabang, OWN]", "JKT, SMG, SBY, X", "const OWN = 'X'")
        checkSheet("MASTER.range(21, 31).join(', ')", "21-31")
    }

    fun testExcept() {
        checkSheet("MASTER.Monthly, { except: 'JAN, DES' }", "FEB, MAR, APR, MEI, JUN, JUL, AGS, SEP, OKT, NOV")
        checkSheet("MASTER.Daily, { except: ['5', 6] }", "1-4, 7-31")
        checkSheet("MASTER.All, { except: MASTER.initArray(['X', 'Y']) }", "ALL except X, Y")
        checkSheet("MASTER.Cabang, options", "JKT, SBY", "const options = { except: 'SMG' }")
        checkSheet("MASTER.Cabang, { except: today.shortMonth }", "JKT, SMG, SBY except {today.shortMonth}")
        checkSheet("['X'], { except: 'X' }", "(none)")
        checkSheet("['X'], { except: 'Y' }", "X")
    }

    fun testExceptOnDestructuredMonthly() = check(
        """
        const { createRequest, Monthly } = MASTER
        function edit() {
          const request = createRequest(
              `MASTER BUYBACK`,
              Monthly,
            {except: 'NOV, DES'}
          )
        }
        """,
        "function edit() { -> Spreadsheet: MASTER BUYBACK",
        "function edit() { -> Sheet: JAN, FEB, MAR, APR, MEI, JUN, JUL, AGS, SEP, OKT"
    )

    fun testCommentedOutExceptAfterTrailingComma() = check(
        """
        const { createRequest } = MASTER
        function edit() {
          const request = createRequest(
            `MASTER KARGO`,
            'TERIMA',
            // {except: 'DATA, TERIMA'}
          )
        }
        """,
        "function edit() { -> Spreadsheet: MASTER KARGO",
        "function edit() { -> Sheet: TERIMA"
    )

    fun testCommentingOutExceptUpdatesTheHint() {
        labels(
            """
            const { createRequest } = MASTER
            function edit() {
              const request = createRequest(
                `MASTER KARGO`,
                'TERIMA',
                {except: 'DATA, TERIMA'}
              )
            }
            """
        )
        val document = myFixture.editor.document
        val offset = document.text.indexOf("{except")
        com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction(project) {
            document.insertString(offset, "// ")
        }
        com.intellij.psi.PsiDocumentManager.getInstance(project).commitAllDocuments()
        myFixture.doHighlighting()
        val sheets = myFixture.editor.inlayModel.getBlockElementsInRange(0, document.textLength)
            .filter { it.renderer is DeclarativeInlayRendererBase<*> }
            .map(::textOf)
        assertTrue(sheets.toString(), "Sheet: TERIMA" in sheets)
    }

    fun testLongTextIsNotCut() = checkSheet("'${"LONG NAME ".repeat(12)}END'", "LONG NAME ".repeat(12) + "END")

    fun testReassignedSheetKeepsItsSource() = check(
        """
        function run() {
          let sheets = ['A', 'B']
          MASTER.createRequest(null, sheets)
          sheets = sheets.filter(sheet => sheet)
        }
        """,
        "function run() { -> Spreadsheet: (active)",
        "function run() { -> Sheet: A, B"
    )

    fun testNothingWhenEnvironmentIsDisabled() {
        AppsScriptEnvironmentService.getInstance(project).setLibraryActive("MASTER", false)
        check("function run() { MASTER.createRequest('A') }")
    }
}
