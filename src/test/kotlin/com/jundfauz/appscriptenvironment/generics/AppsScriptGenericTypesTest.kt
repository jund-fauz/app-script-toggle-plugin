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

    /** A class written like `KArray` in the Apps Script build of j-kompact. */
    private val arrayClass = """
        /**
         * A list.
         * @extends Array<T>
         * @template T
         */
        class KArray extends Array {
          /** @return {KArray<T>} */
          cut() { return this }
        }
        /** @type {KArray<number>} */
        const list = null
    """

    /** The type of the variable or parameter [name] in [code]. */
    private fun typeOf(name: String, code: String): String? {
        myFixture.configureByText("Kode.js", code.trimIndent())
        val variable = PsiTreeUtil.findChildrenOfType(myFixture.file, JSVariable::class.java).single { it.name == name }
        var text: String? = null
        ignoringUselessCopyCheck {
            text = JSResolveUtil.getElementJSType(variable)?.getTypeText(JSType.TypeTextFormat.PRESENTABLE)
        }
        return text
    }

    fun testInheritedArrayIndex() {
        assertEquals("number", typeOf("a", arrayClass + "const a = list[0]"))
        assertEquals("number", typeOf("a", arrayClass + "const a = (list[1])"))
    }

    fun testInheritedArrayMethods() {
        assertEquals("number", typeOf("a", arrayClass + "const a = list.at(0)"))
        assertEquals("number", typeOf("a", arrayClass + "const a = list.find(x => x > 1)"))
    }

    /** Like at run time, methods that create their result with `Symbol.species` return the class of the receiver. */
    fun testInheritedArraySpeciesMethods() {
        for (call in listOf("slice()", "splice(0, 1)", "concat([4])", "reverse()", "fill(0)", "copyWithin(0, 1)")) {
            assertEquals(call, "KArray<number>", typeOf("a", arrayClass + "const a = list.$call"))
        }
        assertEquals("KArray<string>", typeOf("a", arrayClass + "const a = list.flatMap(x => [String(x)])"))
    }

    /** `toReversed`, `toSorted`, `toSpliced` and `with` return a plain `Array` at run time too. */
    fun testInheritedArrayCopyingMethods() {
        for (call in listOf("toReversed()", "toSorted()", "toSpliced(0, 1)", "with(0, 9)")) {
            assertEquals(call, "number[]", typeOf("a", arrayClass + "const a = list.$call"))
        }
    }

    fun testInheritedArrayCallbackArrayParameter() {
        assertEquals("KArray<number>", typeOf("array", arrayClass + "list.forEach((x, i, array) => x)"))
    }

    fun testInheritedArrayCallbackParameters() {
        assertEquals("number", typeOf("x", arrayClass + "list.find(x => x > 1)"))
        assertEquals("number", typeOf("x", arrayClass + "list.forEach(x => x)"))
    }

    fun testInheritedArrayFromFactory() {
        assertEquals(
            "number",
            typeOf(
                "a",
                arrayClass + """
                /**
                 * @template T
                 * @param {T[]} array
                 * @return {KArray<T>}
                 */
                function initKArray(array) {}
                const a = initKArray([1, 2]).at(0)
                """
            )
        )
    }

    fun testInheritedArrayForOf() {
        assertEquals("number", typeOf("v", arrayClass + "for (const v of list) {}"))
    }

    fun testInheritedArrayKeepsOwnMethods() {
        assertEquals("KArray<number>", typeOf("a", arrayClass + "const a = list.cut()"))
    }

    fun testInheritedArrayWithConstrainedTemplate() {
        assertEquals(
            "string",
            typeOf(
                "a",
                """
                /**
                 * @extends Array<V>
                 * @template {string|number} [K=string]
                 * @template V
                 */
                class Table extends Array {}
                /** @type {Table<number, string>} */
                const table = null
                const a = table[0]
                """
            )
        )
    }

    fun testInheritedArrayLeftAloneWhenEnvironmentIsDisabled() {
        AppsScriptEnvironmentService.getInstance(project).setLibraryActive("MASTER", false)
        assertEquals("T", typeOf("a", arrayClass + "const a = list[0]"))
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
