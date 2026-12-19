package com.jundfauz.appscriptenvironment.jsdoc

import com.intellij.lang.javascript.DialectDetector
import com.intellij.lang.javascript.dialects.JSDialectSpecificHandlersFactory
import com.intellij.lang.javascript.psi.JSArgumentList
import com.intellij.lang.javascript.psi.JSAssignmentExpression
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSConditionalExpression
import com.intellij.lang.javascript.psi.JSDefinitionExpression
import com.intellij.lang.javascript.psi.JSExpectedTypeKind
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSLiteralExpression
import com.intellij.lang.javascript.psi.JSNewExpression
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSParameter
import com.intellij.lang.javascript.psi.JSParenthesizedExpression
import com.intellij.lang.javascript.psi.JSProperty
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSReturnStatement
import com.intellij.lang.javascript.psi.JSSpreadExpression
import com.intellij.lang.javascript.psi.JSType
import com.intellij.lang.javascript.psi.JSVariable
import com.intellij.lang.javascript.psi.ecma6.JSStringTemplateExpression
import com.intellij.lang.javascript.psi.ecmal4.JSClass
import com.intellij.lang.javascript.psi.jsdoc.JSDocComment
import com.intellij.lang.javascript.psi.stubs.JSImplicitElement
import com.intellij.lang.javascript.psi.types.JSCompositeTypeFactory
import com.intellij.lang.javascript.psi.types.JSContextualUnionType
import com.intellij.lang.javascript.psi.types.JSStringLiteralTypeImpl
import com.intellij.lang.javascript.psi.types.JSTypeImpl
import com.intellij.lang.javascript.psi.types.JSTypeSourceFactory
import com.intellij.lang.javascript.psi.types.JSUnionType
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.jundfauz.appscriptenvironment.completion.AppsScriptLibraryTypeHandler
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService

/**
 * Treats bare names that resolve to nothing inside a JSDoc union, such as
 * `{MergeAll|MergeVertically|MergeHorizontally}`, as the string literals `'MergeAll' | 'MergeVertically' | ...`.
 *
 * Apps Script code documents string enums this way, while WebStorm reads each name as an unknown type: it warns about
 * every name and rejects every string passed for it, unless `string` is added to the union, which accepts any string.
 *
 * A name that is a string constant, such as `MergeAll` after `const MergeAll = 'MERGE_ALL'`, stands for the value of the
 * constant instead, also outside a union.
 *
 * Values read from such a type get the literal union through [enumify] while WebStorm evaluates expression types.
 * Declared types (parameters, `@type`, `@return`) are read without that hook, so the places that assign to them are
 * checked by [AppsScriptJSDocStringEnumInspection] in place of WebStorm's own check.
 */
object AppsScriptJSDocStringEnums {

    private val IDENTIFIER = Regex("[A-Za-z_$][\\w$]*")
    private val TYPE_PARAMETER = Regex("[A-Z]\\d?")
    private const val MAX_TYPEDEF_DEPTH = 5
    private const val MAX_CONSTANT_DEPTH = 5

    /**
     * What a value is assigned to, and the literal union it must fit. [fromJSDoc] marks types known to come from JSDoc
     * although WebStorm does not keep that in the type.
     */
    class Target(val kind: TargetKind, val declaredType: JSType, val fromJSDoc: Boolean = false)

    enum class TargetKind(val valueLabel: String, val targetLabel: String) {
        ARGUMENT("Argument type", "parameter type"),
        INITIALIZER("Initializer type", "variable type"),
        ASSIGNMENT("Assigned expression type", "type"),
        RETURN("Returned expression type", "type"),
        PROPERTY("Property type", "type"),
    }

    fun isEnabled(element: PsiElement): Boolean {
        val file = element.containingFile ?: return false
        if (DialectDetector.isTypeScript(file)) return false
        return AppsScriptEnvironmentService.getInstance(element.project).isEnvironmentEnabled()
    }

    /** Returns [type] with its enum-like unions turned into string literal unions, or [type] itself if it has none. */
    fun enumify(type: JSType): JSType = enumify(type, 0)

