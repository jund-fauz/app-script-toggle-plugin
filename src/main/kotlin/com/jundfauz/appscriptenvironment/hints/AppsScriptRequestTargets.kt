package com.jundfauz.appscriptenvironment.hints

import com.intellij.lang.javascript.JSTokenTypes
import com.intellij.lang.javascript.psi.JSArrayLiteralExpression
import com.intellij.lang.javascript.psi.JSAssignmentExpression
import com.intellij.lang.javascript.psi.JSBinaryExpression
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSConditionalExpression
import com.intellij.lang.javascript.psi.JSDefinitionExpression
import com.intellij.lang.javascript.psi.JSDestructuringProperty
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSField
import com.intellij.lang.javascript.psi.JSFile
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSParameter
import com.intellij.lang.javascript.psi.JSParenthesizedExpression
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSSpreadExpression
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.lang.javascript.psi.ecma6.JSStringTemplateExpression
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibrarySymbolService
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibraryTypeHandler

/** What one `createRequest` call opens: the possible spreadsheet names and sheet selections. Either may be unknown. */
data class AppsScriptRequestTarget(val spreadsheets: Set<String>, val sheets: Set<String>)

/**
 * Finds what functions open with `createRequest(spreadsheetIdOrTitle, sheet, { except })`. Values only known at runtime
 * stay in the text as `{expression}`.
 */
class AppsScriptRequestTargets private constructor(private val file: JSFile) {

    /** Sheet names as the library sees them; [isString] if given as one string, which may be a preset like `MONTHLY`. */
    private data class SheetList(val items: List<String>, val isString: Boolean = false)

    private val calls: Collection<JSCallExpression> = PsiTreeUtil.findChildrenOfType(file, JSCallExpression::class.java)

    private fun find(): Map<JSFunction, List<AppsScriptRequestTarget>> {
        val result = linkedMapOf<JSFunction, MutableList<AppsScriptRequestTarget>>()
        for (call in calls) {
            if (calleeName(call) != CREATE_REQUEST) continue
            val function = enclosingNamedFunction(call) ?: continue
            val arguments = call.arguments
            if (arguments.any { it is JSSpreadExpression }) continue
            val target = AppsScriptRequestTarget(
                spreadsheets(arguments.getOrNull(0)),
                sheets(arguments.getOrNull(1), arguments.getOrNull(2))
            )
            if (target.spreadsheets.isNotEmpty() || target.sheets.isNotEmpty()) {
                result.getOrPut(function) { mutableListOf() } += target
            }
        }
        return result
    }

    /** Callbacks such as those of `forEach` have no name, so the function around them counts. */
    private fun enclosingNamedFunction(call: PsiElement): JSFunction? =
        generateSequence(PsiTreeUtil.getParentOfType(call, JSFunction::class.java)) {
            PsiTreeUtil.getParentOfType(it, JSFunction::class.java)
        }.firstOrNull { it.name != null }

    private fun calleeName(call: JSCallExpression): String? =
        (call.methodExpression as? JSReferenceExpression)?.referenceName

    private fun isNullish(argument: JSExpression?): Boolean =
        argument == null || argument is JSLiteralExpression && argument.isNullLiteral || argument.text == "undefined"

    // Spreadsheets

    private fun spreadsheets(argument: JSExpression?): Set<String> =
        if (isNullish(argument)) setOf(ACTIVE)
        else names(argument, 0).filterNotTo(linkedSetOf()) { it.isBlank() || SPREADSHEET_ID.matches(it) }

    private fun names(expression: JSExpression?, depth: Int): Set<String> =
        sources(expression, depth).flatMapTo(linkedSetOf()) { source ->
            when {
                source is JSCallExpression && calleeName(source) in ID_BY_NAME_FUNCTIONS ->
                    names(source.arguments.firstOrNull(), depth + 1)
                else -> setOfNotNull(stringText(source, depth))
            }
        }

    // Sheets

    private fun sheets(argument: JSExpression?, options: JSExpression?): Set<String> {
        if (isNullish(argument)) return emptySet()
        val excepts = exceptLists(options)
        return sheetLists(argument, 0).flatMapTo(linkedSetOf()) { list ->
            // like the library, which compares the whole value: `['MONTHLY']` is a sheet of that name
            val items = list.items.singleOrNull()?.takeIf { list.isString }?.let(PRESETS::get) ?: list.items
            if (items.isEmpty()) emptyList() else excepts.map { sheetText(items.distinct(), it, list.isString) }
        }
    }

    /** The `except` option; an empty list if there is none. */
    private fun exceptLists(options: JSExpression?): List<List<String>> =
        sources(options, 0).filterIsInstance<JSObjectLiteralExpression>()
            .mapNotNull { it.findProperty("except")?.value }
            .filterNot(::isNullish)
            .flatMap { sheetLists(it, 0) }
            .map { it.items.distinct() }
            .ifEmpty { listOf(emptyList()) }

