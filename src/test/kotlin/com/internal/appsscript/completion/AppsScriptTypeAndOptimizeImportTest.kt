package com.internal.appsscript.completion

import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.lang.javascript.psi.resolve.JSResolveUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.internal.appsscript.service.AppsScriptEnvironmentService
import com.internal.appsscript.settings.AppsScriptLibraryConfig
import com.internal.appsscript.settings.AppsScriptSettingsState
import com.internal.appsscript.settings.LibraryFileEntry
import com.internal.appsscript.settings.LibraryFileType
import com.internal.appsscript.settings.LibraryVisibility

class AppsScriptTypeAndOptimizeImportTest : BasePlatformTestCase() {

    private lateinit var libStorageFileUrl: String
    private lateinit var libIndexDtsUrl: String

    override fun setUp() {
        super.setUp()
        val storageFile = myFixture.addFileToProject(
            "lib/GAS-Storage.js",
            """
            class Storage {
              /**
               * @param {string} key
               * @return {string|null}
               */
              get(key) { return null; }

              /**
               * @param {string} key
               * @param {*} value
               * @return {Storage}
               */
              set(key, value) { return this; }
            }

            /**
             * @param {Object} storage
             * @return {Storage}
             */
            function initStorage(storage) {
              return new Storage();
            }

            /**
             * @param {Object} body
             * @return {string}
             */
            function response(body) {
              return JSON.stringify(body);
            }

            /**
             * @param {Object} e
             * @return {{ apiSecret: string, action: string }}
             */
            function getPayload(e) {
              return { apiSecret: "", action: "" };
            }

            /**
             * @param {{ withLog?: boolean, withoutRetry?: boolean, batch?: number }} options
             */
            function runWithOptions(options) {}
            """.trimIndent()
        )
        val indexDts = myFixture.addFileToProject(
            "lib/index.d.ts",
            """
            declare global {
              const MASTER: typeof globalThis
            }
            export {}
            """.trimIndent()
        )
        libStorageFileUrl = storageFile.virtualFile.url
        libIndexDtsUrl = indexDts.virtualFile.url

        val config = AppsScriptLibraryConfig(
            name = "MASTER",
            visibility = LibraryVisibility.PROJECT,
            autoEnable = true,
            files = mutableListOf(
                LibraryFileEntry(url = libStorageFileUrl, type = LibraryFileType.DEBUG, isDirectory = false),
                LibraryFileEntry(url = libIndexDtsUrl, type = LibraryFileType.DEBUG, isDirectory = false)
            )
        )
        val envService = AppsScriptEnvironmentService.getInstance(project)
        envService.saveAndSyncLibrary(config, previousName = null, syncActivationWithCurrentEnvironment = false)
        envService.setLibraryActive("MASTER", true)
        AppsScriptLibrarySymbolService.getInstance(project).invalidateCache()
    }

    override fun tearDown() {
        try {
            AppsScriptEnvironmentService.getInstance(project).removeManagedLibrary("MASTER", deleteFromWebStorm = true)
            AppsScriptSettingsState.getInstance().removeLibrary("MASTER")
            AppsScriptLibrarySymbolService.getInstance(project).invalidateCache()
        } finally {
            super.tearDown()
        }
    }

    fun testDestructuredFunctionReturnTypeDetectedAsStorage() {
        val file = myFixture.configureByText(
            "Kode.js",
            """
            const { initStorage, response, getPayload } = MASTER
            const storage = initStorage({})
            const directStorage = MASTER.initStorage({})
            storage.<caret>
            """.trimIndent()
        )

        val vars = PsiTreeUtil.findChildrenOfType(file, JSVariable::class.java)
        val storageVar = vars.first { it.name == "storage" }
        val directStorageVar = vars.first { it.name == "directStorage" }

        val storageType = JSResolveUtil.getElementJSType(storageVar)?.getTypeText(com.intellij.lang.javascript.psi.JSType.TypeTextFormat.SIMPLE)
        val directType = JSResolveUtil.getElementJSType(directStorageVar)?.getTypeText(com.intellij.lang.javascript.psi.JSType.TypeTextFormat.SIMPLE)

        assertEquals("Direct MASTER.initStorage() should resolve to Storage", "Storage", directType)
        assertEquals("Destructured initStorage() should resolve to Storage", "Storage", storageType)

        myFixture.completeBasic()
        val lookupStrings = myFixture.lookupElementStrings.orEmpty()
        assertTrue("Expected 'get' in storage completion, got: $lookupStrings", "get" in lookupStrings)
        assertTrue("Expected 'set' in storage completion, got: $lookupStrings", "set" in lookupStrings)
    }

