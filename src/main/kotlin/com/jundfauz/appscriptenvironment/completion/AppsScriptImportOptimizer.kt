package com.jundfauz.appscriptenvironment.completion

import com.intellij.lang.ImportOptimizer
import com.intellij.lang.LanguageImportStatements
import com.intellij.lang.javascript.psi.JSDestructuringElement
import com.intellij.lang.javascript.psi.JSDestructuringObject
import com.intellij.lang.javascript.psi.JSDestructuringProperty
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSVarStatement
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.Processor

/**
 * Optimizes top-level Google Apps Script library destructuring imports
 * (e.g., `const { initStorage, response, getPayload } = MASTER`):
 * - Removes destructured bindings that no project file uses (Apps Script files share one global scope)
 * - Deletes the statement if all bindings are unused
 * - Merges duplicate destructuring statements for the same library
 * - Sorts remaining bindings alphabetically
 */
class AppsScriptImportOptimizer : ImportOptimizer {

    override fun supports(file: PsiFile): Boolean {
        if (file !is JSFile) return false
        val activeLibs = AppsScriptLibrarySymbolService.getInstance(file.project)
            .getActiveLibraryNamesForFile(file.virtualFile?.path)
        return activeLibs.isNotEmpty()
    }

    override fun processFile(file: PsiFile): Runnable {
        val jsFile = file as? JSFile ?: return EmptyRunnable
        val project = jsFile.project
        val activeLibraries = AppsScriptLibrarySymbolService.getInstance(project)
            .getActiveLibraryNamesForFile(jsFile.virtualFile?.path)
        if (activeLibraries.isEmpty()) return EmptyRunnable

        val document = PsiDocumentManager.getInstance(project).getDocument(jsFile) ?: return EmptyRunnable
        val delegateOptimizer = LanguageImportStatements.INSTANCE.allForLanguage(jsFile.language)
            .firstOrNull { it !is AppsScriptImportOptimizer && it.supports(jsFile) }
        val delegateRunnable = delegateOptimizer?.processFile(jsFile)

        val initialPlan = buildOptimizationPlan(jsFile, document, activeLibraries)
        if (initialPlan.edits.isEmpty() && delegateRunnable == null) return EmptyRunnable

        return object : ImportOptimizer.CollectingInfoRunnable {
            override fun run() {
                delegateRunnable?.run()

                val psiDocManager = PsiDocumentManager.getInstance(project)
                val doc = psiDocManager.getDocument(jsFile) ?: return
                psiDocManager.commitDocument(doc)

                val plan = if (delegateRunnable != null) {
                    buildOptimizationPlan(jsFile, doc, activeLibraries)
                } else {
                    initialPlan
                }

                // Apply edits in reverse offset order to preserve earlier offsets
                for (edit in plan.edits.sortedByDescending { it.range.startOffset }) {
                    if (edit.range.endOffset <= doc.textLength) {
                        doc.replaceString(edit.range.startOffset, edit.range.endOffset, edit.replacement)
                    }
                }
                if (plan.edits.isNotEmpty()) {
                    psiDocManager.commitDocument(doc)
                }
            }

            override fun getUserNotificationInfo(): String? {
                val delegateInfo = (delegateRunnable as? ImportOptimizer.CollectingInfoRunnable)
                    ?.userNotificationInfo
                    ?.takeIf { it.isNotBlank() }
                val ownInfo = initialPlan.notificationInfo
                return listOfNotNull(delegateInfo, ownInfo).joinToString("; ").ifBlank { null }
            }
        }
    }

    private data class DocumentEdit(
        val range: TextRange,
        val replacement: String
    )

    private data class OptimizationPlan(
        val edits: List<DocumentEdit>,
        val notificationInfo: String?
    )

    private data class LibraryDestructuringStmt(
        val statement: JSVarStatement,
        val destructuringObj: JSDestructuringObject,
        val libraryName: String,
        val keyword: String,
        val properties: List<JSDestructuringProperty>
    )

    private data class KeptProperty(
        val sortKey: String,
        val dedupeKey: String,
        val text: String
    )

