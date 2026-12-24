package com.jundfauz.appscriptenvironment.typecheck

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.lang.javascript.library.JSLibraryManager
import com.intellij.openapi.application.WriteAction
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibrarySymbolService
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService
import com.jundfauz.appscriptenvironment.settings.AppsScriptLibraryConfig
import com.jundfauz.appscriptenvironment.settings.AppsScriptSettingsState
import com.jundfauz.appscriptenvironment.settings.LibraryFileEntry
import com.jundfauz.appscriptenvironment.settings.LibraryFileType
import com.jundfauz.appscriptenvironment.settings.LibraryVisibility
import com.jundfauz.appscriptenvironment.settings.TypeCheckMode

/** Runs the real compiler: Node.js and the TypeScript of the WebStorm the plugin is built against. */
class AppsScriptTypeCheckTest : BasePlatformTestCase() {

    private val environment get() = AppsScriptEnvironmentService.getInstance(project)
    private val settings get() = AppsScriptSettingsState.getInstance()

    override fun setUp() {
        super.setUp()
        assertNotNull("Node.js is needed for this test", AppsScriptTypeCheckService.findNode(project))
        val base = myFixture.addFileToProject(
            "types/index.d.ts",
            """
            declare namespace GoogleAppsScript { interface Sheet { getName(): string } }
            declare const SpreadsheetApp: { getActiveSheet(): GoogleAppsScript.Sheet }
            declare const Sheets: { read(): string } | undefined
            """.trimIndent()
        )
        val library = myFixture.addFileToProject(
            "lib/master.js",
            """
            var MergeAll = 'MERGE_ALL', MergeRows = 'MERGE_ROWS'
            const hidden = 1
            /**
             * @typedef {{unique?: boolean}} ListOptions
             * @template T
             */
            class MList extends Array {}
            class MText { upper() { return 'A' } }
            /** @return {MText} */
            function initText() { return new MText() }
            /** @param {{rows?: number}} items */
            function add(...items) { items = items.flat(); return items.length }
            /** @param {string} names */
            function join(...names) { return names.join() }
            /** @param {MergeAll|MergeRows} type */
            function merge(type) { return type }
            function loose(a, b) { return a }
            /** @param {Object} event */
            function detail(event) { return event }
            Array.prototype.last = function () { return this[this.length - 1] }
            /** @template T */
            class MObject {
              /** @param {Object<string, T>} object */
              constructor(object) { this.forEach((key, value) => { if (!(key in this)) this[key] = value }) }
              /** @param {function(string, T): void} callback */
              forEach(callback) {}
              /** @return {string[]} */
              keys() { return [] }
            }
            /**
             * @param {Object} object
             * @return {MObject}
             */
            function initObject(object = {}) { return new MObject(object) }
            """.trimIndent()
        )
        addLibrary(BASE, base.virtualFile.url)
        addLibrary(LIBRARY, library.virtualFile.url)
        // The base types are a JavaScript library of the IDE, not one of the plugin.
        settings.removeLibrary(BASE)
        settings.baseTypesLibraryName = BASE
        settings.typeCheckMode = TypeCheckMode.STANDARD
    }

    private fun addLibrary(name: String, url: String) {
        environment.saveAndSyncLibrary(
            AppsScriptLibraryConfig(
                name = name,
                visibility = LibraryVisibility.PROJECT,
                files = mutableListOf(LibraryFileEntry(url = url, type = LibraryFileType.DEBUG))
            ),
            syncActivationWithCurrentEnvironment = false
        )
        environment.setLibraryActive(name, true)
    }

