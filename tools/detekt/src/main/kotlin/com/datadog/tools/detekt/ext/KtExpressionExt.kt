/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.tools.detekt.ext

import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.symbols.KaFunctionSymbol
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtDeclarationWithBody
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPsiUtil
import org.jetbrains.kotlin.psi.KtScript
import org.jetbrains.kotlin.psi.psiUtil.containingClass
import org.jetbrains.kotlin.psi.psiUtil.isPublic
import org.jetbrains.kotlin.psi.psiUtil.parents

internal fun KtExpression.isContainingClassPublic(): Boolean {
    return containingClass().let { ktClass ->
        ktClass == null || ktClass.isPublic
    }
}

internal fun KtExpression.isContainingDeclarationPublic(): Boolean {
    val nonLocalDeclarations = parents.filterIsInstance<KtDeclaration>().filterNot { KtPsiUtil.isLocal(it) }
    val declaration = nonLocalDeclarations.firstOrNull {
        it is KtDeclarationWithBody || it is KtClassOrObject || it is KtScript
    } ?: nonLocalDeclarations.firstOrNull { it is KtProperty }
    return declaration == null || declaration.isPublic
}

internal fun KtExpression.isContainingEntryPointPublic(): Boolean {
    return isContainingClassPublic() && isContainingDeclarationPublic()
}

context(session: KaSession)
internal fun resolveCalledFunction(expression: KtCallExpression): KaFunctionSymbol? {
    return with(session) {
        expression.resolveToCall()?.successfulFunctionCallOrNull()?.signature?.symbol
    }
}