    private fun buildOptimizationPlan(
        file: JSFile,
        document: Document,
        activeLibraries: Set<String>
    ): OptimizationPlan {
        val candidates = mutableListOf<LibraryDestructuringStmt>()
        for (stmt in file.statements) {
            if (stmt !is JSVarStatement) continue
            val decl = stmt.declarations.singleOrNull() as? JSDestructuringElement ?: continue
            val obj = decl.target as? JSDestructuringObject ?: continue
            val initRef = decl.initializer as? JSReferenceExpression ?: continue
            if (initRef.qualifier != null) continue
            val libName = initRef.referenceName ?: continue
            if (libName !in activeLibraries) continue

            val props = obj.properties.toList()
            // Skip statements with rest properties (`const { a, ...rest } = MASTER`)
            if (props.any { it.isRest }) continue

            val keyword = stmt.varKeyword?.text ?: "const"
            candidates.add(LibraryDestructuringStmt(stmt, obj, libName, keyword, props))
        }

        if (candidates.isEmpty()) {
            return OptimizationPlan(emptyList(), null)
        }

        val grouped = candidates.groupBy { it.libraryName to it.keyword }
        val edits = mutableListOf<DocumentEdit>()
        var removedBindings = 0
        var mergedStatements = 0
        var sortedStatements = 0

        for ((groupKey, stmts) in grouped) {
            val (libraryName, keyword) = groupKey
            val primary = stmts.first()
            val duplicates = stmts.drop(1)

            val keptByDedupe = LinkedHashMap<String, KeptProperty>()
            val originalOrderKeys = mutableListOf<String>()
            var totalPropsInGroup = 0

            for ((index, item) in stmts.withIndex()) {
                for (prop in item.properties) {
                    totalPropsInGroup++
                    val boundVars = PsiTreeUtil.findChildrenOfType(prop, JSVariable::class.java)
                    val isUsed = boundVars.isEmpty() || boundVars.any { variable ->
                        isVariableUsedInFile(variable, prop, file) ||
                            AppsScriptGlobalUsageSearch.isUsedInOtherFiles(variable, file)
                    }
                    if (!isUsed) {
                        removedBindings++
                        continue
                    }

                    val propText = prop.text.trim()
                    val sortKey = (prop.name ?: propText).lowercase()
                    val dedupeKey = propText.replace(Regex("\\s+"), " ")
                    if (index == 0) {
                        originalOrderKeys.add(dedupeKey)
                    }
                    keptByDedupe.putIfAbsent(dedupeKey, KeptProperty(sortKey, dedupeKey, propText))
                }
            }

            // Duplicate statements are always removed (their used bindings merge into primary)
            for (dup in duplicates) {
                edits.add(DocumentEdit(deletionRangeForStatement(dup.statement, document), ""))
                mergedStatements++
            }

            if (keptByDedupe.isEmpty()) {
                edits.add(DocumentEdit(deletionRangeForStatement(primary.statement, document), ""))
                continue
            }

            val sortedKept = keptByDedupe.values.sortedWith(
                compareBy<KeptProperty> { it.sortKey }.thenBy { it.text }
            )
            val newOrderKeys = sortedKept.map { it.dedupeKey }
            val wasReordered = duplicates.isEmpty() &&
                sortedKept.size == primary.properties.size &&
                newOrderKeys != originalOrderKeys
            if (wasReordered) {
                sortedStatements++
            }

            val newStmtText = formatDestructuringStatement(
                primary = primary,
                document = document,
                keyword = keyword,
                libraryName = libraryName,
                keptTexts = sortedKept.map { it.text }
            )

            if (newStmtText != primary.statement.text) {
                edits.add(DocumentEdit(primary.statement.textRange, newStmtText))
            }
        }

        val info = buildNotificationInfo(removedBindings, mergedStatements, sortedStatements)
        return OptimizationPlan(edits, info)
    }

