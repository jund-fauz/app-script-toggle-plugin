package com.internal.appsscript.jsdoc

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ex.InspectionToolRegistrar
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.internal.appsscript.completion.AppsScriptLibrarySymbolService
import com.internal.appsscript.service.AppsScriptEnvironmentService
import com.internal.appsscript.settings.AppsScriptLibraryConfig
import com.internal.appsscript.settings.AppsScriptSettingsState
import com.internal.appsscript.settings.LibraryFileEntry
import com.internal.appsscript.settings.LibraryFileType
import com.internal.appsscript.settings.LibraryVisibility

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
        "<warning descr=\"$kind type '$value' is not assignable to $target $expected\">'$value'</warning>"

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