    /** [depth] > 0 inside a typedef value, whose types come from JSDoc but are not marked as such. */
    private fun enumify(type: JSType, depth: Int): JSType {
        if (depth > MAX_TYPEDEF_DEPTH) return type
        val fromTypedef = depth > 0
        return type.transformTypeHierarchy { t ->
            when (t) {
                is JSUnionType -> enumifyUnion(t, fromTypedef)
                is JSTypeImpl -> constantLiteral(t, fromTypedef, allowTypes = false) ?: expandTypedef(t, depth, fromTypedef) ?: t
                else -> t
            }
        }
    }

    /** True if [type] is a bare name that resolves to no type or value. */
    private fun isEnumMemberName(type: JSType, fromTypedef: Boolean): Boolean {
        if (type !is JSTypeImpl || !fromTypedef && !isFromJSDoc(type)) return false
        if (!IDENTIFIER.matches(type.typeText) || isTypeParameterName(type.typeText)) return false
        return type.resolveType().declarations.isEmpty()
    }

    /** Names such as `T` are type parameters, which do not resolve if their `@template` is missing or out of scope. */
    fun isTypeParameterName(name: String): Boolean = TYPE_PARAMETER.matches(name)

    /** Cheap filter run before resolving names: the type hook sees every type WebStorm evaluates. */
    private fun isFromJSDoc(type: JSType): Boolean = type.sourceElement is JSDocComment

    private fun enumifyUnion(union: JSUnionType, fromTypedef: Boolean): JSType {
        val members = union.types
        val literals = members.map { member ->
            if (isEnumMemberName(member, fromTypedef)) JSStringLiteralTypeImpl((member as JSTypeImpl).typeText, false, member.source)
            else constantLiteral(member, fromTypedef, allowTypes = false)
        }
        // the members may already be converted when the union is visited
        if (literals.all { it == null } && members.none { it is JSStringLiteralTypeImpl }) return union
        val converted = members.mapIndexed { index, member ->
            // next to other enum members, `Text` is the constant rather than the DOM type of the same name
            literals[index] ?: constantLiteral(member, fromTypedef, allowTypes = true) ?: member
        }
        if (converted.indices.all { converted[it] === members[it] }) return union
        return JSCompositeTypeFactory.createUnionType(union.source, converted)
    }

    /**
     * The value of a name that is a string constant, such as `MergeAll` after `const MergeAll = 'MERGE_ALL'`. A name
     * that is a type as well counts only with [allowTypes].
     */
    private fun constantLiteral(type: JSType, fromTypedef: Boolean, allowTypes: Boolean): JSType? {
        if (type !is JSTypeImpl || !fromTypedef && !isFromJSDoc(type) || !IDENTIFIER.matches(type.typeText)) return null
        val declarations = type.resolveType().declarations
        if (declarations.isEmpty() || !allowTypes && declarations.any { it !is JSVariable }) return null
        val value = declarations.firstNotNullOfOrNull { (it as? JSVariable)?.let(::stringValue) } ?: return null
        return JSStringLiteralTypeImpl(value, false, type.source)
    }

    /** The index does not hold the text of string initializers, so this parses the file of the constant if needed. */
    private fun stringValue(variable: JSVariable, depth: Int = 0): String? {
        // `const { MergeAll } = LIBRARY`
        val declaration = AppsScriptLibraryTypeHandler.resolveDestructuredLibraryMember(variable)?.second as? JSVariable
        return stringValue((declaration ?: variable).initializer, depth)
    }

    private fun stringValue(expression: JSExpression?, depth: Int): String? = when {
        depth > MAX_CONSTANT_DEPTH -> null
        expression is JSStringTemplateExpression -> templateValue(expression, depth)
        expression is JSLiteralExpression -> expression.takeIf { it.isQuotedLiteral }?.stringValue
        // a DOM type of the same name, such as `Range`, makes the reference ambiguous
        expression is JSReferenceExpression -> expression.multiResolve(false).firstNotNullOfOrNull { result ->
            (result.element as? JSVariable)?.let { stringValue(it, depth + 1) }
        }
        else -> null
    }

