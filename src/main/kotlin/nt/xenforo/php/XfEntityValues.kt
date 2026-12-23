package nt.xenforo.php

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.PrioritizedLookupElement
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.icons.AllIcons
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.patterns.PlatformPatterns
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.ProcessingContext
import com.jetbrains.php.lang.lexer.PhpTokenTypes
import com.jetbrains.php.lang.psi.elements.ArrayAccessExpression
import com.jetbrains.php.lang.psi.elements.ArrayCreationExpression
import com.jetbrains.php.lang.psi.elements.ArrayHashElement
import com.jetbrains.php.lang.psi.elements.AssignmentExpression
import com.jetbrains.php.lang.psi.elements.BinaryExpression
import com.jetbrains.php.lang.psi.elements.ClassConstantReference
import com.jetbrains.php.lang.psi.elements.Field
import com.jetbrains.php.lang.psi.elements.FieldReference
import com.jetbrains.php.lang.psi.elements.Function
import com.jetbrains.php.lang.psi.elements.FunctionReference
import com.jetbrains.php.lang.psi.elements.MethodReference
import com.jetbrains.php.lang.psi.elements.ParameterList
import com.jetbrains.php.lang.psi.elements.ParenthesizedExpression
import com.jetbrains.php.lang.psi.elements.PhpCase
import com.jetbrains.php.lang.psi.elements.PhpMatchArm
import com.jetbrains.php.lang.psi.elements.PhpMatchExpression
import com.jetbrains.php.lang.psi.elements.PhpPsiElement
import com.jetbrains.php.lang.psi.elements.PhpSwitch
import com.jetbrains.php.lang.psi.elements.SelfAssignmentExpression
import com.jetbrains.php.lang.psi.elements.StringLiteralExpression
import com.jetbrains.php.lang.psi.elements.TernaryExpression
import com.jetbrains.php.lang.psi.elements.Variable

private const val COLUMNS = "columns"
private const val ALLOWED_VALUES = "allowedValues"
private const val DEFAULT = "default"
private const val IN_ARRAY = "in_array"
private const val FIND_ONE = "findone"
private const val OWNER_LIMIT = 10
private const val VALUE_PRIORITY = 100.0
private val COMPARISONS = setOf(
    PhpTokenTypes.opEQUAL, PhpTokenTypes.opNOT_EQUAL, PhpTokenTypes.opIDENTICAL, PhpTokenTypes.opNOT_IDENTICAL,
)
private val COLUMN_GETTERS = setOf("get", "getvalue", "getexistingvalue", "getpreviousvalue")
private val COLUMN_VALUE_METHODS = setOf("set", "settrusted", "setassaved", "isstatechanged", "fastupdate")
private val COLUMN_ARRAY_METHODS = setOf("bulkset", "fastupdate")
private val CONDITION_METHODS = setOf("where", "whereor")

object XfAllowedValues {
    fun of(element: PsiElement?): List<String> = when (element) {
        is ArrayCreationExpression -> elements(element).mapNotNull(::text).distinct()
        is Variable -> {
            val function = PsiTreeUtil.getParentOfType(element, Function::class.java)
            PsiTreeUtil.findChildrenOfType(function, AssignmentExpression::class.java)
                .filter { (it.variable as? Variable)?.name == element.name }
                .flatMap { assigned(it.value) }
                .distinct()
        }
        else -> emptyList()
    }

    fun assigned(element: PsiElement?): List<String> {
        text(element)?.let { return listOf(it) }
        val arrays = if (element is ArrayCreationExpression) listOf(element) else PsiTreeUtil.findChildrenOfType(element, ArrayCreationExpression::class.java)
        return arrays.flatMap { elements(it) }.mapNotNull(::text).distinct()
    }

    fun changedColumn(target: ArrayAccessExpression): String? {
        val values = if (target.index?.value == null) target.value as? ArrayAccessExpression ?: return null else target
        if (key(values) != ALLOWED_VALUES) return null
        val column = values.value as? ArrayAccessExpression ?: return null
        return if ((column.value as? FieldReference)?.name == COLUMNS) key(column) else null
    }

    fun elements(array: ArrayCreationExpression): List<PsiElement> =
        PsiTreeUtil.getChildrenOfTypeAsList(array, PhpPsiElement::class.java)
            .filter { it !is ArrayHashElement }
            .map { it as? StringLiteralExpression ?: it.firstPsiChild ?: it }

    private fun key(access: ArrayAccessExpression): String? = (access.index?.value as? StringLiteralExpression)?.contents

    private fun text(element: PsiElement?): String? = when (element) {
        is StringLiteralExpression -> element.contents
        is ClassConstantReference -> ((element.resolve() as? Field)?.defaultValue as? StringLiteralExpression)?.contents
        else -> null
    }
}

object XfEntityValues {
    fun of(literal: StringLiteralExpression): XfEntityField? {
        if (DumbService.isDumb(literal.project)) return null
        if (!literal.isSingleQuote && literal.text.contains('$')) return null
        return column(literal)?.takeIf { it.values.isNotEmpty() }
    }

    fun lookups(field: XfEntityField): List<LookupElement> = field.values.filter { it.isNotEmpty() }.map { value ->
        PrioritizedLookupElement.withPriority(
            LookupElementBuilder.create(value).withIcon(AllIcons.Nodes.Enum).withTypeText(field.name, true),
            VALUE_PRIORITY,
        )
    }

