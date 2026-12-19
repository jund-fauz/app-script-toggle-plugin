package com.jundfauz.appscriptenvironment.completion

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.completion.PrioritizedLookupElement
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.lang.javascript.JSTokenTypes
import com.intellij.lang.javascript.JavascriptLanguage
import com.intellij.lang.javascript.psi.JSDestructuringElement
import com.intellij.lang.javascript.psi.JSDestructuringObject
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSProperty
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSVarStatement
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.patterns.PlatformPatterns
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.ProcessingContext

/**
 * Offers each library member exactly once: as an auto-import while it is not in scope, and as WebStorm's own item once
 * it is. Must run before WebStorm's contributors to filter out their items for members that are not imported yet.
 */
class AppsScriptLibraryCompletionContributor : CompletionContributor() {

    init {
        extend(
            CompletionType.BASIC,
            PlatformPatterns.psiElement().withLanguage(JavascriptLanguage),
            AppsScriptLibraryCompletionProvider()
        )
    }
}

private class AppsScriptLibraryCompletionProvider : CompletionProvider<CompletionParameters>() {

    override fun addCompletions(
        parameters: CompletionParameters,
        context: ProcessingContext,
        result: CompletionResultSet
    ) {
        val position = parameters.position
        val file = parameters.originalFile as? JSFile ?: return

        // Only complete unqualified identifier expressions (not obj.prop, not property keys, not declarations)
        val refExpr = position.parent as? JSReferenceExpression ?: return
        if (refExpr.qualifier != null) return
        if (PsiTreeUtil.getParentOfType(position, JSDestructuringObject::class.java) != null) return
        if (isObjectLiteralKeyPosition(refExpr)) return

        val project = file.project
        val symbolService = AppsScriptLibrarySymbolService.getInstance(project)
        val symbols = symbolService.getActiveLibrarySymbols(file.virtualFile?.path)
        if (symbols.isEmpty()) return

        val importedNames = collectImportedNames(file)
        val libraryFilePaths = symbolService.getActiveLibraryFilePaths()
        val missingSymbols = symbols.filter { symbol ->
            result.prefixMatcher.prefixMatches(symbol.name) &&
                symbol.name !in importedNames &&
                !AppsScriptProjectGlobals.isProjectGlobal(symbol.name, project, libraryFilePaths)
        }
        if (missingSymbols.isEmpty()) return

        // WebStorm offers library members as plain globals, which would insert them without an import
        val missingNames = missingSymbols.mapTo(HashSet()) { it.name }
        val localNames = HashSet<String>()
        result.runRemainingContributors(parameters) { completion ->
            val name = completion.lookupElement.lookupString
            if (name in missingNames) {
                val isLocal = completion.lookupElement.psiElement?.containingFile?.originalFile == file
                if (!isLocal) return@runRemainingContributors
                localNames.add(name)
            }
            result.passResult(completion)
        }

        for (symbol in missingSymbols) {
            // A local variable or parameter shadows the library member
            if (symbol.name in localNames) continue

            val icon = when (symbol.kind) {
                AppsScriptSymbolKind.FUNCTION -> AllIcons.Nodes.Function
                AppsScriptSymbolKind.CONSTANT -> AllIcons.Nodes.Constant
                AppsScriptSymbolKind.CLASS -> AllIcons.Nodes.Class
            }

            var builder = LookupElementBuilder.create(symbol.name)
                .withIcon(icon)
                .withTypeText(symbol.libraryName, true)
                .withInsertHandler(AppsScriptDestructuringInsertHandler(symbol))

            builder = when (symbol.kind) {
                AppsScriptSymbolKind.FUNCTION -> builder
                    .withTailText("${symbol.signatureText}  (auto-import from ${symbol.libraryName})", true)
                AppsScriptSymbolKind.CONSTANT -> {
                    val hint = if (symbol.valueHint.isNotEmpty()) " = ${symbol.valueHint}" else ""
                    builder.withTailText("$hint  (auto-import from ${symbol.libraryName})", true)
                }
                AppsScriptSymbolKind.CLASS -> builder
                    .withTailText("  (auto-import from ${symbol.libraryName})", true)
            }

            // JS locals/contextual items are not ranked on the PrioritizedLookupElement scale, so any positive value
            // outranks them (verified by test). Keep auto-import strictly below the baseline of 0.
            result.addElement(PrioritizedLookupElement.withPriority(builder, -1.0))
        }
    }

    private fun isObjectLiteralKeyPosition(refExpr: JSReferenceExpression): Boolean {
        val parent = refExpr.parent
        if (parent is JSObjectLiteralExpression) return true
        if (parent is JSProperty && parent.parent is JSObjectLiteralExpression) {
            val colon = parent.node.findChildByType(JSTokenTypes.COLON)
            return colon == null || refExpr.textRange.startOffset < colon.startOffset
        }
        return false
    }

    /** Names bound by library imports of this file; `{ response: send }` binds only `send`. */
    private fun collectImportedNames(file: JSFile): Set<String> {
        val names = HashSet<String>()
        for (stmt in file.statements) {
            if (stmt !is JSVarStatement) continue
            for (decl in stmt.declarations) {
                if (decl !is JSDestructuringElement) continue
                PsiTreeUtil.findChildrenOfType(decl.target, JSVariable::class.java).mapNotNullTo(names) { it.name }
            }
        }
        return names
    }
}

private class AppsScriptDestructuringInsertHandler(
    private val symbol: AppsScriptLibrarySymbol
) : InsertHandler<LookupElement> {

    override fun handleInsert(context: InsertionContext, item: LookupElement) {
        val project = context.project
        val document = context.document
        val editor = context.editor

        // 1. For functions, insert parentheses if not already present right after identifier
        if (symbol.kind == AppsScriptSymbolKind.FUNCTION) {
            val tail = context.tailOffset
            val chars = document.charsSequence
            val alreadyHasParen = tail < chars.length && chars[tail] == '('
            if (!alreadyHasParen) {
                document.insertString(tail, "()")
                editor.caretModel.moveToOffset(if (symbol.hasParams) tail + 1 else tail + 2)
            }
        }

        // 2. Commit and insert/merge top-level `const { ... } = LIB`
        val psiDocManager = PsiDocumentManager.getInstance(project)
        psiDocManager.commitDocument(document)

        val jsFile = psiDocManager.getPsiFile(document) as? JSFile ?: return
        AppsScriptLibraryImporter.insertOrMergeDestructuringImport(jsFile, document, symbol.libraryName, symbol.name)
        psiDocManager.commitDocument(document)
    }
}
