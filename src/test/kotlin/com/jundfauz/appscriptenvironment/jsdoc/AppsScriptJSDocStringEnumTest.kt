package com.jundfauz.appscriptenvironment.jsdoc

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ex.InspectionToolRegistrar
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibrarySymbolService
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility

class AppsScriptJSDocStringEnumTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        val source = myFixture.addFileToProject(
            "lib/master.js",
            """
            /**
             * @param {Left|Right} side
             * @return {Left|Right}
             */
            function flip(side) { return side === 'Left' ? 'Right' : 'Left' }

            var PasteNormal = 'PASTE_NORMAL', PasteFormat = 'PASTE_FORMAT', Raw = 'RAW',
              Sheet = 'SHEET', Range = 'RANGE', RangeAndSheet = `${'$'}{Range}&${'$'}{Sheet}`
            /** @param {PasteNormal|PasteFormat} type */
            function paste(type) { return type }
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

        val shortNames = setOf(
            "JSValidateJSDoc", "JSCheckFunctionSignatures", "JSValidateTypes",
            "JSUnresolvedReference", "JSIncompatibleTypesComparison"
        )
        val builtIn = InspectionToolRegistrar.getInstance().createTools()
            .filterIsInstance<LocalInspectionToolWrapper>()
            .filter { it.shortName in shortNames }
            .map { it.tool as LocalInspectionTool }
        assertEquals(shortNames.size, builtIn.size)
        myFixture.enableInspections(*builtIn.toTypedArray())
        myFixture.enableInspections(AppsScriptJSDocStringEnumInspection::class.java)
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
        myFixture.checkHighlighting(true, false, true)
    }

    private fun notAllowed(kind: String, value: String, target: String, expected: String) =
        "<error descr=\"$kind type '$value' is not assignable to $target $expected\">'$value'</error>"

    private val mergeTypes = "'MergeAll' | 'MergeVertically' | 'MergeHorizontally'"

    fun testOnlyEnumValuesCanBePassed() = check(
        """
        /** @param {MergeAll|MergeVertically|MergeHorizontally} mergeType */
        function merge(mergeType) { return mergeType }

        merge('MergeAll')
        merge('MergeHorizontally')
        merge(${notAllowed("Argument", "MergeAcross", "parameter type", mergeTypes)})
        """
    )

    fun testEnumValuesBehaveAsStrings() = check(
        """
        /** @param {string} text */
        function takesString(text) { return text }

        /** @param {MergeAll|MergeVertically} other */
        function takesEnum(other) { return other }

        /**
         * @param {MergeAll|MergeVertically} mergeType
         * @return {MergeAll|MergeVertically}
         */
        function merge(mergeType) {
          takesString(mergeType)
          takesEnum(mergeType)
          if (mergeType === 'MergeAll') return mergeType.toLowerCase() === 'mergeall' ? 'MergeAll' : mergeType
          return mergeType.length > 0 ? 'MergeVertically' : ${notAllowed("Returned expression", "Merge", "type", "'MergeAll' | 'MergeVertically'")}
        }
        """
    )

    fun testTypedefVariablesAndMixedUnions() = check(
        """
        /** @typedef {Ascending|Descending} SortOrder */
        class Range {}

        /**
         * @param {SortOrder} order
         * @param {Range|Whole|null} target
         */
        function sort(order, target) { return [order, target] }

        sort('Ascending', new Range())
        sort('Descending', 'Whole')
        sort('Descending', null)
        sort(${notAllowed("Argument", "Random", "parameter type", "'Ascending' | 'Descending'")}, 'Whole')

        /** @type {SortOrder} */
        let order = 'Ascending'
        order = ${notAllowed("Assigned expression", "Up", "type", "'Ascending' | 'Descending'")}
        /** @type {On|Off} */
        const flag = ${notAllowed("Initializer", "Maybe", "variable type", "'On' | 'Off'")}
        """
    )

    fun testSingleUnresolvedNameIsStillReported() = check(
        """
        /** @param {<warning descr="Unresolved variable or type 'Unknown'">Unknown</warning>} value */
        function use(value) { return value }
        """
    )

    fun testLibraryFunctionsUseTheEnumToo() = check(
        """
        const { flip } = MASTER
        const side = flip('Left')
        flip(side)
        flip(${notAllowed("Argument", "Up", "parameter type", "'Left' | 'Right'")})
        """
    )

    fun testConstantsStandForTheirValue() = check(
        """
        const Text = 'TEXT', Background = 'BACKGROUND', And = '&&', Or = '||', Other = 'OTHER'
        /** @typedef {And|Or} Logic */

        /**
         * @param {Text|Background} type
         * @param {{logic?: And|Or, other?: Logic}} options
         */
        function setColor(type, options = {}) { return [type, options] }
        /** @param {Other} type */
        function single(type) { return type }

        setColor(Text)
        setColor('BACKGROUND', {logic: Or, other: And})
        setColor(<error descr="Argument type 'OTHER' is not assignable to parameter type 'TEXT' | 'BACKGROUND'">Other</error>)
        setColor(${notAllowed("Argument", "Text", "parameter type", "'TEXT' | 'BACKGROUND'")})
        setColor(Text, {logic: ${notAllowed("Property", "XX", "type", "'&&' | '||'")}})
        single(Other)
        single(${notAllowed("Argument", "Nope", "parameter type", "'OTHER'")})
        """
    )

    fun testLibraryConstantsStandForTheirValue() = check(
        """
        const { paste, PasteNormal, Raw } = MASTER
        paste(PasteNormal)
        paste(MASTER.PasteFormat)
        paste(<error descr="Argument type 'RAW' is not assignable to parameter type 'PASTE_NORMAL' | 'PASTE_FORMAT'">Raw</error>)
        """
    )

    fun testConstantsMadeOfOtherConstants() = check(
        """
        const { RangeAndSheet } = MASTER
        const Daily = 'DAILY', DailyHelper = `${'$'}{Daily}_HELPER`, Unknown = `${'$'}{Daily}_${'$'}{new Date()}`
        /** @param {{key?: Sheet|Range|RangeAndSheet}} options */
        function values(options) { return options }
        /** @param {Daily|DailyHelper} type */
        function open(type) { return type }

        values({key: RangeAndSheet})
        values({key: MASTER.RangeAndSheet})
        values({key: 'RANGE&SHEET'})
        values({key: ${notAllowed("Property", "RANGE&", "type", "'SHEET' | 'RANGE' | 'RANGE&SHEET'")}})
        open(DailyHelper)
        open(${notAllowed("Argument", "HELPER", "parameter type", "'DAILY' | 'DAILY_HELPER'")})
        """
    )

    fun testTypedefOfObjectKeyIsReportedOnTheValue() = check(
        """
        const PasteNormal = 'PASTE_NORMAL', PasteFormula = 'PASTE_FORMULA', Sheet = 'SHEET'
        /** @typedef {PasteNormal|PasteFormula} PasteType */
        class Request {
          /** @param {{pasteType?: PasteType, sourceSheet?: string}} options */
          copyPaste(options = {}) { return options }
        }
        new Request().copyPaste({sourceSheet: '18', pasteType: PasteFormula})
        new Request().copyPaste({sourceSheet: '18', pasteType: <error descr="Property type 'SHEET' is not assignable to type 'PASTE_NORMAL' | 'PASTE_FORMULA'">Sheet</error>})
        """
    )

    fun testOtherKeysNextToAnEnumKeyAreStillChecked() = check(
        """
        const PasteNormal = 'PASTE_NORMAL', PasteFormula = 'PASTE_FORMULA', Sheet = 'SHEET'
        /** @typedef {PasteNormal|PasteFormula} PasteType */
        class Request {
          /** @param {{pasteType?: PasteType, sourceSheet?: string, targets?: string[], deep?: {sheet?: string}}} options */
          copyPaste(options = {}) { return options }
        }
        const count = 5
        new Request().copyPaste({pasteType: PasteFormula, sourceSheet: 'JAN', targets: ['A', 'B'], deep: {sheet: Sheet}})
        new Request().copyPaste({pasteType: PasteFormula, sourceSheet: <error descr="Property type number is not assignable to type string">5</error>})
        new Request().copyPaste({sourceSheet: <error descr="Property type number is not assignable to type string">count</error>})
        new Request().copyPaste({pasteType: <error descr="Property type 'SHEET' is not assignable to type 'PASTE_NORMAL' | 'PASTE_FORMULA'">Sheet</error>, sourceSheet: <error descr="Property type boolean is not assignable to type string">true</error>})
        new Request().copyPaste({deep: {sheet: <error descr="Property type number is not assignable to type string">1</error>}})
        """
    )

    fun testTypeParametersAreNotEnumMembers() {
        val type = { text: String ->
            myFixture.configureByText("Kode.js", "/** @param {$text} value */\nfunction wrap(value) {}\nwrap('a')")
            myFixture.doHighlighting().mapNotNull { it.inspectionToolId }
        }
        assertFalse("AppsScriptJSDocStringEnum" in type("T|T[]|null"))
        assertTrue("AppsScriptJSDocStringEnum" in type("On|Off|null"))
    }

    fun testConstantsOfFilesThatAreNotOpen() {
        myFixture.addFileToProject("Constants.js", "var Ascending = 'ASC',\n  Descending = 'DESC'")
        check(
            """
            /** @param {Ascending|Descending} order */
            function sort(order) { return order }
            sort('ASC')
            sort(${notAllowed("Argument", "Ascending", "parameter type", "'ASC' | 'DESC'")})
            """
        )
    }

    fun testConstantsInOptionsOfFlattenedRestParameters() = check(
        """
        const And = '&&', Or = '||'
        /** @param {string|{logic?: And|Or}} values */
        function includes(...values) { return values.flat() }
        includes('a', {logic: Or})
        """
    )

    fun testCompletionOffersEnumValues() {
        myFixture.configureByText(
            "Kode.js",
            """
            /** @param {MergeAll|MergeVertically|MergeHorizontally} mergeType */
            function merge(mergeType) { return mergeType }
            merge('Merge<caret>')
            """.trimIndent()
        )
        myFixture.completeBasic()
        assertSameElements(myFixture.lookupElementStrings!!, "MergeAll", "MergeVertically", "MergeHorizontally")
    }

    fun testDisabledEnvironmentKeepsWebStormBehavior() {
        AppsScriptEnvironmentService.getInstance(project).setLibraryActive("MASTER", false)
        myFixture.configureByText(
            "Kode.js",
            """
            /** @param {MergeAll|MergeVertically} mergeType */
            function merge(mergeType) { return mergeType }
            merge('MergeAll')
            """.trimIndent()
        )
        val descriptions = myFixture.doHighlighting().mapNotNull { it.description }
        assertTrue(descriptions.toString(), descriptions.any { it.startsWith("Unresolved variable or type 'MergeAll'") })
    }
}
