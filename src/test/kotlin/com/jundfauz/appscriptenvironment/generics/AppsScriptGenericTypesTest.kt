package com.jundfauz.appscriptenvironment.generics

import com.intellij.lang.javascript.psi.JSParameter
import com.intellij.lang.javascript.psi.JSType
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.lang.javascript.psi.resolve.JSResolveUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibrarySymbolService
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility

class AppsScriptGenericTypesTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        val source = myFixture.addFileToProject(
            "lib/master.js",
            "function noop() {}"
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

    /** The type of the variable `result` in [code], where `sheets` is a `Sheet[]` as returned by the Sheets API. */
    private fun typeOfResult(code: String): String? {
        myFixture.addFileToProject(
            "schema.d.ts",
            """
            declare namespace Schema {
              interface ProtectedRange { description?: string | undefined }
              interface Sheet { protectedRanges?: ProtectedRange[] | undefined; title: string }
              interface Spreadsheet { sheets?: Sheet[] | undefined }
            }
            """.trimIndent()
        )
        myFixture.configureByText(
            "Kode.js",
            "/** @return {Schema.Spreadsheet} */\nfunction get() {}\nconst sheets = get().sheets\n" + code.trimIndent()
        )
        val variable = PsiTreeUtil.findChildrenOfType(myFixture.file, JSVariable::class.java).single { it.name == "result" }
        var text: String? = null
        ignoringUselessCopyCheck {
            text = JSResolveUtil.getElementJSType(variable)?.getTypeText(JSType.TypeTextFormat.PRESENTABLE)
        }
        return text
    }

    /** WebStorm fails a self-check, run in tests only, on its own while it infers the type guard overload of `find`. */
    private fun ignoringUselessCopyCheck(action: () -> Unit) {
        val processor = object : LoggedErrorProcessor() {
            override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> =
                if ("Useless type copy" in message) Action.NONE else super.processError(category, message, details, t)
        }
        LoggedErrorProcessor.executeWith<Throwable>(processor) { action() }
    }

    fun testFindInsideMap() {
        assertEquals(
            "ProtectedRange[]",
            typeOfResult(
                """
                const result = sheets.map(sheet => sheet.protectedRanges.find(range => range.description === 'SO'))
                """
            )
        )
    }

    fun testFindInsideMapWithFunctionBodies() {
        assertEquals(
            "ProtectedRange[]",
            typeOfResult(
                """
                const result = sheets.map(function (sheet) { return sheet.protectedRanges.find(function (range) { return range.description === 'SO' }) })
                """
            )
        )
    }

    fun testNestedMaps() {
        assertEquals(
            "ProtectedRange[][]",
            typeOfResult(
                """
                const result = sheets.map(() => sheets.map(sheet => sheet.protectedRanges.find(range => range.description === 'SO')))
                """
            )
        )
    }

    fun testChainedCallAfterMap() {
        assertEquals(
            "string[]",
            typeOfResult(
                """
                const result = sheets.map(sheet => sheet.protectedRanges.find(range => range.description === 'SO')).map(range => range.description)
                """
            )
        )
    }

    fun testPropertyOfFoundValue() {
        assertEquals(
            "string[]",
            typeOfResult(
                """
                const result = sheets.map(sheet => sheet.protectedRanges.find(range => range.description === 'SO')?.description)
                """
            )
        )
    }

    fun testFoundValueOrFallback() {
        assertEquals(
            "(ProtectedRange | string)[]",
            typeOfResult(
                """
                const result = sheets.map(sheet => sheet.protectedRanges.find(range => range.description === 'SO') || sheet.title)
                """
            )
        )
    }

    fun testJSDocTemplateFunction() {
        assertEquals(
            "ProtectedRange[]",
            typeOfResult(
                """
                /**
                 * @template A, B
                 * @param {A[]} values
                 * @param {function(A): B} convert
                 * @return {B[]}
                 */
                function convertAll(values, convert) {}
                const result = convertAll(sheets, sheet => sheet.protectedRanges.find(range => range.description === 'SO'))
                """
            )
        )
    }

    fun testJSDocTemplateClass() {
        assertEquals(
            "List<ProtectedRange>",
            typeOfResult(
                """
                /** @template T */
                class List extends Array {
                  /**
                   * @template T
                   * @template U
                   * @param {function(T, number, List<T>): U} callback
                   * @return {List<U>}
                   */
                  map(callback) { return super.map(callback) }
                }
                /** @type {List<Schema.Sheet>} */
                const list = null
                const result = list.map(sheet => sheet.protectedRanges.find(range => range.description === 'SO'))
                """
            )
        )
    }

    fun testKeepsTemplateOfEnclosingFunction() {
        assertEquals(
            "T[]",
            typeOfResult(
                """
                /**
                 * @template T
                 * @param {T[]} values
                 */
                function copy(values) {
                  const result = values.map(value => values.find(other => other === value))
                }
                """
            )
        )
    }

    fun testKeepsTypesWebStormInfers() {
        assertEquals(
            "string[]",
            typeOfResult(
                """
                const result = sheets.map(sheet => sheet.title)
                """
            )
        )
    }

    /** The type of the parameter `num` of a callback in [code]. */
    private fun typeOfNum(code: String): String? {
        myFixture.configureByText("Kode.js", code.trimIndent())
        val parameter = PsiTreeUtil.findChildrenOfType(myFixture.file, JSParameter::class.java).single { it.name == "num" }
        var text: String? = null
        ignoringUselessCopyCheck {
            text = JSResolveUtil.getElementJSType(parameter)?.getTypeText(JSType.TypeTextFormat.PRESENTABLE)
        }
        return text
    }

    private val pairsOrPair = """
        /** @return {[number, number]|[number, number][]} */
        function search() {}
    """

    fun testCallbackParameterOfUnionReceiver() {
        assertEquals(
            "number | [number, number]",
            typeOfNum(pairsOrPair + "search().forEach(num => num)")
        )
    }

    fun testCallbackParameterOfUnionReceiverInParentheses() {
        assertEquals(
            "number | [number, number]",
            typeOfNum(pairsOrPair + "search().filter(((num, i) => i > 0))")
        )
    }

    fun testCallbackParameterOfJSDocMethodReturningUnion() {
        assertEquals(
            "number | [number, number]",
            typeOfNum(
                """
                /** @template T */
                class MLArray extends Array {
                  /**
                   * @param {*} search
                   * @param {{plus?: number}} options
                   * @return {[number, number]|[number, number][]}
                   */
                  search(search, options = {}) { return [] }
                }
                /** @template T */
                class MLObject {}
                class Request {
                  /**
                   * @template T
                   * @param {string} ranges
                   * @return {MLArray<T>|MLArray<T[]>|MLObject<MLArray<T>>}
                   */
                  values(ranges) {}
                }
                const values = new Request().values('A1')
                values.search('TRUE', {plus: 3}).forEach(num => num)
                """
            )
        )
    }

    fun testCallbackParameterOfSameElementTypes() {
        assertEquals(
            "string",
            typeOfNum(
                """
                /** @return {string[]|Array<string>} */
                function names() {}
                names().forEach(num => num)
                """
            )
        )
    }

    fun testCallbackParameterWebStormInfers() {
        assertEquals("number", typeOfNum("[1, 2].forEach(num => num)"))
    }

    fun testCallbackParameterKeepsTemplateOfEnclosingFunction() {
        assertEquals(
            "T",
            typeOfNum(
                """
                /**
                 * @template T
                 * @param {T} value
                 */
                function each(value) {
                  /** @type {T[]} */
                  const values = [value]
                  values.forEach(num => num)
                }
                """
            )
        )
    }

    fun testCallbackParameterLeftAloneWhenEnvironmentIsDisabled() {
        AppsScriptEnvironmentService.getInstance(project).setLibraryActive("MASTER", false)
        assertEquals("T", typeOfNum(pairsOrPair + "search().forEach(num => num)"))
    }

    fun testLeavesTypesAloneWhenEnvironmentIsDisabled() {
        AppsScriptEnvironmentService.getInstance(project).setLibraryActive("MASTER", false)
        assertFalse(AppsScriptEnvironmentService.getInstance(project).isEnvironmentEnabled())
        assertEquals(
            "U[]",
            typeOfResult("const result = sheets.map(sheet => sheet.protectedRanges.find(range => range.description === 'SO'))")
        )
    }
}
