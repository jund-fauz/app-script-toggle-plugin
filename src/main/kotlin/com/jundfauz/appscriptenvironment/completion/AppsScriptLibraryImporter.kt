package com.jundfauz.appscriptenvironment.completion

import com.intellij.lang.javascript.psi.JSDestructuringElement
import com.intellij.lang.javascript.psi.JSDestructuringObject
import com.intellij.lang.javascript.psi.JSExpressionStatement
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSVarStatement
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil

/** Inserts `const { symbol } = LIBRARY` at the top of a file, merging into an existing import when possible. */
internal object AppsScriptLibraryImporter {

    fun insertOrMergeDestructuringImport(
        file: JSFile,
        document: Document,
        libraryName: String,
        symbolName: String
    ) {
        val existingObj = findDestructuringObjectForLibrary(file, libraryName)
        if (existingObj != null) {
            val alreadyImported = existingObj.properties.any { prop ->
                // Compare the bound name only: `{ response: r }` does not bring `response` into scope
                PsiTreeUtil.findChildrenOfType(prop, JSVariable::class.java).any { it.name == symbolName }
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
        if (lastProp.isRest) {
            // A rest element must stay last
            document.insertString(lastProp.textRange.startOffset, "$symbolName, ")
            return
        }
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
