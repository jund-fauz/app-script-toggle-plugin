package com.internal.appsscript.hints

import com.intellij.codeInsight.hints.InlayHintsUtils
import com.intellij.codeInsight.hints.declarative.AboveLineIndentedPosition
import com.intellij.codeInsight.hints.declarative.HintColorKind
import com.intellij.codeInsight.hints.declarative.HintFontSize
import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayHintsCollector
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.OwnBypassCollector
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSFunctionExpression
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiFile
import com.internal.appsscript.service.AppsScriptEnvironmentService

/**
 * Shows `Spreadsheet: <name>`, below it `Sheet: <names>` and then one line per option or range, such as
 * `Except: <names>`, above functions that call `createRequest`. These are inlays rather than code vision because code vision puts everything above a function on one line.
 */
class AppsScriptSpreadsheetHintsProvider : InlayHintsProvider {

    override fun createCollector(file: PsiFile, editor: Editor): InlayHintsCollector? {
        if (file !is JSFile) return null
        if (!AppsScriptEnvironmentService.getInstance(file.project).isEnvironmentEnabled()) return null
        return Collector()
    }

    private class Collector : OwnBypassCollector {
        override fun collectHintsForFile(file: PsiFile, sink: InlayTreeSink) {
            for ((function, targets) in AppsScriptRequestTargets.find(file as? JSFile ?: return)) {
                val anchor = if (function is JSFunctionExpression) function.nameIdentifier ?: function else function
                val offset = InlayHintsUtils.getTextRangeWithoutLeadingCommentsAndWhitespaces(anchor).startOffset
                val tooltip = targets.distinct().joinToString("\n") { target ->
                    listOf(target.spreadsheets, target.sheets).filter { it.isNotEmpty() }
                        .joinToString(" → ") { it.joinToString(" | ") }
                }
                val spreadsheets = targets.flatMapTo(linkedSetOf()) { it.spreadsheets }
                val sheets = targets.flatMapTo(linkedSetOf()) { it.sheets }
                addLine(sink, offset, SPREADSHEET_PRIORITY, "Spreadsheet: ", spreadsheets, ", ", tooltip)
                addLine(sink, offset, SHEET_PRIORITY, "Sheet: ", sheets, " | ", tooltip)
                val labels = targets.flatMapTo(linkedSetOf()) { it.details.keys }
                    .sortedBy { DETAIL_ORDER.indexOf(it).takeIf { index -> index >= 0 } ?: DETAIL_ORDER.size }
                labels.forEachIndexed { index, label ->
                    val values = targets.flatMapTo(linkedSetOf()) { it.details[label].orEmpty() }
                    addLine(sink, offset, SHEET_PRIORITY + 1 + index, "$label: ", values, " | ", tooltip)
                }
            }
        }

        private fun addLine(
            sink: InlayTreeSink,
            offset: Int,
            verticalPriority: Int,
            label: String,
            values: Set<String>,
            separator: String,
            tooltip: String
        ) {
            if (values.isEmpty()) return
            val more = if (values.size > MAX_SHOWN) "$separator+${values.size - MAX_SHOWN} more" else ""
            val text = label + values.take(MAX_SHOWN).joinToString(separator) + more
            sink.addPresentation(AboveLineIndentedPosition(offset, verticalPriority), null, tooltip, FORMAT) {
                segments(text).forEach { text(it) }
            }
        }

        /** The platform cuts each text node after [MAX_SEGMENT] characters, so longer text needs several. */
        private fun segments(text: String): List<String> {
            val result = mutableListOf<String>()
            var start = 0
            while (start < text.length) {
                var end = minOf(start + MAX_SEGMENT, text.length)
                if (end < text.length && text[end - 1].isHighSurrogate()) end--
                result += text.substring(start, end)
                start = end
            }
            return result.take(MAX_SEGMENTS)
        }
    }

    companion object {
        const val ID = "appsscript.spreadsheet"
        private const val MAX_SHOWN = 3
        private const val MAX_SEGMENT = 30
        private const val MAX_SEGMENTS = 50
        // lower priorities are shown higher up
        private const val SPREADSHEET_PRIORITY = 0
        private const val SHEET_PRIORITY = 1
        private val DETAIL_ORDER = listOf("Except", "Range")
        private val FORMAT =
            HintFormat.default.withColorKind(HintColorKind.TextWithoutBackground).withFontSize(HintFontSize.ABitSmallerThanInEditor)
    }
}
