package com.jundfauz.appscriptenvironment.inspection

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.lang.javascript.DialectDetector
import com.intellij.lang.javascript.JSTokenTypes
import com.intellij.lang.javascript.psi.JSDefinitionExpression
import com.intellij.lang.javascript.psi.JSElementVisitor
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSPrefixExpression
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElementVisitor
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibraryImporter
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibrarySymbolService
import com.jundfauz.appscriptenvironment.completion.AppsScriptProjectGlobals
import com.jundfauz.appscriptenvironment.completion.AppsScriptSymbolKind

/**
 * Reports members of active Apps Script libraries that are used without an import such as
 * `const { initStorage } = MASTER`. WebStorm resolves them as globals, but they do not exist at runtime.
 */
class AppsScriptMissingLibraryImportInspection : LocalInspectionTool() {

    override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean): PsiElementVisitor {
        val file = holder.file as? JSFile ?: return PsiElementVisitor.EMPTY_VISITOR
        if (DialectDetector.isTypeScript(file)) return PsiElementVisitor.EMPTY_VISITOR

        val service = AppsScriptLibrarySymbolService.getInstance(holder.project)
        val filePath = file.originalFile.virtualFile?.path
        val libraryNames = service.getActiveLibraryNamesForFile(filePath)
        val symbolsByName = service.getActiveLibrarySymbols(filePath)
            .filter { it.name !in libraryNames }
            .groupBy { it.name }
        if (symbolsByName.isEmpty()) return PsiElementVisitor.EMPTY_VISITOR
        val libraryFilePaths = service.getActiveLibraryFilePaths()

        return object : JSElementVisitor() {
            override fun visitJSReferenceExpression(node: JSReferenceExpression) {
                super.visitJSReferenceExpression(node)
                if (node.qualifier != null) return
                val symbols = symbolsByName[node.referenceName] ?: return
                val nameElement = node.referenceNameElement ?: return

                val parent = node.parent
                if (parent is JSDefinitionExpression) return
                // `typeof name` is a safe existence check
                if (parent is JSPrefixExpression && parent.operationSign == JSTokenTypes.TYPEOF_KEYWORD) return
                if (isDeclaredOutsideLibraries(node, libraryFilePaths)) return
                if (AppsScriptProjectGlobals.isProjectGlobal(symbols.first().name, holder.project, libraryFilePaths)) return

                val symbol = symbols.first()
                val kind = when (symbol.kind) {
                    AppsScriptSymbolKind.FUNCTION -> "Function"
                    AppsScriptSymbolKind.CONSTANT -> "Constant"
                    AppsScriptSymbolKind.CLASS -> "Class"
                }
                val libraries = symbols.map { it.libraryName }.distinct()
                holder.registerProblem(
                    nameElement,
                    "$kind '${symbol.name}' is not imported from library ${libraries.joinToString(" or ")}",
                    ProblemHighlightType.GENERIC_ERROR_OR_WARNING,
                    *libraries.map { ImportFromLibraryFix(symbol.name, it) }.toTypedArray()
                )
            }
        }
    }

    /**
     * True when the name is a local, an import, or a global of the project (Apps Script files share one scope).
     * Browser globals do not count because they are unavailable in Apps Script.
     */
    private fun isDeclaredOutsideLibraries(node: JSReferenceExpression, libraryFilePaths: Set<String>): Boolean =
        node.multiResolve(false).any { result ->
            val target = result.element?.containingFile?.originalFile?.virtualFile ?: return@any false
            target.path !in libraryFilePaths && !target.name.startsWith("lib.dom.")
        }

    private class ImportFromLibraryFix(
        private val symbolName: String,
        private val libraryName: String
    ) : LocalQuickFix {

        override fun getName(): String = "Import '$symbolName' from $libraryName"

        override fun getFamilyName(): String = "Import from Apps Script library"

        override fun applyFix(project: Project, descriptor: ProblemDescriptor) {
            val file = descriptor.psiElement?.containingFile as? JSFile ?: return
            val document = file.fileDocument
            AppsScriptLibraryImporter.insertOrMergeDestructuringImport(file, document, libraryName, symbolName)
            PsiDocumentManager.getInstance(project).commitDocument(document)
        }
    }
}
