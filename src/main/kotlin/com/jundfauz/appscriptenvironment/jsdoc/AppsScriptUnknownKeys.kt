package com.jundfauz.appscriptenvironment.jsdoc

import com.intellij.lang.javascript.psi.JSArrayLiteralExpression
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSConditionalExpression
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSFunctionExpression
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSParenthesizedExpression
import com.intellij.lang.javascript.psi.JSProperty
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSReturnStatement
import com.intellij.lang.javascript.psi.JSType
import com.intellij.lang.javascript.psi.JSTypeUtils
import com.intellij.lang.javascript.psi.types.JSAnyType
import com.intellij.lang.javascript.psi.types.JSTypeImpl
import com.intellij.lang.javascript.psi.types.JSUnionType
import com.intellij.psi.util.PsiTreeUtil

/**
 * Finds keys of object literals that their type does not have. WebStorm's assignability check accepts
 * `{ addSheet: {}, unknown: 1 }` as long as one key is known.
 */
object AppsScriptUnknownKeys {

    /** Types of any object, whose own members say nothing about the allowed keys. */
    private val UNTYPED_OBJECTS = setOf("Object", "object")
    private val MAP_NAMES = setOf("map", "flatMap")

    /** The unknown keys, at any depth, of the object literals [expression] puts where [type] or arrays of it belong. */
    fun find(expression: JSExpression, type: JSType): List<JSProperty> =
        objectLiterals(expression).flatMap { findInLiteral(it, type) }

    /** True if [type] is a name without a declaration, for example because its library is not loaded. */
    fun isUnresolved(type: JSType): Boolean = type is JSTypeImpl && type.resolveType().declarations.isEmpty()

    private fun findInLiteral(literal: JSObjectLiteralExpression, type: JSType): List<JSProperty> {
        val types = objectTypes(type)
        if (types.any { isUnresolved(it) || it is JSAnyType || it.typeText in UNTYPED_OBJECTS }) return emptyList()
        val records = types.map { it.asRecordType() }
        // nothing is known about the keys of an unresolved or empty type, and an indexer allows any
        if (records.isEmpty() || records.any { !it.hasProperties() || it.hasIndexers() }) return emptyList()
        return literal.properties.flatMap { property ->
            val name = property.name
            if (name == null || property.computedPropertyName != null) return@flatMap emptyList()
            val signatures = records.mapNotNull { it.findPropertySignature(name) }
            if (signatures.isEmpty()) return@flatMap listOf(property)
            val value = property.value ?: return@flatMap emptyList()
            // with several candidates the right one depends on the other keys
            val valueType = signatures.singleOrNull()?.jsType ?: return@flatMap emptyList()
            find(value, valueType)
        }
    }

    /** The members of [type] an object literal may be, with arrays replaced by their items. */
    fun objectTypes(type: JSType): List<JSType> {
        val substituted = type.substitute()
        val members = (substituted as? JSUnionType)?.types ?: listOf(substituted)
        return members.filterNot(JSTypeUtils::isNullOrUndefinedType).flatMap { member ->
            if (JSTypeUtils.isArrayLikeType(member)) {
                JSTypeUtils.getIndexableComponentType(member)?.let(::objectTypes) ?: listOf(member)
            } else {
                listOf(member)
            }
        }
    }

    private fun objectLiterals(expression: JSExpression?): List<JSObjectLiteralExpression> = when (expression) {
        is JSObjectLiteralExpression -> listOf(expression)
        is JSParenthesizedExpression -> objectLiterals(expression.innerExpression)
        is JSConditionalExpression -> objectLiterals(expression.thenBranch) + objectLiterals(expression.elseBranch)
        is JSArrayLiteralExpression -> expression.expressions.flatMap(::objectLiterals)
        is JSCallExpression -> {
            val callback = expression.arguments.firstOrNull() as? JSFunctionExpression
            val isMap = (expression.methodExpression as? JSReferenceExpression)?.referenceName in MAP_NAMES
            if (isMap && callback != null && !callback.isAsync && !callback.isGenerator) {
                returnedExpressions(callback).flatMap(::objectLiterals)
            } else {
                emptyList()
            }
        }
        else -> emptyList()
    }

    private fun returnedExpressions(function: JSFunctionExpression): List<JSExpression> {
        // `prot => ({ ... })`
        (function.lastChild as? JSExpression)?.let { return listOf(it) }
        return PsiTreeUtil.findChildrenOfType(function, JSReturnStatement::class.java)
            .filter { PsiTreeUtil.getParentOfType(it, JSFunction::class.java) == function }
            .mapNotNull { it.expression }
    }
}
