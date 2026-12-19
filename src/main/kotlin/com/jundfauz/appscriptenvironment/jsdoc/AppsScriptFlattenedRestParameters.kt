package com.jundfauz.appscriptenvironment.jsdoc

import com.intellij.lang.javascript.DialectDetector
import com.intellij.lang.javascript.psi.JSArgumentList
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSFunctionExpression
import com.intellij.lang.javascript.psi.JSParameter
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSReturnStatement
import com.intellij.lang.javascript.psi.JSType
import com.intellij.lang.javascript.psi.JSTypeUtils
import com.intellij.lang.javascript.psi.ecmal4.JSClass
import com.intellij.lang.javascript.psi.resolve.JSResolveUtil
import com.intellij.lang.javascript.psi.types.JSAnyType
import com.intellij.lang.javascript.psi.types.JSArrayTypeImpl
import com.intellij.lang.javascript.psi.types.JSCompositeTypeFactory
import com.intellij.lang.javascript.psi.types.JSGenericTypeImpl
import com.intellij.lang.javascript.psi.types.JSTypeImpl
import com.intellij.lang.javascript.psi.types.JSUnionType
import com.intellij.psi.PsiElement
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.PsiTreeUtil

/**
 * Rest parameters that their function flattens, such as
 * ```
 * /** @param {Request} array */
 * addRequests(...array) {
 *   array = array.lazyFlat()
 * ```
 * Such a function takes arrays of `Request` as well as single ones, while WebStorm reads the JSDoc type as the type of
 * each argument: it rejects `addRequests(items.map(...))` and does not know what the callback should return.
 */
object AppsScriptFlattenedRestParameters {

    private val FLATTEN_NAMES = setOf("flat", "lazyFlat")
    private const val MAX_ARRAY_DEPTH = 5

    /** The JSDoc type of the items [argument] may hold, if it is passed to a flattened rest parameter. */
    fun findItemType(argument: PsiElement): JSType? {
        if (argument !is JSExpression || argument.parent !is JSArgumentList) return null
        if (!AppsScriptJSDocStringEnums.isEnabled(argument)) return null
        val parameter = AppsScriptJSDocStringEnums.findParameter(argument) ?: return null
        if (!parameter.isRest || DialectDetector.isTypeScript(parameter)) return null
        val type = parameter.jsType ?: return null
        return type.takeIf { isFlattened(parameter) }
    }

    /**
     * The type of the items [returned] may be, if it is what the callback of `items.map(...)` returns and the result is
     * passed to a flattened rest parameter. WebStorm infers this for arrays, but not for subclasses such as `MLArray`.
     */
    fun findMappedItemType(returned: PsiElement): JSType? {
        if (returned !is JSExpression) return null
        val parent = returned.parent
        val callback = when {
            parent is JSReturnStatement -> PsiTreeUtil.getParentOfType(parent, JSFunction::class.java)
            parent is JSFunctionExpression && returned !is JSFunction -> parent
            else -> null
        } as? JSFunctionExpression ?: return null
        if (callback.isAsync || callback.isGenerator) return null
        val arguments = callback.parent as? JSArgumentList ?: return null
        if (arguments.arguments.firstOrNull() != callback) return null
        val call = arguments.parent as? JSCallExpression ?: return null
        if ((call.methodExpression as? JSReferenceExpression)?.referenceName != "map") return null
        return findItemType(call)?.takeUnless { JSTypeUtils.hasForeignGenericParameter(it) }
    }

    /** `T | T[]`, what one argument of a flattened rest parameter of type [itemType] may be. */
    fun argumentType(itemType: JSType): JSType =
        JSCompositeTypeFactory.createUnionType(itemType.source, itemType, JSArrayTypeImpl(itemType, itemType.source))

    /**
     * The type of [argument] if [AppsScriptFlattenedRestInspection] checks it in place of WebStorm. Single values for a
     * generic [itemType] are left to WebStorm, which knows the type arguments.
     */
    fun checkedArgumentType(argument: JSExpression, itemType: JSType): JSType? =
        JSResolveUtil.getExpressionJSType(argument)?.substitute()?.takeIf { type ->
            !JSTypeUtils.hasForeignGenericParameter(itemType) || members(type).any { arrayItemType(it) != null }
        }

    /** True if [actual], or everything in it after flattening, fits [itemType]. */
    fun fits(actual: JSType, itemType: JSType, depth: Int = 0): Boolean {
        // the type arguments are only known to WebStorm's own inference
        if (JSTypeUtils.hasForeignGenericParameter(itemType)) return true
        // a library that is not loaded, such as @types/google-apps-script, must not turn every call into an error
        if (members(itemType).any(AppsScriptUnknownKeys::isUnresolved)) return true
        if (itemType.isDirectlyAssignableType(actual, null)) return true
        if (depth >= MAX_ARRAY_DEPTH) return false
        val members = members(actual.substitute())
        if (members.size > 1) return members.all { fits(it, itemType, depth + 1) }
        val item = arrayItemType(members.single()) ?: return false
        return fits(item, itemType, depth + 1)
    }

    private fun members(type: JSType): List<JSType> = (type as? JSUnionType)?.types ?: listOf(type)

    private fun arrayItemType(type: JSType): JSType? =
        when {
            JSTypeUtils.isArrayLikeType(type) -> JSTypeUtils.getIndexableComponentType(type)
            // `MLArray<T>` of `class MLArray extends Array`: WebStorm does not relate T to the items of Array
            isArraySubclass(type) ->
                (type as? JSGenericTypeImpl)?.arguments?.firstOrNull() ?: JSAnyType.get(type.source)
            else -> null
        }

    private fun isArraySubclass(type: JSType): Boolean {
        val classType = (type as? JSGenericTypeImpl)?.type ?: type
        if (classType !is JSTypeImpl) return false
        var classes = classType.resolveType().declarations.filterIsInstance<JSClass>()
        repeat(MAX_ARRAY_DEPTH) {
            classes = classes.flatMap { it.superClasses.asList() }
            if (classes.any { it.name == "Array" }) return true
        }
        return false
    }

    private fun isFlattened(parameter: JSParameter): Boolean =
        CachedValuesManager.getCachedValue(parameter) {
            CachedValueProvider.Result.create(computeFlattened(parameter), PsiModificationTracker.MODIFICATION_COUNT)
        }

    private fun computeFlattened(parameter: JSParameter): Boolean {
        val name = parameter.name ?: return false
        val function = PsiTreeUtil.getParentOfType(parameter, JSFunction::class.java) ?: return false
        return PsiTreeUtil.findChildrenOfType(function, JSCallExpression::class.java).any { call ->
            val callee = call.methodExpression as? JSReferenceExpression ?: return@any false
            if (callee.referenceName !in FLATTEN_NAMES) return@any false
            // `array.flat()` or `flat(array)`
            val flattened = (callee.qualifier ?: call.arguments.firstOrNull()) as? JSReferenceExpression
            flattened != null && flattened.qualifier == null && flattened.referenceName == name &&
                !isShadowed(name, call, function)
        }
    }

    /** True if a function between [call] and [function] has its own parameter called [name]. */
    private fun isShadowed(name: String, call: PsiElement, function: JSFunction): Boolean =
        generateSequence(PsiTreeUtil.getParentOfType(call, JSFunction::class.java)) {
            PsiTreeUtil.getParentOfType(it, JSFunction::class.java)
        }.takeWhile { it != function }.any { inner -> inner.parameterVariables.any { it.name == name } }
}
