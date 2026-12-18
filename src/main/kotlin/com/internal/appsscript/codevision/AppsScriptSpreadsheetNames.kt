package com.internal.appsscript.codevision

import com.intellij.lang.javascript.JSTokenTypes
import com.intellij.lang.javascript.psi.JSAssignmentExpression
import com.intellij.lang.javascript.psi.JSBinaryExpression
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSConditionalExpression
import com.intellij.lang.javascript.psi.JSDefinitionExpression
import com.intellij.lang.javascript.psi.JSDestructuringProperty
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSParameter
import com.intellij.lang.javascript.psi.JSParenthesizedExpression
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSSpreadExpression
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.lang.javascript.psi.ecma6.JSStringTemplateExpression
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil

/**
 * Finds the spreadsheets functions open with `createRequest(spreadsheetIdOrTitle, ...)`. Values only known at runtime
 * stay in the name as `{expression}`.
 */
object AppsScriptSpreadsheetNames {

    const val ACTIVE = "(active)"

    private const val CREATE_REQUEST = "createRequest"
    private const val MAX_DEPTH = 5

    /** Functions that take the name of a spreadsheet first and return its id. */
    private val ID_BY_NAME_FUNCTIONS = setOf("getFileIdByName", "generateSpreadsheet")
    private val SPREADSHEET_ID = Regex("[\\w-]{40,}")

    /** Spreadsheet names by the named function that opens them; functions without a known name are left out. */
    fun find(file: JSFile): Map<JSFunction, Set<String>> {
        val result = linkedMapOf<JSFunction, MutableSet<String>>()
        for (call in PsiTreeUtil.findChildrenOfType(file, JSCallExpression::class.java)) {
            if ((call.methodExpression as? JSReferenceExpression)?.referenceName != CREATE_REQUEST) continue
            val function = enclosingNamedFunction(call) ?: continue
            val names = requestedNames(call)
            if (names.isNotEmpty()) result.getOrPut(function) { linkedSetOf() } += names
        }
        return result
    }

    /** Callbacks such as those of `forEach` have no name, so the function around them counts. */
    private fun enclosingNamedFunction(call: PsiElement): JSFunction? =
        generateSequence(PsiTreeUtil.getParentOfType(call, JSFunction::class.java)) {
            PsiTreeUtil.getParentOfType(it, JSFunction::class.java)
        }.firstOrNull { it.name != null }

    private fun requestedNames(call: JSCallExpression): Set<String> {
        val argument = call.arguments.firstOrNull() ?: return setOf(ACTIVE)
        if (argument is JSLiteralExpression && argument.isNullLiteral || argument.text == "undefined") return setOf(ACTIVE)
        return names(argument, 0).filterNotTo(linkedSetOf()) { it.isBlank() || SPREADSHEET_ID.matches(it) }
    }

    private fun names(expression: JSExpression?, depth: Int): Set<String> {
        if (depth > MAX_DEPTH) return emptySet()
        return when (expression) {
            is JSStringTemplateExpression -> setOf(templateText(expression, depth))
            is JSLiteralExpression -> setOfNotNull(expression.stringValue)
            is JSParenthesizedExpression -> names(expression.innerExpression, depth)
            is JSConditionalExpression -> names(expression.thenBranch, depth) + names(expression.elseBranch, depth)
            is JSBinaryExpression -> binaryNames(expression, depth)
            is JSCallExpression -> {
                val callee = (expression.methodExpression as? JSReferenceExpression)?.referenceName
                if (callee in ID_BY_NAME_FUNCTIONS) names(expression.arguments.firstOrNull(), depth) else emptySet()
            }
            is JSReferenceExpression -> when (val target = expression.resolve()) {
                is JSParameter -> passedNames(target, expression.containingFile, depth + 1)
                is JSVariable -> assignedNames(target, expression.containingFile, depth + 1)
                else -> emptySet()
            }
            else -> emptySet()
        }
    }

    private fun binaryNames(expression: JSBinaryExpression, depth: Int): Set<String> =
        when (expression.operationSign) {
            JSTokenTypes.PLUS ->
                setOf(partText(expression.lOperand, depth) + partText(expression.rOperand, depth))
            JSTokenTypes.OROR, JSTokenTypes.QUEST_QUEST ->
                names(expression.lOperand, depth) + names(expression.rOperand, depth)
            else -> emptySet()
        }

    private fun templateText(template: JSStringTemplateExpression, depth: Int): String {
        val text = template.text
        val result = StringBuilder()
        var start = 1
        for (argument in template.arguments) {
            val range = argument.textRangeInParent
            result.append(text, start, text.lastIndexOf("\${", range.startOffset))
            result.append(partText(argument, depth))
            start = text.indexOf('}', range.endOffset) + 1
        }
        return result.append(text, start, maxOf(start, text.length - 1)).toString()
    }

    /** The text of one part of a name: its value if there is exactly one, else `{expression}`. */
    private fun partText(expression: JSExpression?, depth: Int): String {
        if (expression == null) return ""
        if (expression is JSLiteralExpression && expression.isNumericLiteral) return expression.text
        // what callers pass varies per call, which would hide that the name is built from a parameter
        val isParameter = expression is JSReferenceExpression && expression.resolve() is JSParameter
        val value = if (isParameter) null else names(expression, depth + 1).singleOrNull()
        return value ?: "{${expression.text.replace(Regex("\\s+"), " ")}}"
    }

    private fun assignedNames(variable: JSVariable, file: PsiElement, depth: Int): Set<String> {
        // the initializer in `const { title = 'x' } = options` is only a default
        if (variable.parent is JSDestructuringProperty) return emptySet()
        val values = mutableListOf(variable.initializer)
        if (!variable.isConst && variable.containingFile == file) {
            PsiTreeUtil.findChildrenOfType(file, JSAssignmentExpression::class.java).mapNotNullTo(values) { assignment ->
                val target = (assignment.lOperand as? JSDefinitionExpression)?.expression as? JSReferenceExpression
                assignment.rOperand.takeIf {
                    assignment.operationSign == JSTokenTypes.EQ && target != null && target.qualifier == null &&
                        target.referenceName == variable.name && target.resolve() == variable
                }
            }
        }
        return values.flatMapTo(linkedSetOf()) { names(it, depth) }
    }

    /** What the calls in [file] pass for [parameter]. */
    private fun passedNames(parameter: JSParameter, file: PsiElement, depth: Int): Set<String> {
        val function = PsiTreeUtil.getParentOfType(parameter, JSFunction::class.java) ?: return emptySet()
        val functionName = function.name ?: return emptySet()
        val index = function.parameterVariables.indexOf(parameter)
        if (index < 0 || parameter.isRest || parameter.parent is JSDestructuringProperty) return emptySet()
        return PsiTreeUtil.findChildrenOfType(file, JSCallExpression::class.java).flatMapTo(linkedSetOf()) { call ->
            val callee = call.methodExpression as? JSReferenceExpression
            if (callee?.referenceName != functionName) return@flatMapTo emptySet()
            val target = callee.resolve()
            if (target != function && (target as? JSVariable)?.initializer != function) return@flatMapTo emptySet()
            val arguments = call.arguments
            if (arguments.take(index + 1).any { it is JSSpreadExpression }) return@flatMapTo emptySet()
            names(arguments.getOrNull(index) ?: parameter.initializer, depth)
        }
    }
}
