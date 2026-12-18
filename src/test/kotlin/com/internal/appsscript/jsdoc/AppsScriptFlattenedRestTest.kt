package com.internal.appsscript.jsdoc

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

class AppsScriptFlattenedRestTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject(
            "schema.d.ts",
            """
            declare namespace Schema {
              interface Range { sheetId?: number | undefined; title?: string | undefined }
              interface AddRange { range?: Range | undefined }
              interface Request { addRange?: AddRange | undefined; deleteRange?: Range | undefined }
            }
            interface Array<T> { lazyFlat(): Array<T> }
            """.trimIndent()
        )
        val source = myFixture.addFileToProject(
            "lib/master.js",
            """
            /** @template T */
            class MLArray extends Array {
              /**
               * @template U
               * @param {function(T, number, MLArray<T>): U} callback
               * @return {MLArray<U>}
               */
              map(callback) { return super.map(callback) }
            }
            class Manipulation {
              /**
               * @param {Schema.Request} array
               * @return {Manipulation}
               */
              addRequests(...array) {
                array = array.lazyFlat()
                return this
              }
              /**
               * @param {Schema.Request} array
               * @return {Manipulation}
               */
              addEach(...array) {
                const inner = array => array.flat()
                return this
              }
              /**
               * @param {string} name
               * @param {Schema.Request} items
               */
              named(name, ...items) { return flat(items) }
              /**
               * @template T
               * @param {T} items
               * @return {T}
               */
              generic(...items) { return items.flat()[0] }
            }
            /** @return {Manipulation} */
            function createRequest() { return new Manipulation() }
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

        val builtIn = InspectionToolRegistrar.getInstance().createTools()
            .filterIsInstance<LocalInspectionToolWrapper>()
            .single { it.shortName == "JSCheckFunctionSignatures" }
        myFixture.enableInspections(builtIn.tool)
        myFixture.enableInspections(AppsScriptFlattenedRestInspection::class.java)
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

    private fun configure(call: String) {
        myFixture.configureByText(
            "Kode.js",
            """
            const { createRequest } = MASTER
            const prots = [1, 2]
            /** @type {MLArray<number>} */
            const mlProts = prots
            const request = createRequest()
            request.$call
            """.trimIndent()
        )
    }

    private fun problems(call: String): List<String> {
        configure(call)
        return myFixture.doHighlighting().mapNotNull { it.description }.filter { "not assignable" in it }
    }

    private fun assertAccepted(call: String) = assertEquals(call, emptyList<String>(), problems(call))

    private fun assertReported(call: String) = assertEquals("$call: ${problems(call)}", 1, problems(call).size)

    private fun assertKeys(call: String, vararg keys: String) {
        configure(call)
        val lookup = myFixture.completeBasic()?.map { it.lookupString }
            ?: listOf(myFixture.file.text.substring(0, myFixture.caretOffset).takeLastWhile { it.isLetter() })
        assertEquals("$call: $lookup", keys.toList(), lookup.take(keys.size))
    }

    fun testAcceptsItemsAndArraysOfThem() {
        assertAccepted("addRequests({ addRange: {} })")
        assertAccepted("addRequests([{ addRange: {} }])")
        assertAccepted("addRequests([[{ addRange: {} }]], { addRange: {} })")
        assertAccepted("addRequests(prots.map(prot => ({})))")
        assertAccepted("addRequests(prots.map(prot => ({ deleteRange: { sheetId: prot } })))")
        assertAccepted("addRequests(mlProts.map(prot => ({ deleteRange: { sheetId: prot } })))")
        assertAccepted("addRequests(prots.length ? prots.map(prot => ({ addRange: {} })) : { addRange: {} })")
        assertAccepted("named('a', { addRange: {} }, prots.map(prot => ({ addRange: {} })))")
        assertAccepted("generic(prots, prots.map(prot => ({ other: 1 })))")
    }

    fun testReportsWrongItems() {
        assertReported("addRequests({ addRange: 1 })")
        assertReported("addRequests(prots)")
        assertReported("addRequests(prots.map(prot => ({ addRange: 1 })))")
        assertReported("addRequests(prots.map(prot => ({ unknown: 1 })))")
        assertReported("addRequests(mlProts.map(prot => ({ addRange: 1 })))")
        assertReported("addRequests(mlProts)")
        assertReported("named('a', prots.map(prot => ({ addRange: 1 })))")
    }

    fun testArrayStaysReportedWhenParameterIsNotFlattened() {
        assertReported("addEach(prots.map(prot => ({ addRange: {} })))")
    }

    fun testCompletesKeysOfItems() {
        assertKeys("addRequests(prots.map(prot => ({ <caret> })))", "addRange", "deleteRange")
        assertKeys("addRequests(prots.map(prot => ({\n\n<caret>\n})))", "addRange", "deleteRange")
        assertKeys("addRequests(prots.map(prot => { return { <caret> } }))", "addRange", "deleteRange")
        assertKeys("addRequests(mlProts.map(prot => ({ <caret> })))", "addRange", "deleteRange")
        assertKeys("addRequests([{ <caret> }])", "addRange", "deleteRange")
        assertKeys("addRequests(prots.map(prot => ({ deleteRange: { <caret> } })))", "sheetId", "title")
        assertKeys("named('a', prots.map(prot => ({ <caret> })))", "addRange", "deleteRange")
    }
}