    private fun sheetText(items: List<String>, except: List<String>, isString: Boolean): String {
        val remaining = items - except.toSet()
        // what is excluded from sheets only known at runtime has to be told
        val isOpen = isString && items.singleOrNull() in RUNTIME_PRESETS || items.any(::hasRuntimePart)
        val untold = except.filter { it !in items && (isOpen || hasRuntimePart(it)) }
        return (if (remaining.isEmpty()) NONE else listText(remaining)) +
            if (untold.isEmpty() || remaining.isEmpty()) "" else " except ${listText(untold)}"
    }

    private fun hasRuntimePart(text: String): Boolean = '{' in text

    private fun sheetLists(expression: JSExpression?, depth: Int): List<SheetList> {
        if (depth > MAX_DEPTH) return emptyList()
        return sources(expression, depth).mapNotNull { source ->
            when (source) {
                is JSArrayLiteralExpression -> SheetList(source.expressions.flatMap { element ->
                    if (element is JSSpreadExpression) {
                        sheetLists(element.expression, depth + 1).singleOrNull()?.items ?: listOf(placeholder(element))
                    } else listOf(partText(element, depth))
                })
                is JSCallExpression -> calledSheetList(source, depth) ?: SheetList(listOf(placeholder(source)))
                is JSReferenceExpression ->
                    // the name of a variable alone says nothing about the sheet
                    if (source.qualifier == null) null else SheetList(listOf(placeholder(source)))
                is JSLiteralExpression if source.isNumericLiteral -> SheetList(listOf(source.text))
                else -> stringText(source, depth)?.let { SheetList(it.split(", "), isString = true) }
            }
        }
    }

    private fun calledSheetList(call: JSCallExpression, depth: Int): SheetList? {
        val callee = call.methodExpression as? JSReferenceExpression ?: return null
        val arguments = call.arguments
        val wrapped = when (callee.referenceName) {
            "initArray", "init" -> arguments.firstOrNull() ?: return SheetList(emptyList())
            "join" if (arguments.singleOrNull() as? JSLiteralExpression)?.stringValue == ", " -> callee.qualifier
            "toString" -> callee.qualifier
            "range" -> {
                val (from, until) = arguments.map { it.text.toIntOrNull() ?: return null }
                    .takeIf { it.size == 2 } ?: return null
                return if (until - from in 0..MAX_RANGE) SheetList((from..until).map(Int::toString)) else null
            }
            else -> null
        } ?: return null
        return sheetLists(wrapped, depth + 1).singleOrNull()?.copy(isString = false)
    }

    // Values

    /** The expressions the value of [expression] can come from, following variables, parameters, and conditions. */
    private fun sources(expression: JSExpression?, depth: Int): List<JSExpression> {
        if (expression == null) return emptyList()
        if (depth > MAX_DEPTH) return listOf(expression)
        return when (expression) {
            is JSParenthesizedExpression -> sources(expression.innerExpression, depth)
            is JSConditionalExpression -> sources(expression.thenBranch, depth) + sources(expression.elseBranch, depth)
            is JSBinaryExpression if expression.operationSign in OR_OPERATORS ->
                sources(expression.lOperand, depth) + sources(expression.rOperand, depth)
            is JSReferenceExpression -> when (val target = resolve(expression)) {
                is JSParameter -> passedValues(target)
                is JSField -> emptyList()
                is JSVariable -> assignedValues(target)
                else -> emptyList()
            }.flatMap { sources(it, depth + 1) }.ifEmpty { listOf(expression) }
            else -> listOf(expression)
        }
    }

    private fun resolve(reference: JSReferenceExpression): PsiElement? {
        val name = reference.referenceName ?: return null
        val qualifier = reference.qualifier
        if (qualifier is JSReferenceExpression && qualifier.qualifier == null) {
            qualifier.referenceName?.let { library ->
                AppsScriptLibrarySymbolService.getInstance(file.project)
                    .resolveLibrarySymbolDeclaration(library, name, file.originalFile.virtualFile?.path)
            }?.let { return it }
        }
        val target = reference.resolve() ?: return null
        return AppsScriptLibraryTypeHandler.resolveDestructuredLibraryMember(target)?.second ?: target
    }

    private fun assignedValues(variable: JSVariable): List<JSExpression> {
        // the initializer in `const { title = 'x' } = options` is only a default
        if (variable.parent is JSDestructuringProperty) return emptyList()
        val values = listOfNotNull(variable.initializer)
        if (variable.isConst || variable.containingFile != file) return values
        return values + PsiTreeUtil.findChildrenOfType(file, JSAssignmentExpression::class.java).mapNotNull { assignment ->
            val target = (assignment.lOperand as? JSDefinitionExpression)?.expression as? JSReferenceExpression
            assignment.rOperand?.takeIf {
                assignment.operationSign == JSTokenTypes.EQ && target != null && isReferenceTo(target, variable) &&
                    // `sheets = sheets.filter(...)` narrows the value rather than replacing it
                    PsiTreeUtil.findChildrenOfType(it, JSReferenceExpression::class.java).none { reference ->
                        isReferenceTo(reference, variable)
                    }
            }
        }
    }

