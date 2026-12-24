package com.jundfauz.appscriptenvironment.typecheck

import com.intellij.lang.annotation.AnnotationHolder
import com.intellij.lang.annotation.ExternalAnnotator
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.lang.javascript.DialectDetector
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile

/** Shows the errors of the TypeScript compiler in Apps Script files. `// @ts-ignore` and `// @ts-nocheck` hide them. */
class AppsScriptTypeCheckAnnotator :
    ExternalAnnotator<AppsScriptTypeCheckAnnotator.Input, List<AppsScriptTypeError>>() {

    class Input(val project: Project, val request: AppsScriptTypeCheckRequest)

    override fun collectInformation(file: PsiFile, editor: Editor, hasErrors: Boolean): Input? = collectInformation(file)

    override fun collectInformation(file: PsiFile): Input? {
        if (file !is JSFile || DialectDetector.isTypeScript(file)) return null
        val virtualFile = file.originalFile.virtualFile ?: return null
        return AppsScriptTypeCheckRequest.create(file.project, virtualFile)?.let { Input(file.project, it) }
    }

    override fun doAnnotate(input: Input?): List<AppsScriptTypeError>? =
        input?.let { AppsScriptTypeCheckService.getInstance(it.project).check(it.request) }

    override fun apply(file: PsiFile, errors: List<AppsScriptTypeError>?, holder: AnnotationHolder) {
        for (error in errors.orEmpty()) {
            val range = TextRange(error.start, maxOf(error.start, error.end)).intersection(file.textRange) ?: continue
            val severity = if (error.warning) HighlightSeverity.WARNING else HighlightSeverity.ERROR
            holder.newAnnotation(severity, "TS${error.code}: ${error.message}").range(range).create()
        }
    }
}
