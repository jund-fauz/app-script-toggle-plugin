package com.internal.appsscript.codevision

import com.intellij.codeInsight.codeVision.CodeVisionAnchorKind
import com.intellij.codeInsight.codeVision.CodeVisionEntry
import com.intellij.codeInsight.codeVision.CodeVisionRelativeOrdering
import com.intellij.codeInsight.codeVision.settings.CodeVisionGroupSettingProvider
import com.intellij.codeInsight.codeVision.ui.model.TextCodeVisionEntry
import com.intellij.codeInsight.hints.InlayHintsUtils
import com.intellij.codeInsight.hints.codeVision.DaemonBoundCodeVisionProvider
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSFunctionExpression
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.internal.appsscript.service.AppsScriptEnvironmentService

/** Shows `Spreadsheet: <name>` above functions that open a spreadsheet with `createRequest`. */
class AppsScriptSpreadsheetCodeVisionProvider : DaemonBoundCodeVisionProvider {

    override val id: String = ID
    override val name: String = NAME
    override val defaultAnchor: CodeVisionAnchorKind = CodeVisionAnchorKind.Top
    override val relativeOrderings: List<CodeVisionRelativeOrdering> =
        listOf(CodeVisionRelativeOrdering.CodeVisionRelativeOrderingFirst)

    override fun computeForEditor(editor: Editor, file: PsiFile): List<Pair<TextRange, CodeVisionEntry>> {
        if (file !is JSFile) return emptyList()
        if (!AppsScriptEnvironmentService.getInstance(file.project).isEnvironmentEnabled()) return emptyList()
        return AppsScriptSpreadsheetNames.find(file).map { (function, names) ->
            val anchor = if (function is JSFunctionExpression) function.nameIdentifier ?: function else function
            val shown = names.take(MAX_SHOWN).joinToString(", ")
            val more = if (names.size > MAX_SHOWN) ", +${names.size - MAX_SHOWN} more" else ""
            val text = "Spreadsheet: $shown$more"
            InlayHintsUtils.getTextRangeWithoutLeadingCommentsAndWhitespaces(anchor) to
                TextCodeVisionEntry(text, id, null, text, names.joinToString("\n"), emptyList())
        }
    }

    class SettingProvider : CodeVisionGroupSettingProvider {
        override val groupId: String = ID
        override val groupName: String = NAME
        override val description: String =
            "Shows the name of the spreadsheet a function opens with <code>createRequest</code>."
    }

    companion object {
        const val ID = "AppsScriptSpreadsheet"
        private const val NAME = "Apps Script spreadsheet"
        private const val MAX_SHOWN = 3
    }
}