    private fun isReferenceTo(reference: JSReferenceExpression, variable: JSVariable): Boolean =
        reference.qualifier == null && reference.referenceName == variable.name && reference.resolve() == variable

    /** What the calls in the file pass for [parameter]. */
    private fun passedValues(parameter: JSParameter): List<JSExpression> {
        val function = PsiTreeUtil.getParentOfType(parameter, JSFunction::class.java) ?: return emptyList()
        val functionName = function.name ?: return emptyList()
        val index = function.parameterVariables.indexOf(parameter)
        if (index < 0 || parameter.isRest || parameter.parent is JSDestructuringProperty) return emptyList()
        return calls.mapNotNull { call ->
            if (calleeName(call) != functionName) return@mapNotNull null
            val target = (call.methodExpression as JSReferenceExpression).resolve()
            if (target != function && (target as? JSVariable)?.initializer != function) return@mapNotNull null
            val arguments = call.arguments
            if (arguments.take(index + 1).any { it is JSSpreadExpression }) return@mapNotNull null
            arguments.getOrNull(index) ?: parameter.initializer
        }
    }

    private fun stringText(expression: JSExpression, depth: Int): String? =
        when (expression) {
            is JSStringTemplateExpression -> templateText(expression, depth)
            is JSLiteralExpression -> expression.stringValue
            is JSBinaryExpression if expression.operationSign == JSTokenTypes.PLUS ->
                partText(expression.lOperand, depth) + partText(expression.rOperand, depth)
            else -> null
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

    /** The text of one part of a string: its value if there is exactly one, else `{expression}`. */
    private fun partText(expression: JSExpression?, depth: Int): String {
        if (expression == null) return ""
        if (depth > MAX_DEPTH) return placeholder(expression)
        // what callers pass varies per call, which would hide that the name is built from a parameter
        if (expression is JSReferenceExpression && expression.resolve() is JSParameter) return placeholder(expression)
        val source = sources(expression, depth + 1).singleOrNull()
        if (source is JSLiteralExpression && source.isNumericLiteral) return source.text
        return source?.let { stringText(it, depth + 1) } ?: placeholder(expression)
    }

    private fun placeholder(expression: JSExpression): String {
        val text = expression.text.replace(Regex("\\s+"), " ")
        return if (text.length > MAX_PLACEHOLDER) "{${text.take(MAX_PLACEHOLDER)}…}" else "{$text}"
    }

    companion object {
        const val ACTIVE = "(active)"
        const val NONE = "(none)"

        private const val CREATE_REQUEST = "createRequest"
        private const val MAX_DEPTH = 5
        private const val MAX_RANGE = 1000
        private const val MAX_PLACEHOLDER = 60
        private const val MAX_ITEMS = 12

        private val OR_OPERATORS = setOf(JSTokenTypes.OROR, JSTokenTypes.QUEST_QUEST)

        /** Functions that take the name of a spreadsheet first and return its id. */
        private val ID_BY_NAME_FUNCTIONS = setOf("getFileIdByName", "generateSpreadsheet")
        private val SPREADSHEET_ID = Regex("[\\w-]{40,}")
        private val NUMBERED = Regex("(\\D*)(0|[1-9]\\d{0,8})")

        /** The sheets `selectSheet` of the library selects for these values. */
        private val PRESETS = mapOf(
            "DAILY" to (1..31).map(Int::toString),
            "DAILY_HELPER" to (1..31).map { "H$it" },
            "MONTHLY" to listOf("JAN", "FEB", "MAR", "APR", "MEI", "JUN", "JUL", "AGS", "SEP", "OKT", "NOV", "DES")
        )
        private val RUNTIME_PRESETS = setOf("ALL", "ACTIVE")

        /** Targets by the named function that opens them; functions without a known target are left out. */
        fun find(file: JSFile): Map<JSFunction, List<AppsScriptRequestTarget>> = AppsScriptRequestTargets(file).find()

        /** `1, 2, 3, 5` as `1-3, 5`, cut after [MAX_ITEMS]. */
        private fun listText(items: List<String>): String {
            val parts = mutableListOf<String>()
            var start = 0
            while (start < items.size) {
                var end = start
                while (end + 1 < items.size && isNext(items[end], items[end + 1])) end++
                if (end - start >= 2) parts += "${items[start]}-${items[end]}" else parts += items.subList(start, end + 1)
                start = end + 1
            }
            val more = parts.size - MAX_ITEMS
            return parts.take(MAX_ITEMS).joinToString(", ") + if (more > 0) ", +$more more" else ""
        }

        private fun isNext(item: String, next: String): Boolean {
            val (prefix, number) = NUMBERED.matchEntire(item)?.destructured ?: return false
            return next == prefix + (number.toInt() + 1)
        }
    }
}