    fun testAliasedDestructuredFunctionReturnTypeDetectedAsStorage() {
        val file = myFixture.configureByText(
            "Aliased.js",
            """
            const { initStorage: makeStorage } = MASTER
            const storage = makeStorage({})
            """.trimIndent()
        )

        val storageVar = PsiTreeUtil.findChildrenOfType(file, JSVariable::class.java).first { it.name == "storage" }
        val storageType = JSResolveUtil.getElementJSType(storageVar)?.getTypeText(com.intellij.lang.javascript.psi.JSType.TypeTextFormat.SIMPLE)
        assertEquals("Aliased destructured initStorage should resolve to Storage", "Storage", storageType)
    }

    fun testOptimizeImportsRemovesUnusedMergesAndSorts() {
        val file = myFixture.configureByText(
            "Optimize.js",
            """
            const { response, initStorage, getPayload } = MASTER
            const { response } = MASTER

            const storage = initStorage({})
            function run() {
              return response(storage)
            }
            """.trimIndent()
        )

        myFixture.performEditorAction("OptimizeImports")

        assertEquals(
            """
            const { initStorage, response } = MASTER

            const storage = initStorage({})
            function run() {
              return response(storage)
            }
            """.trimIndent(),
            myFixture.editor.document.text
        )
    }

    fun testOptimizeImportsDeletesCompletelyUnusedStatement() {
        val file = myFixture.configureByText(
            "AllUnused.js",
            """
            const { initStorage, response } = MASTER

            function run() {
              return 42
            }
            """.trimIndent()
        )

        val optimizers = com.intellij.lang.LanguageImportStatements.INSTANCE.forFile(file)
        assertTrue(
            "AppsScriptImportOptimizer not in LanguageImportStatements.forFile! Got: ${optimizers.map { it.javaClass.name }} (lang=${file.language.id})",
            optimizers.any { it is AppsScriptImportOptimizer }
        )

        myFixture.performEditorAction("OptimizeImports")

        assertEquals(
            """
            function run() {
              return 42
            }
            """.trimIndent(),
            myFixture.editor.document.text
        )
    }

    fun testOptionsObjectKeyCompletionNotBuriedByMasterAutoImports() {
        myFixture.configureByText(
            "OptionsKey.js",
            """
            const { runWithOptions } = MASTER
            runWithOptions({ withLog: false, <caret> })
            """.trimIndent()
        )

        val lookups = myFixture.completeBasic().orEmpty()
        val lookupStrings = lookups.map { it.lookupString }

        assertTrue("Expected 'withoutRetry' option key in completion, got: $lookupStrings", "withoutRetry" in lookupStrings)
        assertTrue("Expected 'batch' option key in completion, got: $lookupStrings", "batch" in lookupStrings)

        val hasMasterAutoImport = lookups.any { el ->
            val presentation = com.intellij.codeInsight.lookup.LookupElementPresentation()
            el.renderElement(presentation)
            presentation.tailText?.contains("auto-import from MASTER") == true
        }
        assertFalse("Auto-import from MASTER should not pollute object literal key completion", hasMasterAutoImport)
    }

    fun testLocalVariablesRankAboveMasterAutoImports() {
        myFixture.configureByText(
            "LocalVars.js",
            """
            function run() {
              const responseLocal = 1
              const responsePayload = 2
              return resp<caret>
            }
            """.trimIndent()
        )

        val items = myFixture.completeBasic().orEmpty()
        val ordered = items.map { it.lookupString }
        val localIdx = ordered.indexOf("responseLocal")
        val payloadIdx = ordered.indexOf("responsePayload")
        val masterIdx = items.indexOfFirst { el ->
            val p = com.intellij.codeInsight.lookup.LookupElementPresentation()
            el.renderElement(p)
            p.tailText?.contains("auto-import from MASTER") == true
        }
        assertTrue("Locals missing from completion: $ordered", localIdx >= 0 && payloadIdx >= 0)
        assertTrue("MASTER auto-import missing: $ordered", masterIdx >= 0)
        assertTrue("Locals must rank above MASTER auto-import. Order: $ordered (master at $masterIdx)", localIdx < masterIdx && payloadIdx < masterIdx)
    }

    fun testOptionsObjectValuePositionStillOffersMasterAutoImports() {
        myFixture.configureByText(
            "OptionsVal.js",
            """
            const obj = { handler: initSt<caret> }
            """.trimIndent()
        )

        val lookups = myFixture.completeBasic().orEmpty()
        val hasMasterAutoImport = lookups.any { el ->
            val presentation = com.intellij.codeInsight.lookup.LookupElementPresentation()
            el.renderElement(presentation)
            el.lookupString == "initStorage" && presentation.tailText?.contains("auto-import from MASTER") == true
        }
        assertTrue("Object literal value position should still offer auto-import from MASTER", hasMasterAutoImport)
    }
}