    private fun column(literal: StringLiteralExpression): XfEntityField? {
        val value = outermostValue(literal)
        return when (val parent = value.parent) {
            is SelfAssignmentExpression -> null
            is AssignmentExpression -> if (parent.value == value) columnOf(parent.variable) else null
            is BinaryExpression -> when {
                parent.operationType !in COMPARISONS -> null
                parent.leftOperand == value -> columnOf(parent.rightOperand)
                else -> columnOf(parent.leftOperand)
            }
            is PhpCase -> if (parent.condition == value) columnOf(PsiTreeUtil.getParentOfType(parent, PhpSwitch::class.java)?.argument) else null
            is PhpMatchArm -> if (value in parent.conditions) columnOf((parent.parent as? PhpMatchExpression)?.argument) else null
            else -> defaultValue(value) ?: argument(value)
        }
    }

    private fun outermostValue(literal: PsiElement): PsiElement {
        var value = literal
        while (true) {
            val parent = value.parent
            val wraps = when (parent) {
                is ParenthesizedExpression -> true
                is TernaryExpression -> parent.trueVariant == value || parent.falseVariant == value
                is BinaryExpression -> parent.operationType == PhpTokenTypes.opCOALESCE && parent.rightOperand == value
                else -> false
            }
            if (!wraps) return value
            value = parent
        }
    }

    private fun defaultValue(value: PsiElement): XfEntityField? {
        val hash = hashOf(value)?.takeIf { (it.key as? StringLiteralExpression)?.contents == DEFAULT } ?: return null
        val array = hash.parent as? ArrayCreationExpression ?: return null
        val allowed = array.hashElements.firstOrNull { (it.key as? StringLiteralExpression)?.contents == ALLOWED_VALUES } ?: return null
        val column = hashOf(array)?.key as? StringLiteralExpression ?: return null
        return XfEntityField(column.contents, XfEntityFieldKind.COLUMN, null, null, column, XfAllowedValues.of(allowed.value))
    }

    private fun argument(value: PsiElement): XfEntityField? {
        var current = value
        var hashKey: String? = null
        var tupleColumn: String? = null
        while (current.parent !is ParameterList) {
            val hash = hashOf(current)
            val array = if (hash != null) hash.parent else current.parent as? ArrayCreationExpression ?: current.parent?.parent
            if (array !is ArrayCreationExpression) return null
            if (hash != null) {
                hashKey = hashKey ?: (hash.key as? StringLiteralExpression)?.contents
            } else {
                val first = XfAllowedValues.elements(array).firstOrNull() as? StringLiteralExpression
                if (tupleColumn == null && first != null && first != current) tupleColumn = first.contents
            }
            current = array
        }
        val parameters = (current.parent as ParameterList).parameters
        val index = parameters.indexOf(current)
        val call = current.parent.parent as? FunctionReference ?: return null
        val name = call.name?.lowercase() ?: return null
        if (call !is MethodReference) {
            return if (name == IN_ARRAY && index == 1) columnOf(parameters.firstOrNull()) else null
        }
        val project = value.project
        if (name == FIND_ONE) {
            return if (index == 1) byPath(project, XfEntityStructures.classValue(parameters.firstOrNull()), hashKey) else null
        }
        val firstColumn = (parameters.firstOrNull() as? StringLiteralExpression)?.contents
        val path = when {
            name in CONDITION_METHODS && (index == 0 || firstColumn == null) -> hashKey ?: tupleColumn
            name in CONDITION_METHODS -> firstColumn.takeIf { index == parameters.lastIndex }
            name in COLUMN_VALUE_METHODS && index == 1 -> firstColumn
            name in COLUMN_ARRAY_METHODS && index == 0 -> hashKey
            else -> null
        } ?: return null
        return byPath(project, ownerOf(project, call.classReference), path)
    }

    fun hashOf(value: PsiElement): ArrayHashElement? =
        (value.parent as? ArrayHashElement ?: value.parent?.parent as? ArrayHashElement)?.takeIf { it.value == value }

    private fun columnOf(expression: PsiElement?): XfEntityField? {
        val project = expression?.project ?: return null
        return when (expression) {
            is ParenthesizedExpression -> columnOf(expression.argument)
            is FieldReference -> byPath(project, ownerOf(project, expression.classReference), expression.name)
            is MethodReference -> {
                if (expression.name?.lowercase() !in COLUMN_GETTERS) return null
                byPath(project, ownerOf(project, expression.classReference), (expression.parameters.firstOrNull() as? StringLiteralExpression)?.contents)
            }
            else -> null
        }
    }

    private fun ownerOf(project: Project, expression: PsiElement?, depth: Int = 0): String? {
        XfEntityStrings.entityOf(project, expression)?.let { return it }
        if (expression !is FieldReference || depth > OWNER_LIMIT) return null
        val owner = ownerOf(project, expression.classReference, depth + 1) ?: return null
        return XfEntityStructures.field(project, owner, expression.name ?: return null)?.entity
    }

    private fun byPath(project: Project, entity: String?, path: String?): XfEntityField? {
        if (entity == null || path.isNullOrEmpty()) return null
        val segments = path.split('.')
        var owner: String = entity
        for (relation in segments.dropLast(1)) owner = XfEntityStructures.field(project, owner, relation)?.entity ?: return null
        return XfEntityStructures.field(project, owner, segments.last())
    }
}

class XfEntityValueCompletionContributor : CompletionContributor() {
    init {
        extend(CompletionType.BASIC, PlatformPatterns.psiElement().withParent(StringLiteralExpression::class.java), XfEntityValueCompletion())
    }
}

private class XfEntityValueCompletion : CompletionProvider<CompletionParameters>() {
    override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
        val literal = parameters.position.parent as? StringLiteralExpression ?: return
        val start = literal.valueRange.startOffset
        val caret = parameters.offset - literal.textRange.startOffset
        if (caret < start) return
        val field = XfEntityValues.of(literal) ?: return
        result.withPrefixMatcher(literal.text.substring(start, caret)).addAllElements(XfEntityValues.lookups(field))
    }
}