    override fun tearDown() {
        try {
            environment.removeManagedLibrary(LIBRARY, deleteFromWebStorm = true)
            environment.setLibraryActive(BASE, false)
            WriteAction.run<RuntimeException> {
                val manager = JSLibraryManager.getInstance(project)
                manager.getLibraryByName(BASE)?.let { manager.removeLibrary(it) }
            }
            settings.baseTypesLibraryName = ""
            settings.typeCheckMode = TypeCheckMode.STANDARD
            AppsScriptLibrarySymbolService.getInstance(project).invalidateCache()
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    /** The compiler's errors in [code], as `code:text`. */
    private fun errors(code: String, name: String = "Code.js"): List<String> {
        myFixture.configureByText(name, code.trimIndent())
        return myFixture.doHighlighting(HighlightSeverity.ERROR)
            .filter { it.description.orEmpty().startsWith("TS") }
            .map { "${it.description.substringBefore(':')}:${it.text}" }
    }

    fun testReportsTypeErrors() {
        assertEquals(
            listOf("TS2322:count", "TS2551:getNam", "TS2304:missing"),
            errors(
                """
                /** @type {number} */
                let count = 1
                count = 'one'
                SpreadsheetApp.getActiveSheet().getNam()
                missing()
                """
            )
        )
        assertTrue(AppsScriptTypeCheckService.getInstance(project).isActive)
    }

    fun testLibraryIsTypedAndHidesItsBlockScopedGlobals() {
        assertEquals(
            listOf("TS2339:lower", "TS2339:hidden", "TS2345:1"),
            errors(
                """
                /** @type {MText} */
                const text = MASTER.initText()
                text.upper()
                text.lower()
                MASTER.hidden
                MASTER.join(1, 'a')
                /** @type {MList<string>} */
                let list
                [1].last()
                MASTER.loose()
                MASTER.detail({}).range
                """
            )
        )
    }

    fun testMembersOnlyKnownAtRunTime() {
        assertEquals(
            listOf("TS2339:nope", "TS2304:missing"),
            errors(
                """
                const Keys = MASTER.initObject({ A: 'a', B: 'b' }), { A, B } = Keys
                Keys.A.length
                Keys.keys().nope
                class Own { fill(key) { this[key] = 1 } }
                new Own().any
                missing()
                """
            )
        )
        assertEquals(
            listOf("TS2339:other", "TS2339:other"),
            errors(
                """
                class Fixed { fill(key) { this['a'] = 1; function f() { this[key] = 1 } } static make(key) { this[key] = 1 } }
                new Fixed().other
                class Items extends Array { put(i) { this[i] = 1 } }
                new Items().other
                """,
                "Fixed.js"
            )
        )
    }

    fun testImportWithTheNameOfALibraryGlobalIsNoConflict() {
        assertEquals(emptyList<String>(), errors("const { initText, merge } = MASTER\ninitText().upper()"))
    }

    fun testFlattenedRestTakesArrays() {
        assertEquals(
            listOf("TS2322:rows"),
            errors("MASTER.add()\nMASTER.add({ rows: 1 }, [{ rows: 2 }])\nMASTER.add({ rows: 'x' })")
        )
    }

    fun testStringEnums() {
        assertEquals(
            listOf("TS2345:'OTHER'", "TS2345:'Down'"),
            errors(
                """
                MASTER.merge(MASTER.MergeAll)
                MASTER.merge('MERGE_ROWS')
                MASTER.merge('OTHER')
                let type = MASTER.MergeAll
                type = MASTER.MergeRows
                /** @param {Left|Right} side */
                function move(side) {}
                move('Left')
                move('Down')
                """
            )
        )
    }

    fun testObjectsAsStrings() {
        val code = """
            class Named { toString() { return 'a' } }
            /** @param {string} a */
            function f(a) {}
            f(new Named())
            f(MASTER.initText())
            'a'.padStart(5, 0)
            f(1)
            """
        assertEquals(listOf("TS2345:1"), errors(code))
        assertEquals(
            listOf("MASTER.initText()", "0"),
            myFixture.doHighlighting(HighlightSeverity.WARNING)
                .filter { it.severity == HighlightSeverity.WARNING && it.description.orEmpty().startsWith("TS2345: Implicitly cast to string") }
                .map { it.text }
        )
    }

    fun testFilesShareOneScope() {
        myFixture.addFileToProject("Other.js", "/** @param {number} size */\nfunction resize(size) {}\nconst twice = 1")
        assertEquals(listOf("TS2345:'big'", "TS2451:twice"), errors("resize('big')\nconst twice = 2"))
    }

    fun testStrictModeAndSettings() {
        val code = "function f(a) { return a }\nSheets.read()"
        assertEquals(emptyList<String>(), errors(code))
        settings.typeCheckMode = TypeCheckMode.STRICT
        assertEquals(listOf("TS7006:a", "TS18048:Sheets"), errors(code, "Strict.js").filterNot { it.startsWith("TS2") })
        settings.typeCheckMode = TypeCheckMode.OFF
        assertEquals(emptyList<String>(), errors("missing()", "Off.js"))
    }

    fun testOffsetsAfterRewrittenCode() {
        assertEquals(
            listOf("TS2345:true", "TS2304:missing"),
            errors("/** @param {string} a */\nfunction f(...a) {}\nvar x = 1, y = 2\nf('a', true)\nmissing()")
        )
    }

    fun testIgnoreComment() {
        assertEquals(emptyList<String>(), errors("// @ts-ignore\nmissing()"))
    }

    private companion object {
        const val LIBRARY = "MASTER"
        const val BASE = "test-base-types"
    }
}