    /** The value of a template made of string constants, such as `${Range}&${Sheet}`. */
    private fun templateValue(template: JSStringTemplateExpression, depth: Int): String? {
        val texts = template.stringRangesWithEmpty.map { it.substring(template.text) }
        val values = template.arguments.map { stringValue(it, depth + 1) ?: return null }
        if (texts.size != values.size + 1 || texts.any { '\\' in it }) return null
        return texts.zip(values + "").joinToString("") { (text, value) -> text + value }
    }

    /** The literal type of a constant whose value is a template, which WebStorm only knows as `string`. */
    fun templateConstantType(variable: JSVariable): JSType? {
        val template = variable.initializer as? JSStringTemplateExpression ?: return null
        // local variables may be reassigned
        if (!variable.isConst && PsiTreeUtil.getParentOfType(variable, JSFunction::class.java) != null) return null
        if (!isEnabled(variable)) return null
        val value = stringValue(template, 0) ?: return null
        return JSStringLiteralTypeImpl(value, false, JSTypeSourceFactory.createTypeSource(variable, false))
    }

    /** Expands `@typedef {A|B} Name`, so that values of type `Name` get the literal union too. */
    private fun expandTypedef(type: JSTypeImpl, depth: Int, fromTypedef: Boolean): JSType? {
        if (!fromTypedef && !isFromJSDoc(type) || !IDENTIFIER.matches(type.typeText)) return null
        val declarations = type.resolveType().declarations
        if (declarations.isEmpty() || declarations.any { it !is JSImplicitElement }) return null
        val value = type.jsTypedef ?: return null
        val enumified = enumify(value, depth + 1)
        return enumified.takeIf { it !== value }
    }

    /** [type] as text, with string literals in single quotes as JavaScript writes them: `'MergeAll' | 'MergeVertically'`. */
    fun presentableText(type: JSType): String {
        val members = (type as? JSUnionType)?.types ?: return memberText(type)
        return members.joinToString(" | ", transform = ::memberText)
    }

    private fun memberText(type: JSType): String =
        (type as? JSStringLiteralTypeImpl)?.literal?.let { "'$it'" }
            ?: type.getTypeText(JSType.TypeTextFormat.PRESENTABLE).replace('"', '\'')

    /** The string values allowed by an enumified type: the literal members of its union. */
    fun literalValues(type: JSType): List<String> {
        val members = (type as? JSUnionType)?.types ?: listOf(type)
        return members.mapNotNull { (it as? JSStringLiteralTypeImpl)?.literal }
    }

    /**
     * The declared type [expression] is assigned to, already enumified, if that type has an enum-like union. Null for
     * any other position or type, where WebStorm's own checks stay in charge.
     */
    fun findTarget(expression: JSExpression): Pair<Target, JSType>? {
        val target = findDeclaredTarget(expression) ?: return null
        val enumified = enumify(target.declaredType, if (target.fromJSDoc) 1 else 0)
        if (enumified === target.declaredType) return null
        return target to enumified
    }

    private fun findDeclaredTarget(expression: JSExpression): Target? {
        var value: PsiElement = expression
        while (true) {
            val parent = value.parent
            // each branch of `a ? b : c` is checked on its own, like TypeScript does
            if (parent is JSParenthesizedExpression || parent is JSConditionalExpression && parent.condition != value) {
                value = parent
            } else {
                break
            }
        }
        return when (val parent = value.parent) {
            is JSArgumentList -> argumentTarget(value)
            is JSVariable ->
                if (parent.initializer == value) parent.jsType?.let { Target(TargetKind.INITIALIZER, it) } else null
            is JSProperty ->
                if (parent.value == value) propertyTarget(parent, value) else null
            is JSAssignmentExpression -> {
                if (parent.rOperand != value) return null
                val definition = parent.lOperand as? JSDefinitionExpression ?: return null
                val reference = definition.expression as? JSReferenceExpression ?: return null
                val type = when (val resolved = reference.resolve()) {
                    is JSVariable -> resolved.jsType
                    is JSProperty -> resolved.jsType
                    else -> null
                }
                type?.let { Target(TargetKind.ASSIGNMENT, it) }
            }
            is JSReturnStatement -> {
                val function = PsiTreeUtil.getParentOfType(parent, JSFunction::class.java) ?: return null
                if (function.isAsync || function.isGenerator) return null
                function.returnType?.let { Target(TargetKind.RETURN, it) }
            }
            else -> null
        }
    }

