package com.jundfauz.appscriptenvironment.service

import com.intellij.lang.javascript.library.JSLibraryManager
import com.intellij.lang.javascript.library.JSLibraryMappings
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.RootsChangeRescanningInfo
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase

class AppsScriptEcmaScriptLibraryTest : BasePlatformTestCase() {

    fun testLibraryHoldsEs2020WithoutDom() {
        val names = AppsScriptEcmaScriptLibrary.libraryFileUrls().map { it.substringAfterLast('/') }
        assertTrue(names.toString(), "lib.es2020.string.d.ts" in names)
        assertTrue(names.toString(), "lib.es2019.array.d.ts" in names)
        assertTrue(names.toString(), names.none { it.startsWith("lib.es2021") || it.endsWith(".full.d.ts") })
    }

    fun testEnvironmentGivesEs2020Types() {
        val service = AppsScriptEnvironmentService.getInstance(project)
        val mappings = JSLibraryMappings.getInstance(project)
        try {
            service.enableEnvironment()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertTrue(mappings.isAssociatedWithProject(AppsScriptEcmaScriptLibrary.LIBRARY_NAME))
            assertEquals("lib.es2020.string.d.ts", resolvedFileOf("matchAll"))

            service.disableEnvironment()
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertFalse(mappings.isAssociatedWithProject(AppsScriptEcmaScriptLibrary.LIBRARY_NAME))
        } finally {
            service.disableEnvironment()
            val manager = JSLibraryManager.getInstance(project)
            WriteAction.run<RuntimeException> {
                manager.getLibraryByName(AppsScriptEcmaScriptLibrary.LIBRARY_NAME)?.let(manager::removeLibrary)
                manager.commitChanges(RootsChangeRescanningInfo.TOTAL_RESCAN)
            }
        }
    }

    /** The name of the file that declares the method [name] called in a fresh file. */
    private fun resolvedFileOf(name: String): String? {
        val file = myFixture.configureByText("Es2020-${System.nanoTime()}.js", "'abc'.$name(/b/g)")
        val reference = PsiTreeUtil.findChildrenOfType(file, JSReferenceExpression::class.java)
            .first { it.referenceName == name }
        return reference.resolve()?.containingFile?.name
    }
}
