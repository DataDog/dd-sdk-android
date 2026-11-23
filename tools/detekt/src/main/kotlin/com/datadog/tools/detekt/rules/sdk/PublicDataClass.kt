/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.tools.detekt.rules.sdk

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * Generated copy and component methods make public data classes difficult to evolve compatibly.
 * @active
 */
class PublicDataClass(config: Config) : Rule(config, "Data classes must not be exposed in the public API.") {

    override fun visitClass(klass: KtClass) {
        if (klass.isData() && klass.isPublicApi()) {
            report(
                Finding(
                    Entity.atName(klass),
                    "Data class ${klass.name} is exposed in the public API. Use a regular class or make it internal."
                )
            )
        }
        super.visitClass(klass)
    }

    private fun KtClassOrObject.isPublicApi(): Boolean {
        if (isLocal || hasModifier(KtTokens.PRIVATE_KEYWORD) || hasModifier(KtTokens.INTERNAL_KEYWORD)) return false
        val owner = containingClassOrObject ?: return true
        if (hasModifier(KtTokens.PROTECTED_KEYWORD) && owner is KtClass && !owner.isInheritable()) return false
        return owner.isPublicApi()
    }

    private fun KtClass.isInheritable(): Boolean =
        isInterface() || isSealed() || hasModifier(KtTokens.OPEN_KEYWORD) || hasModifier(KtTokens.ABSTRACT_KEYWORD)
}
