package com.jundfauz.appscriptenvironment.generics

import com.intellij.lang.javascript.DialectDetector
import com.intellij.lang.javascript.documentation.JSDocumentationUtils
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSFunctionExpression
import com.intellij.lang.javascript.psi.JSFunctionType
import com.intellij.lang.javascript.psi.JSNewExpression
import com.intellij.lang.javascript.psi.JSParenthesizedExpression
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSReturnStatement
import com.intellij.lang.javascript.psi.JSSpreadExpression
import com.intellij.lang.javascript.psi.JSType
import com.intellij.lang.javascript.psi.JSTypeUtils
import com.intellij.lang.javascript.psi.ecmal4.JSClass
import com.intellij.lang.javascript.psi.impl.JSPsiImplUtils
import com.intellij.lang.javascript.psi.jsdoc.JSDocComment
import com.intellij.lang.javascript.psi.resolve.JSEvaluateContext
import com.intellij.lang.javascript.psi.resolve.JSResolveUtil
import com.intellij.lang.javascript.psi.types.JSAnyType
import com.intellij.lang.javascript.psi.types.JSCompositeTypeFactory
import com.intellij.lang.javascript.psi.types.JSGenericParameterImpl
import com.intellij.lang.javascript.psi.types.JSTypeGenericId
import com.intellij.lang.javascript.psi.types.JSUnknownType
import com.intellij.openapi.util.RecursionManager
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.jundfauz.appscriptenvironment.service.AppsScriptEnvironmentService

/**
 * Gives a concrete type to the generic parameters WebStorm leaves open in the result of a call, such as `U[]` for
 * `sheets.map(sheet => sheet.protectedRanges.find(range => range.description === 'SO'))`.
 *
 * WebStorm infers the type guard overload of `find` (`find<S extends T>(...): S | undefined`) from the type expected
 * around the call, here the `U` that `map` is still looking for. `U` then ends up as its own value and is never defined.
 * When that happens the return type is worked out again from the declared signature: a parameter returned by a callback
 * is the type that callback returns, and any other parameter is its constraint (`T`, the element type, for `find`).
 */
object AppsScriptGenericTypes {

    private val recursionGuard = RecursionManager.createGuard<PsiElement>("AppsScriptGenericTypes")

    /** Returns [type] with the generic parameters left open by the call being evaluated defined, or [type] itself. */
    fun defineOpenGenerics(type: JSType, context: JSEvaluateContext): JSType {
        // the types of functions declare generic parameters of their own, so only results of calls are of interest
        if (type is JSFunctionType) return type
        val callee = context.processedExpression ?: return type
        val call = callee.parent as? JSCallExpression ?: return type
        if (call is JSNewExpression || call.methodExpression != callee) return type
        if (!hasUnknown(type) && openGenerics(type, callee).isEmpty()) return type
        if (DialectDetector.isTypeScript(callee)) return type
        if (!AppsScriptEnvironmentService.getInstance(callee.project).isEnvironmentEnabled()) return type
        return recursionGuard.doPreventingRecursion(call, true) { evaluateReturnType(type, callee, call) } ?: type
    }

    private fun evaluateReturnType(type: JSType, callee: JSReferenceExpression, call: JSCallExpression): JSType? {
        val signature = findSignature(type, callee) ?: return null
        val returnType = signature.returnType ?: return null
        val values = openGenerics(returnType, callee).mapValues { (id, parameter) ->
            inferFromCallbacks(id, signature, call) ?: parameter.constraintType ?: return null
        }
        if (values.isEmpty()) return null
        val defined = returnType.transformTypeHierarchy { t ->
            (t as? JSGenericParameterImpl)?.let { values[it.genericId] } ?: t
        }
        return defined.takeIf { openGenerics(it, callee).isEmpty() }
    }

    /** WebStorm also writes a parameter it found no value for as `unknown`, as for `find(...)?.name` inside a callback. */
    private fun hasUnknown(type: JSType): Boolean {
        var found = false
        type.transformTypeHierarchy { t ->
            if (t is JSUnknownType) found = true
            t
        }
        return found
    }

    /** The overload of [callee] that [type] was returned by, with the type arguments of the receiver applied. */
    private fun findSignature(type: JSType, callee: JSReferenceExpression): JSFunctionType? {
        val name = callee.referenceName ?: return null
        val qualifier = callee.qualifier
        val calleeType = if (qualifier != null) {
            JSResolveUtil.getExpressionJSType(qualifier)?.asRecordType()?.findPropertySignature(name)?.jsType
        } else {
            JSResolveUtil.getExpressionJSType(callee)
        } ?: return null
        val signatures = JSTypeUtils.getFunctionType(calleeType, false, callee).toList().filterIsInstance<JSFunctionType>()
        val source = type.sourceElement
        return signatures.firstOrNull { source != null && it.returnType?.sourceElement == source } ?: signatures.singleOrNull()
    }

    /** The type returned by the callbacks of [call] whose declared return type is the generic parameter [id]. */
    private fun inferFromCallbacks(id: JSTypeGenericId, signature: JSFunctionType, call: JSCallExpression): JSType? {
        val arguments = call.arguments
        val types = mutableListOf<JSType>()
        for ((parameter, argument) in signature.parameters.zip(arguments)) {
            if (argument is JSSpreadExpression) break
            val callbackType = parameter.simpleType as? JSFunctionType ?: continue
            if ((callbackType.returnType as? JSGenericParameterImpl)?.genericId != id) continue
            val callback = unwrapParentheses(argument) as? JSFunctionExpression ?: continue
            types += returnedTypes(callback) ?: return null
        }
        if (types.isEmpty()) return null
        return JSCompositeTypeFactory.createUnionType(types.first().source, types)
    }

    /** The types of the values [function] returns, or null if one of them is unknown. */
    private fun returnedTypes(function: JSFunction): List<JSType>? {
        if (function.isAsync || function.isGenerator) return null
        val expressions = JSPsiImplUtils.tryGetArrowFunctionReturnExpression(function)?.let { listOf(it) }
            ?: PsiTreeUtil.findChildrenOfType(function, JSReturnStatement::class.java)
                .filter { PsiTreeUtil.getParentOfType(it, JSFunction::class.java) == function }
                .mapNotNull { it.expression }
        return expressions.map { expression ->
            JSResolveUtil.getExpressionJSType(expression)?.takeIf { it !is JSAnyType } ?: return null
        }
    }

    private fun unwrapParentheses(expression: JSExpression): JSExpression? {
        var current: JSExpression? = expression
        while (current is JSParenthesizedExpression) current = current.innerExpression
        return current
    }

    /** Generic parameters in [type] that mean nothing at [place], because no function or class around it declares them. */
    private fun openGenerics(type: JSType, place: PsiElement): Map<JSTypeGenericId, JSGenericParameterImpl> {
        val found = LinkedHashMap<JSTypeGenericId, JSGenericParameterImpl>()
        type.transformTypeHierarchy { t ->
            if (t is JSGenericParameterImpl) found.putIfAbsent(t.genericId, t)
            t
        }
        if (found.isNotEmpty()) found.values.removeIf { isDeclaredAround(it, place) }
        return found
    }

    /** True for `T` inside a function or class documented with `@template T`, where it is a type like any other. */
    private fun isDeclaredAround(parameter: JSGenericParameterImpl, place: PsiElement): Boolean {
        val comment = parameter.sourceElement as? JSDocComment ?: return false
        return generateSequence(place.parent) { it.parent }
            .filter { it is JSFunction || it is JSClass }
            .any { JSDocumentationUtils.findDocComment(it) == comment }
    }
}
