package com.internal.appsscript.completion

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
import com.intellij.lang.javascript.psi.JSExpressionStatement
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSProperty
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSVarStatement
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.openapi.editor.Document
import com.intellij.patterns.PlatformPatterns
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.ProcessingContext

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

        // Collect symbols already destructured from each library in this file to avoid duplicate suggestions
        val importedByLibrary = collectExistingDestructuredImports(file)

        for (symbol in symbols) {
            if (symbol.name in importedByLibrary[symbol.libraryName].orEmpty()) {
                continue
            }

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

    private fun collectExistingDestructuredImports(file: JSFile): Map<String, Set<String>> {
        val map = mutableMapOf<String, MutableSet<String>>()
        for (stmt in file.statements) {
            if (stmt !is JSVarStatement) continue
            for (decl in stmt.declarations) {
                if (decl !is JSDestructuringElement) continue
                val libName = (decl.initializer as? JSReferenceExpression)
                    ?.takeIf { it.qualifier == null }
                    ?.referenceName
                    ?: continue
                val targetObj = decl.target as? JSDestructuringObject ?: continue
                val set = map.getOrPut(libName) { mutableSetOf() }
                for (prop in targetObj.properties) {
                    prop.name?.let { set.add(it) }
                    (prop.destructuringElement as? JSVariable)?.name?.let { set.add(it) }
                }
            }
        }
        return map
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
        insertOrMergeDestructuringImport(jsFile, document, symbol.libraryName, symbol.name)
        psiDocManager.commitDocument(document)
    }

    private fun insertOrMergeDestructuringImport(
        file: JSFile,
        document: Document,
        libraryName: String,
        symbolName: String
    ) {
        val existingObj = findDestructuringObjectForLibrary(file, libraryName)
        if (existingObj != null) {
            val alreadyImported = existingObj.properties.any { prop ->
                prop.name == symbolName || (prop.destructuringElement as? JSVariable)?.name == symbolName
            }
            if (alreadyImported) return

            mergeIntoExistingDestructuring(existingObj, document, symbolName)
            return
        }

        val semicolon = if (fileUsesSemicolons(file)) ";" else ""
        val importLine = "const { $symbolName } = $libraryName$semicolon"
        val insertionPoint = findTopInsertionOffset(file, document)

        val chars = document.charsSequence
        val prefix = if (insertionPoint.offset > 0 && chars[insertionPoint.offset - 1] != '\n') "\n" else ""
        val suffix = when {
            insertionPoint.afterExistingDestructuring -> "\n"
            insertionPoint.offset >= chars.length -> "\n"
            chars[insertionPoint.offset] == '\n' -> "\n"
            else -> "\n\n"
        }

        document.insertString(insertionPoint.offset, "$prefix$importLine$suffix")
    }

    private fun findDestructuringObjectForLibrary(
        file: JSFile,
        libraryName: String
    ): JSDestructuringObject? {
        for (stmt in file.statements) {
            if (stmt !is JSVarStatement) continue
            for (decl in stmt.declarations) {
                if (decl !is JSDestructuringElement) continue
                val initRef = decl.initializer as? JSReferenceExpression ?: continue
                if (initRef.qualifier == null && initRef.referenceName == libraryName) {
                    val obj = decl.target as? JSDestructuringObject
                    if (obj != null) return obj
                }
            }
        }
        return null
    }

    private fun mergeIntoExistingDestructuring(
        obj: JSDestructuringObject,
        document: Document,
        symbolName: String
    ) {
        val properties = obj.properties
        val objRange = obj.textRange
        val objText = obj.text

        if (properties.isEmpty()) {
            // Replace `{}` or `{ }` with `{ symbolName }`
            document.replaceString(objRange.startOffset, objRange.endOffset, "{ $symbolName }")
            return
        }

        val lastProp = properties.last()
        val lastPropEnd = lastProp.textRange.endOffset
        val isMultiLine = objText.contains('\n')

        if (!isMultiLine) {
            document.insertString(lastPropEnd, ", $symbolName")
        } else {
            val chars = document.charsSequence
            val lineNum = document.getLineNumber(lastProp.textRange.startOffset)
            val lineStart = document.getLineStartOffset(lineNum)
            val lineText = chars.subSequence(lineStart, lastProp.textRange.startOffset).toString()
            val indent = lineText.takeWhile { it == ' ' || it == '\t' }

            val betweenLastAndBrace = chars.subSequence(lastPropEnd, objRange.endOffset - 1).toString()
            val hasTrailingComma = betweenLastAndBrace.trimStart().startsWith(",")
            if (hasTrailingComma) {
                val commaIdx = betweenLastAndBrace.indexOf(',')
                document.insertString(lastPropEnd + commaIdx + 1, "\n$indent$symbolName")
            } else {
                document.insertString(lastPropEnd, ",\n$indent$symbolName")
            }
        }
    }

    private data class InsertionPoint(
        val offset: Int,
        val afterExistingDestructuring: Boolean
    )

    private fun findTopInsertionOffset(file: JSFile, document: Document): InsertionPoint {
        var lastLibraryImportEnd: Int? = null
        var headerEndOffset = 0

        var child: PsiElement? = file.firstChild
        while (child != null) {
            when {
                child is PsiWhiteSpace -> {
                    child = child.nextSibling
                    continue
                }
                child is PsiComment -> {
                    if (lastLibraryImportEnd == null) {
                        headerEndOffset = endOfLineOffset(document, child.textRange.endOffset)
                    }
                    child = child.nextSibling
                    continue
                }
                isUseStrictDirective(child) -> {
                    if (lastLibraryImportEnd == null) {
                        headerEndOffset = endOfLineOffset(document, child.textRange.endOffset)
                    }
                    child = child.nextSibling
                    continue
                }
                isLibraryDestructuringStatement(child) -> {
                    lastLibraryImportEnd = endOfLineOffset(document, child.textRange.endOffset)
                    child = child.nextSibling
                    continue
                }
                else -> break
            }
        }

        return if (lastLibraryImportEnd != null) {
            InsertionPoint(lastLibraryImportEnd, afterExistingDestructuring = true)
        } else {
            InsertionPoint(headerEndOffset, afterExistingDestructuring = false)
        }
    }

    private fun endOfLineOffset(document: Document, offset: Int): Int {
        val len = document.textLength
        if (offset >= len) return len
        val line = document.getLineNumber(offset)
        val lineEnd = document.getLineEndOffset(line)
        return if (lineEnd < len && document.charsSequence[lineEnd] == '\n') lineEnd + 1 else lineEnd
    }

    private fun isUseStrictDirective(element: PsiElement): Boolean {
        if (element !is JSExpressionStatement) return false
        val lit = element.expression as? JSLiteralExpression ?: return false
        return lit.stringValue == "use strict"
    }

    private fun isLibraryDestructuringStatement(element: PsiElement): Boolean {
        if (element !is JSVarStatement) return false
        val decl = element.declarations.singleOrNull() as? JSDestructuringElement ?: return false
        return decl.target is JSDestructuringObject && decl.initializer is JSReferenceExpression
    }

    private fun fileUsesSemicolons(file: JSFile): Boolean {
        var withSemi = 0
        var withoutSemi = 0
        for (stmt in file.statements.take(15)) {
            if (stmt is JSVarStatement || stmt is JSExpressionStatement) {
                val trimmed = stmt.text.trimEnd()
                if (trimmed.endsWith(";")) withSemi++ else withoutSemi++
            }
        }
        return withSemi > withoutSemi
    }
}