    /** From the `@type` of the property, or else from what the object is passed for, such as `{logic?: And|Or}`. */
    private fun propertyTarget(property: JSProperty, value: PsiElement): Target? {
        property.jsType?.takeIf { enumify(it) !== it }?.let { return Target(TargetKind.INITIALIZER, it) }
        val expected = (value as? JSExpression)
            ?.let { JSDialectSpecificHandlersFactory.findExpectedType(it, JSExpectedTypeKind.EXPECTED) }
            ?: return null
        // the expected type of an optional key is a special union that is not a JSUnionType
        val union = (expected as? JSContextualUnionType)?.let { JSCompositeTypeFactory.createUnionType(it.source, it.types) }
        // named types in JavaScript files are only written in JSDoc
        val file = expected.sourceElement?.containingFile
        return Target(TargetKind.PROPERTY, union ?: expected, fromJSDoc = file != null && !DialectDetector.isTypeScript(file))
    }

    /**
     * The type expected for the value of a key that has no enum, such as `sourceSheet` in
     * `copyPaste('A4', {pasteType: PasteFormula, sourceSheet: 'JAN'})`, when an object around it is assigned to a
     * type with an enum. WebStorm's check of that object is turned off by [AppsScriptJSDocStringEnumSuppressor], so
     * such keys are checked by [AppsScriptJSDocStringEnumInspection] too. Null anywhere else.
     */
    fun findPlainPropertyType(value: JSExpression): JSType? {
        val property = value.parent as? JSProperty ?: return null
        if (property.value != value || !isSimpleValue(value) || findTarget(value) != null) return null
        if (!isInsideEnumTarget(property)) return null
        val expected = JSDialectSpecificHandlersFactory.findExpectedType(value, JSExpectedTypeKind.EXPECTED) ?: return null
        return (expected as? JSContextualUnionType)?.let { JSCompositeTypeFactory.createUnionType(it.source, it.types) }
            ?: expected
    }

    /**
     * Values whose type does not depend on where they are written. Arrays, objects, and functions are left out: their
     * type is inferred from the expected type, such as a tuple, which the type of the value alone does not show.
     */
    private fun isSimpleValue(value: JSExpression): Boolean = when (value) {
        is JSLiteralExpression, is JSStringTemplateExpression, is JSReferenceExpression, is JSNewExpression -> true
        else -> false
    }

    private fun isInsideEnumTarget(property: JSProperty): Boolean {
        var current = property
        while (true) {
            val literal = current.parent as? JSObjectLiteralExpression ?: return false
            if (findTarget(literal) != null) return true
            current = literal.parent as? JSProperty ?: return false
        }
    }

    private fun argumentTarget(argument: PsiElement): Target? {
        val parameter = findParameter(argument) ?: return null
        if (parameter.isRest) return null
        return parameter.jsType?.let { Target(TargetKind.ARGUMENT, it) }
    }

    /** The parameter [argument] of a call is passed for; a rest parameter for every argument from its position on. */
    fun findParameter(argument: PsiElement): JSParameter? {
        val arguments = argument.parent as? JSArgumentList ?: return null
        if (argument is JSSpreadExpression) return null
        val allArguments = arguments.arguments
        val index = allArguments.indexOf(argument)
        if (index < 0 || allArguments.take(index).any { it is JSSpreadExpression }) return null

        val call = arguments.parent as? JSCallExpression ?: return null
        val callee = call.methodExpression as? JSReferenceExpression ?: return null
        val function = when (val resolved = callee.resolve()) {
            is JSFunction -> resolved
            is JSClass -> if (call is JSNewExpression) resolved.constructor else null
            // `const { merge } = LIBRARY`
            is JSVariable -> AppsScriptLibraryTypeHandler.resolveDestructuredLibraryMember(resolved)?.second as? JSFunction
            else -> null
        } ?: return null

        val parameters = function.parameterVariables
        return parameters.getOrNull(index) ?: parameters.lastOrNull()?.takeIf { it.isRest }
    }
}
