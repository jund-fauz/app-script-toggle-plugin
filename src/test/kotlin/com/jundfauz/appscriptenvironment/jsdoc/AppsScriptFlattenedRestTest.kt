package com.jundfauz.appscriptenvironment.jsdoc

import com.intellij.codeInspection.ex.InspectionToolRegistrar
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibrarySymbolService
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility

class AppsScriptFlattenedRestTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        myFixture.addFileToProject(
            "schema.d.ts",
            """
            declare namespace Schema {
              interface Empty {}
              interface Range { sheetId?: number | undefined; title?: string | undefined }
              interface AddRange { range?: Range | undefined }
              interface Request { addRange?: AddRange | undefined; deleteRange?: Range | undefined }
            }
            interface Array<T> { lazyFlat(): Array<T> }
            """.trimIndent()
        )
        myFixture.addFileToProject(
            "sheets.d.ts",
            """
            declare namespace GoogleAppsScript {
              namespace Sheets {
                namespace Schema {
                  interface DeleteProtectedRangeRequest { protectedRangeId?: number | undefined }
                  interface ProtectedRange { description?: string | undefined; protectedRangeId?: number | undefined }
                  interface Sheet { protectedRanges?: Sheets.Schema.ProtectedRange[] | undefined }
                  interface Spreadsheet { sheets?: Sheets.Schema.Sheet[] | undefined }
                  interface Request {
                    deleteProtectedRange?: Sheets.Schema.DeleteProtectedRangeRequest | undefined
                  }
                }
              }
            }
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
               * @param {GoogleAppsScript.Sheets.Schema.Request} array
               * @return {Manipulation}
               */
              addSheetRequests(...array) {
                array = array.lazyFlat()
                return this
              }
              /** @return {GoogleAppsScript.Sheets.Schema.Spreadsheet} */
              get() { return {} }
              /** @param {Object} items */
              obj(...items) { return items.flat() }
              /** @param {object} items */
              lower(...items) { return items.flat() }
              /** @param {*} items */
              anyType(...items) { return items.flat() }
              /** @param {Object<string, number>} items */
              dict(...items) { return items.flat() }
              /** @param {Schema.Empty} items */
              empty(...items) { return items.flat() }
              /** @param {string|Schema.Request} items */
              mixed(...items) { return items.flat() }
              /** @param {Missing.Thing} items */
              unresolved(...items) { return items.flat() }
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
            .filter { it.shortName in setOf("JSCheckFunctionSignatures", "JSValidateTypes") }
        assertEquals(2, builtIn.size)
        myFixture.enableInspections(*builtIn.map { it.tool }.toTypedArray())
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
            const sheetProts = request.get().sheets.flatMap(sheet => sheet.protectedRanges.filter(prot => prot?.description))
            request.$call
            """.trimIndent()
        )
    }

    private fun problems(call: String): List<String> {
        configure(call)
        return myFixture.doHighlighting()
            .filter { it.description != null && ("not assignable" in it.description || "Unknown key" in it.description) }
            // the fixture's own `const mlProts = prots`
            .filterNot { it.description.startsWith("Initializer type number[]") }
            .onEach { assertEquals(it.description, HighlightSeverity.ERROR, it.severity) }
            .map { it.description }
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
        assertAccepted("obj({ a: 1 }, prots.map(prot => ({ a: 1 })))")
        assertAccepted("lower({ a: 1 }, prots.map(prot => ({ a: 1 })))")
        assertAccepted("anyType({ a: 1 }, prots.map(prot => ({ a: 1 })))")
        assertAccepted("dict({ a: 1 }, prots.map(prot => ({ a: 1 })))")
        assertAccepted("empty({ a: 1 }, prots.map(prot => ({ a: 1 })))")
        assertAccepted("mixed('a', ['b'], prots.map(prot => ({ addRange: {} })))")
        assertAccepted("unresolved({ a: 1 }, prots.map(prot => ({ a: 1 })))")
        assertAccepted("generic(prots, prots.map(prot => ({ other: 1 })))")
    }

    fun testAcceptsItemsOfNamespacedTypes() {
        assertAccepted(
            "addSheetRequests(sheetProts.map(prot => ({ deleteProtectedRange: { protectedRangeId: prot.protectedRangeId } })))"
        )
        assertAccepted("addSheetRequests({ deleteProtectedRange: { protectedRangeId: 1 } })")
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

    fun testReportsUnknownKeys() {
        for (call in listOf(
            "addRequests({ addRange: {}, bad: 1 })",
            "addRequests([{ addRange: {}, bad: 1 }])",
            "addRequests(prots.map(prot => ({ addRange: {}, bad: 1 })))",
            "addRequests(prots.map(prot => { return { addRange: {}, bad: 1 } }))",
            "addRequests(mlProts.map(prot => ({ addRange: {}, bad: 1 })))",
            "addRequests(prots.map(prot => ({ addRange: { range: { sheetId: 1, bad: 1 } } })))",
            "addRequests({ bad: 1 })"
        )) {
            val problems = problems(call)
            assertEquals("$call: $problems", 1, problems.size)
            assertTrue("$call: $problems", "Unknown key 'bad'" in problems.single())
        }
        assertAccepted("addRequests({ addRange: {}, ['a' + 1]: 1 })")
    }

    fun testArrayStaysReportedWhenParameterIsNotFlattened() {
        configure("addEach(prots.map(prot => ({ addRange: {} })))")
        assertTrue(myFixture.doHighlighting().any { "not assignable" in it.description.orEmpty() })
    }

    fun testCompletesInsideExistingKey() {
        assertKeys("addRequests(prots.map(prot => ({ <caret>addRange: {} })))", "addRange", "deleteRange")
        assertKeys("addRequests(prots.map(prot => ({ addRange: { range: { she<caret>etId: 1 } } })))", "sheetId")
        configure("addRequests(prots.map(prot => ({ d<caret>ddRange: { sheetId: 1 } })))")
        myFixture.completeBasic()
        myFixture.lookupElements?.let { items ->
            myFixture.lookup.currentItem = items.single { it.lookupString == "deleteRange" }
            myFixture.finishLookup('\n')
        }
        assertTrue(myFixture.file.text, "({ deleteRange: { sheetId: 1 } })" in myFixture.file.text)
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