    private fun isVariableUsedInFile(
        variable: JSVariable,
        declaringProp: JSDestructuringProperty,
        file: JSFile
    ): Boolean {
        var used = false
        ReferencesSearch.search(variable, LocalSearchScope(file)).forEach(Processor { ref ->
            if (!PsiTreeUtil.isAncestor(declaringProp, ref.element, false)) {
                used = true
                return@Processor false
            }
            true
        })
        return used
    }

    private fun formatDestructuringStatement(
        primary: LibraryDestructuringStmt,
        document: Document,
        keyword: String,
        libraryName: String,
        keptTexts: List<String>
    ): String {
        val originalText = primary.statement.text
        val semicolon = if (originalText.trimEnd().endsWith(";")) ";" else ""
        val objText = primary.destructuringObj.text
        val isMultiLine = objText.contains('\n')

        if (!isMultiLine) {
            return "$keyword { ${keptTexts.joinToString(", ")} } = $libraryName$semicolon"
        }

        val chars = document.charsSequence
        val firstProp = primary.properties.firstOrNull()
        val propIndent = if (firstProp != null) {
            val lineStart = document.getLineStartOffset(document.getLineNumber(firstProp.textRange.startOffset))
            chars.subSequence(lineStart, firstProp.textRange.startOffset).toString()
                .takeWhile { it == ' ' || it == '\t' }
        } else {
            "  "
        }

        val stmtLineStart = document.getLineStartOffset(document.getLineNumber(primary.statement.textRange.startOffset))
        val baseIndent = chars.subSequence(stmtLineStart, primary.statement.textRange.startOffset).toString()
            .takeWhile { it == ' ' || it == '\t' }

        val lastProp = primary.properties.lastOrNull()
        val hasTrailingComma = if (lastProp != null) {
            val between = chars.subSequence(lastProp.textRange.endOffset, primary.destructuringObj.textRange.endOffset - 1).toString()
            between.trimStart().startsWith(",")
        } else {
            false
        }

        val body = keptTexts.mapIndexed { idx, text ->
            val comma = if (idx < keptTexts.lastIndex || hasTrailingComma) "," else ""
            "$propIndent$text$comma"
        }.joinToString("\n")

        return "$keyword {\n$body\n$baseIndent} = $libraryName$semicolon"
    }

    private fun deletionRangeForStatement(statement: JSVarStatement, document: Document): TextRange {
        val textLength = document.textLength
        val chars = document.charsSequence
        val range = statement.textRange

        val startLine = document.getLineNumber(range.startOffset)
        val lineStart = document.getLineStartOffset(startLine)
        val beforeOnLine = chars.subSequence(lineStart, range.startOffset).toString()
        val deleteStart = if (beforeOnLine.isBlank()) lineStart else range.startOffset

        val endLine = document.getLineNumber(range.endOffset)
        val lineEnd = document.getLineEndOffset(endLine)
        val afterOnLine = chars.subSequence(range.endOffset, lineEnd).toString()

        var deleteEnd = range.endOffset
        if (afterOnLine.isBlank()) {
            deleteEnd = if (lineEnd < textLength && chars[lineEnd] == '\n') lineEnd + 1 else lineEnd
            // If deleting at the very top of the file leaves a leading blank line, consume one blank line too
            if (deleteStart == 0 && deleteEnd < textLength && chars[deleteEnd] == '\n') {
                deleteEnd++
            }
        }
        return TextRange(deleteStart, deleteEnd)
    }

    private fun buildNotificationInfo(
        removedBindings: Int,
        mergedStatements: Int,
        sortedStatements: Int
    ): String? {
        val parts = mutableListOf<String>()
        if (removedBindings > 0) {
            val word = if (removedBindings == 1) "import" else "imports"
            parts.add("removed $removedBindings unused Apps Script $word")
        }
        if (mergedStatements > 0) {
            val word = if (mergedStatements == 1) "statement" else "statements"
            parts.add("merged $mergedStatements Apps Script import $word")
        }
        if (parts.isEmpty() && sortedStatements > 0) {
            parts.add("sorted Apps Script imports")
        }
        return if (parts.isEmpty()) null else parts.joinToString(", ").replaceFirstChar { it.uppercase() }
    }

    companion object {
        private val EmptyRunnable = Runnable {}
    }
}
