package nt.xenforo.php

import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.jetbrains.php.lang.psi.elements.ArrayAccessExpression
import com.jetbrains.php.lang.psi.elements.ArrayCreationExpression
import com.jetbrains.php.lang.psi.elements.AssignmentExpression
import com.jetbrains.php.lang.psi.elements.FieldReference
import com.jetbrains.php.lang.psi.elements.Method
import com.jetbrains.php.lang.psi.elements.MethodReference
import com.jetbrains.php.lang.psi.elements.ParameterList
import com.jetbrains.php.lang.psi.elements.StringLiteralExpression

private const val COLUMNS = "columns"
private const val TYPE = "type"
private const val MATCH = "match"
private const val MATCH_PHRASE_INDEX = 1
private const val ASSERT_PREFIX = "assert"
private const val PHRASE_PARAMETER = "phraseKey"
private const val NAMED_ARGUMENT_SEPARATOR = ":"
private val PHRASE_OPTIONS = setOf("required", "unique")
private val PHRASE_PARAMETER_INDEXES = mapOf(
    "assertrecordexists" to 3,
    "assertrecordexistsbyunique" to 4,
    "assertviewablerecord" to 3,
    "assertviewableapirecord" to 3,
)

object XfPhraseStrings {
    fun isPhrase(literal: StringLiteralExpression): Boolean =
        columnOption(literal) in PHRASE_OPTIONS || isMatchPhrase(literal) || isAssertPhrase(literal)

    private fun isMatchPhrase(literal: StringLiteralExpression): Boolean {
        val array = literal.parent as? ArrayCreationExpression ?: literal.parent?.parent as? ArrayCreationExpression ?: return false
        return XfAllowedValues.elements(array).getOrNull(MATCH_PHRASE_INDEX) == literal && columnOption(array) == MATCH
    }

    private fun isAssertPhrase(literal: StringLiteralExpression): Boolean {
        val parameters = literal.parent as? ParameterList ?: return false
        val call = parameters.parent as? MethodReference ?: return false
        val method = call.name?.lowercase()?.takeIf { it.startsWith(ASSERT_PREFIX) } ?: return false
        argumentName(literal)?.let { return it == PHRASE_PARAMETER }
        val index = parameters.parameters.indexOf(literal)
        return PHRASE_PARAMETER_INDEXES[method]?.let { it == index } ?: isPhraseParameter(call, index)
    }

    private fun isPhraseParameter(call: MethodReference, index: Int): Boolean {
        if (DumbService.isDumb(call.project)) return false
        return call.multiResolve(false).any { (it.element as? Method)?.parameters?.getOrNull(index)?.name == PHRASE_PARAMETER }
    }

    private fun argumentName(argument: PsiElement): String? {
        val separator = PsiTreeUtil.skipWhitespacesBackward(argument)?.takeIf { it.text == NAMED_ARGUMENT_SEPARATOR } ?: return null
        return PsiTreeUtil.skipWhitespacesBackward(separator)?.text
    }

    private fun columnOption(value: PsiElement): String? = definedOption(value) ?: assignedOption(value)

    private fun definedOption(value: PsiElement): String? {
        val option = XfEntityValues.hashOf(value) ?: return null
        val column = option.parent as? ArrayCreationExpression ?: return null
        val isColumn = column.hashElements.any {
            (it.key as? StringLiteralExpression)?.contents == TYPE && XfEntityStructures.isColumnType(it.value)
        }
        return if (isColumn) (option.key as? StringLiteralExpression)?.contents else null
    }

    private fun assignedOption(value: PsiElement): String? {
        val assignment = value.parent as? AssignmentExpression ?: return null
        val option = assignment.variable as? ArrayAccessExpression ?: return null
        val column = option.value as? ArrayAccessExpression ?: return null
        if (assignment.value != value || (column.value as? FieldReference)?.name != COLUMNS) return null
        return (option.index?.value as? StringLiteralExpression)?.contents
    }
}
