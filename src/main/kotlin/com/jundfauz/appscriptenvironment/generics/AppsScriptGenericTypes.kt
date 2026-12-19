package com.jundfauz.appscriptenvironment.generics

import com.intellij.lang.javascript.DialectDetector
import com.intellij.lang.javascript.documentation.JSDocumentationUtils
import com.intellij.lang.javascript.psi.JSArgumentList
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSParameter
import com.intellij.lang.javascript.psi.types.JSUnionType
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

 *
 * It also defines the `T` WebStorm leaves in the parameters of a callback given to a method of a union, such as `num` in
 * `search().forEach(num => ...)` where `search` returns `[number, number] | [number, number][]`.
 */
object AppsScriptGenericTypes {

    private val recursionGuard = RecursionManager.createGuard<PsiElement>("AppsScriptGenericTypes")

    /** Returns [type] with the generic parameters left open by the call being evaluated defined, or [type] itself. */
    fun defineOpenGenerics(type: JSType, context: JSEvaluateContext): JSType {
        // the types of functions declare generic parameters of their own, so only results of calls and parameters of
        // callbacks are of interest
        if (type is JSFunctionType) return type
        (context.source as? JSParameter)?.let { return defineCallbackParameter(type, it) ?: type }
        val callee = context.processedExpression ?: return type
        val call = callee.parent as? JSCallExpression ?: return type
        if (call is JSNewExpression || call.methodExpression != callee) return type
        if (!hasUnknown(type) && openGenerics(type, callee).isEmpty()) return type
        if (DialectDetector.isTypeScript(callee)) return type
        if (!AppsScriptEnvironmentService.getInstance(callee.project).isEnvironmentEnabled()) return type
        return recursionGuard.doPreventingRecursion(call, true) { evaluateReturnType(type, callee, call) } ?: type
    }

    /**
     * The type of a parameter of a callback, such as `num` in `pairs.forEach(num => ...)`, when WebStorm leaves it as
     * the open `T` of the method. That happens when the receiver is a union such as `[number, number] | [number, number][]`:
     * WebStorm does not apply the type arguments of each member, so the type is worked out again for each member of the
     * union from its own signature of the method, and the results are joined.
     */
    private fun defineCallbackParameter(type: JSType, parameter: JSParameter): JSType? {
        if (openGenerics(type, parameter).isEmpty()) return null
        val function = parameter.parent?.parent as? JSFunctionExpression ?: return null
        val parameterIndex = function.parameterVariables.indexOf(parameter).takeIf { it >= 0 } ?: return null
        if (parameter.isRest) return null
        var argument: PsiElement = function
        while (argument.parent is JSParenthesizedExpression) argument = argument.parent
        val call = (argument.parent as? JSArgumentList)?.parent as? JSCallExpression ?: return null
        if (call is JSNewExpression) return null
        val argumentIndex = call.arguments.indexOf(argument).takeIf { it >= 0 } ?: return null
        if (call.arguments.take(argumentIndex).any { it is JSSpreadExpression }) return null
        val callee = call.methodExpression as? JSReferenceExpression ?: return null
        val name = callee.referenceName ?: return null
        val qualifier = callee.qualifier ?: return null
        if (DialectDetector.isTypeScript(callee)) return null
        if (!AppsScriptEnvironmentService.getInstance(callee.project).isEnvironmentEnabled()) return null
        return recursionGuard.doPreventingRecursion(parameter, true) {
            val receiver = JSResolveUtil.getExpressionJSType(qualifier) ?: return@doPreventingRecursion null
            val members = (receiver as? JSUnionType)?.types ?: listOf(receiver)
            val types = members.map { member ->
                callbackParameterType(member, name, argumentIndex, parameterIndex, callee)
                    ?.takeIf { openGenerics(it, parameter).isEmpty() }
                    ?: return@doPreventingRecursion null
            }.distinctBy { it.getTypeText(JSType.TypeTextFormat.CODE) }
            if (types.size == 1) types.single() else JSCompositeTypeFactory.createUnionType(types.first().source, types)
        }
    }

    /** The type of parameter [parameterIndex] of the callback given as argument [argumentIndex] to [name] of [receiver]. */
    private fun callbackParameterType(
        receiver: JSType,
        name: String,
        argumentIndex: Int,
        parameterIndex: Int,
        place: PsiElement,
    ): JSType? {
        val methodType = receiver.asRecordType().findPropertySignature(name)?.jsType ?: return null
        val types = JSTypeUtils.getFunctionType(methodType, false, place).toList().filterIsInstance<JSFunctionType>()
            .mapNotNull { signature ->
                val callback = signature.parameters.getOrNull(argumentIndex)?.simpleType as? JSFunctionType
                callback?.parameters?.getOrNull(parameterIndex)?.simpleType
            }
            .distinctBy { it.getTypeText(JSType.TypeTextFormat.CODE) }
        return types.singleOrNull()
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
