/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.reflection

import androidx.compose.ui.text.MultiParagraph
import com.datadog.android.Datadog
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier.isStatic

internal class VectorPainterStateFields(
    val vector: Field,
    val dirty: Field,
    val mirror: Field,
    val intrinsic: Field,
    val cachedTint: Field,
    val viewport: Field,
    val previousSize: Field
)

@Suppress("StringLiteralDuplication")
internal object ComposeReflection {
    val LayoutNodeClass = getClassSafe("androidx.compose.ui.node.LayoutNode")
    val GetInteropViewMethod = LayoutNodeClass?.getDeclaredMethodSafe("getInteropView")
    val NodesFieldOfLayoutNode = LayoutNodeClass?.getDeclaredFieldSafe("nodes")
    val NodeChainClass = getClassSafe("androidx.compose.ui.node.NodeChain")
    val HeadFieldOfNodeChain = NodeChainClass?.getDeclaredFieldSafe("head")
    val ModifierNodeClass = getClassSafe("androidx.compose.ui.Modifier\$Node")
    val ChildFieldOfModifierNode = ModifierNodeClass?.getDeclaredFieldSafe("child")

    val SemanticsNodeClass = getClassSafe("androidx.compose.ui.semantics.SemanticsNode")

    val TextStringSimpleElement = getClassSafe("androidx.compose.foundation.text.modifiers.TextStringSimpleElement")
    val ColorProducerField = TextStringSimpleElement?.getDeclaredFieldSafe("color")
    val TextStringSimpleElementOverflowField = TextStringSimpleElement?.getDeclaredFieldSafe("overflow")

    val BackgroundElementClass = getClassSafe("androidx.compose.foundation.BackgroundElement")
    val ColorField = BackgroundElementClass?.getDeclaredFieldSafe("color")
    val ShapeField = BackgroundElementClass?.getDeclaredFieldSafe("shape")

    val BrushField = BackgroundElementClass?.getDeclaredFieldSafe("brush", isCritical = false)
    val AlphaField = BackgroundElementClass?.getDeclaredFieldSafe("alpha", isCritical = false)

    // BlurEffect.radiusX/radiusY have no public getter - reached via graphicsLayer's public
    // InspectableValue mechanism, same as Clip/Shadow/ColorMatrix; only the two Float fields
    // themselves need reflection.
    val BlurEffectClass = getClassSafe("androidx.compose.ui.graphics.BlurEffect")
    val RadiusXFieldOfBlurEffect = BlurEffectClass?.getDeclaredFieldSafe("radiusX")
    val RadiusYFieldOfBlurEffect = BlurEffectClass?.getDeclaredFieldSafe("radiusY")

    val DrawBehindElementClass = getClassSafe("androidx.compose.ui.draw.DrawBehindElement")
    val DrawWithContentElementClass = getClassSafe("androidx.compose.ui.draw.DrawWithContentElement", false)
    val OnDrawFieldOfDrawWithContentElement = DrawWithContentElementClass?.getDeclaredFieldSafe("onDraw", false)
    val DrawWithCacheElementClass = getClassSafe("androidx.compose.ui.draw.DrawWithCacheElement", false)
    val OnBuildDrawCacheField = DrawWithCacheElementClass?.getDeclaredFieldSafe("onBuildDrawCache", false)
    val DrawOverscrollModifierClass = getClassSafe("androidx.compose.foundation.DrawOverscrollModifier", false)
    val OverscrollEffectField = DrawOverscrollModifierClass?.getDeclaredFieldSafe("overscrollEffect", false)
    private val AndroidOverscrollEffectClass =
        getClassSafe("androidx.compose.foundation.AndroidEdgeEffectOverscrollEffect", false)
    val OverscrollEdgeFields = listOf(
        "leftEffect",
        "topEffect",
        "rightEffect",
        "bottomEffect",
        "leftEffectNegation",
        "topEffectNegation",
        "rightEffectNegation",
        "bottomEffectNegation"
    ).map { AndroidOverscrollEffectClass?.getDeclaredFieldSafe(it, false) }
    val OnDrawField = DrawBehindElementClass?.getDeclaredFieldSafe("onDraw")

    val PaddingElementClass = getClassSafe("androidx.compose.foundation.layout.PaddingElement")
    val StartField = PaddingElementClass?.getDeclaredFieldSafe("start")
    val EndField = PaddingElementClass?.getDeclaredFieldSafe("end")
    val BottomField = PaddingElementClass?.getDeclaredFieldSafe("bottom")
    val TopField = PaddingElementClass?.getDeclaredFieldSafe("top")

    val PainterElementClass = getClassSafe("androidx.compose.ui.draw.PainterElement")
    val PainterField = PainterElementClass?.getDeclaredFieldSafe("painter")
    val ContentScaleField = PainterElementClass?.getDeclaredFieldSafe("contentScale")
    val AlignmentField = PainterElementClass?.getDeclaredFieldSafe("alignment")

    val VectorPainterClass = getClassSafe("androidx.compose.ui.graphics.vector.VectorPainter")
    val VectorField = VectorPainterClass?.getDeclaredFieldSafe("vector")
    val VectorAutoMirrorField = VectorPainterClass?.getDeclaredFieldSafe("autoMirror\$delegate", isCritical = false)

    val BitmapPainterClass = getClassSafe("androidx.compose.ui.graphics.painter.BitmapPainter")
    val ImageField = BitmapPainterClass?.getDeclaredFieldSafe("image")

    val VectorComponent = getClassSafe("androidx.compose.ui.graphics.vector.VectorComponent")
    val CacheDrawScopeField = VectorComponent?.getDeclaredFieldSafe("cacheDrawScope", isCritical = false)
        ?: VectorComponent?.getDeclaredFieldSafe("currentDrawCache")
    val VectorDirtyField = VectorComponent?.getDeclaredFieldSafe("isDirty", isCritical = false)
    val VectorIntrinsicFilterField =
        VectorComponent?.getDeclaredFieldSafe("intrinsicColorFilter\$delegate", isCritical = false)
    val VectorCachedTintField = VectorComponent?.getDeclaredFieldSafe("tintFilter", isCritical = false)
    val VectorViewportField = VectorComponent?.getDeclaredFieldSafe("viewportSize\$delegate", isCritical = false)
    val VectorPreviousDrawSizeField = VectorComponent?.getDeclaredFieldSafe("previousDrawSize", isCritical = false)
    val VectorStateFields = vectorPainterStateFields()

    // This subclass is optional on older Compose versions; unknown filters keep the uncached path.
    val BlendModeColorFilterClass =
        getClassSafe("androidx.compose.ui.graphics.BlendModeColorFilter", isCritical = false)
    val TintColorField = BlendModeColorFilterClass?.getDeclaredFieldSafe("color", isCritical = false)
    val TintBlendModeField = BlendModeColorFilterClass?.getDeclaredFieldSafe("blendMode", isCritical = false)

    @Suppress("ReturnCount") // Every optional field is necessary for safe reuse.
    private fun vectorPainterStateFields(): VectorPainterStateFields? {
        return VectorPainterStateFields(
            VectorField ?: return null,
            VectorDirtyField ?: return null,
            VectorAutoMirrorField ?: return null,
            VectorIntrinsicFilterField ?: return null,
            VectorCachedTintField ?: return null,
            VectorViewportField ?: return null,
            VectorPreviousDrawSizeField ?: return null
        )
    }

    val DrawCacheClass = getClassSafe("androidx.compose.ui.graphics.vector.DrawCache")
    val CachedImageField = DrawCacheClass?.getDeclaredFieldSafe("mCachedImage")

    val AndroidImageBitmapClass = getClassSafe("androidx.compose.ui.graphics.AndroidImageBitmap")
    val BitmapField = AndroidImageBitmapClass?.getDeclaredFieldSafe("bitmap")

    // Optional groups below are nested objects so that each one is resolved on first use only.

    object Gradients {
        val LinearGradientClass = getClassSafe("androidx.compose.ui.graphics.LinearGradient", isCritical = false)
        val LinearGradientColorsField = LinearGradientClass?.getDeclaredFieldSafe("colors", isCritical = false)
        val LinearGradientStopsField = LinearGradientClass?.getDeclaredFieldSafe("stops", isCritical = false)
        val LinearGradientStartField = LinearGradientClass?.getDeclaredFieldSafe("start", isCritical = false)
        val LinearGradientEndField = LinearGradientClass?.getDeclaredFieldSafe("end", isCritical = false)
        val LinearGradientTileModeField = LinearGradientClass?.getDeclaredFieldSafe("tileMode", isCritical = false)
        val RadialGradientClass = getClassSafe("androidx.compose.ui.graphics.RadialGradient", isCritical = false)
        val RadialGradientColorsField = RadialGradientClass?.getDeclaredFieldSafe("colors", isCritical = false)
        val SweepGradientClass = getClassSafe("androidx.compose.ui.graphics.SweepGradient", isCritical = false)
        val SweepGradientColorsField = SweepGradientClass?.getDeclaredFieldSafe("colors", isCritical = false)
    }

    object Material {
        val CheckboxKtClass = getClassSafe("androidx.compose.material.CheckboxKt\$CheckboxImpl\$1\$1", false)
        val RadioButtonKtClass = getClassSafe("androidx.compose.material.RadioButtonKt\$RadioButton\$2\$1", false)
        val CheckDrawingCacheClass = getClassSafe("androidx.compose.material.CheckDrawingCache")

        val BorderColorField = CheckboxKtClass?.getDeclaredFieldSafe("\$borderColor\$delegate")
        val BoxColorField = CheckboxKtClass?.getDeclaredFieldSafe("\$boxColor\$delegate")
        val CheckCacheField = CheckboxKtClass?.getDeclaredFieldSafe("\$checkCache")
        val CheckColorField = CheckboxKtClass?.getDeclaredFieldSafe("\$checkColor\$delegate")
        val CheckPathField = CheckDrawingCacheClass?.getDeclaredFieldSafe("checkPath")
        val RadioColorField = RadioButtonKtClass?.getDeclaredFieldSafe("\$radioColor")
    }

    object Coil {
        val ContentPainterModifierClass = getClassSafe(
            "coil.compose.ContentPainterModifier",
            isCritical = false
        )
        val PainterFieldOfContentPainterModifier =
            ContentPainterModifierClass?.getDeclaredFieldSafe(
                "painter",
                isCritical = false
            )

        val ContentPainterElementClass = getClassSafe(
            "coil.compose.ContentPainterElement",
            isCritical = false
        )
        val PainterFieldOfContentPainterElement =
            ContentPainterElementClass?.getDeclaredFieldSafe(
                "painter",
                isCritical = false
            )

        val AsyncImagePainterClass = getClassSafe(
            "coil.compose.AsyncImagePainter",
            isCritical = false
        )
    }

    object Coil3 {
        val PainterNodeClass = getClassSafe(
            "coil3.compose.internal.ContentPainterNode",
            isCritical = false
        )

        val PainterFieldOfPainterNode = PainterNodeClass?.getDeclaredFieldSafe(
            "painter",
            isCritical = false
        )

        val AsyncImagePainter3Class = getClassSafe(
            "coil3.compose.AsyncImagePainter",
            isCritical = false
        )
    }

    object MultiParagraphText {
        val ParagraphInfoListField = MultiParagraph::class.java.getDeclaredFieldSafe(
            "paragraphInfoList",
            isCritical = false
        )
        val ParagraphInfoClass = getClassSafe("androidx.compose.ui.text.ParagraphInfo")
        val ParagraphField = ParagraphInfoClass?.getDeclaredFieldSafe(
            "paragraph",
            isCritical = false
        )
        val AndroidParagraphClass = getClassSafe("androidx.compose.ui.text.AndroidParagraph")
        val LayoutField = AndroidParagraphClass?.getDeclaredFieldSafe(
            "layout",
            isCritical = false
        )
        val TextLayoutClass = getClassSafe("androidx.compose.ui.text.android.TextLayout")
        val StaticLayoutField = TextLayoutClass?.getDeclaredFieldSafe(
            "layout",
            isCritical = false
        )
    }

    val ContentPainterElement3Class by lazy {
        getClassSafe("coil3.compose.internal.ContentPainterElement", isCritical = false)
    }
    private val imagePainterClasses by lazy {
        listOfNotNull(
            PainterElementClass,
            Coil.ContentPainterModifierClass,
            Coil.ContentPainterElementClass,
            ContentPainterElement3Class
        )
    }
    val ImagePainterContentScaleFields by lazy { imagePainterFields("contentScale") }
    val ImagePainterAlignmentFields by lazy { imagePainterFields("alignment") }
    val ImagePainterColorFilterFields by lazy { imagePainterFields("colorFilter") }
    val ImagePainterAlphaFields by lazy { imagePainterFields("alpha") }

    private fun imagePainterFields(name: String): List<Pair<Class<*>, Field>> =
        imagePainterClasses.mapNotNull { type ->
            type.getDeclaredFieldSafe(name, isCritical = false)?.let { type to it }
        }

    // Region of editable text layout coordinates
    val CoreTextFieldSemanticsModifierClass = getClassSafe(
        "androidx.compose.foundation.text.input.internal.CoreTextFieldSemanticsModifier",
        isCritical = false
    )
    val StateFieldOfCoreTextFieldSemanticsModifier =
        CoreTextFieldSemanticsModifierClass?.getDeclaredFieldSafe("state", isCritical = false)

    @Suppress("UnsafeThirdPartyFunctionCall") // Field.type and Method.parameterTypes are never null.
    val LayoutCoordinatesMethodOfTextFieldState: Method? = StateFieldOfCoreTextFieldSemanticsModifier?.type
        ?.methods?.firstOrNull { it.parameterTypes.isEmpty() && it.name.substringBefore('$') == "getLayoutCoordinates" }
    // End region of editable text layout coordinates
}

internal fun Field.accessible(): Field {
    isAccessible = true
    return this
}

internal fun Method.accessible(): Method {
    isAccessible = true
    return this
}

@Suppress("TooGenericExceptionCaught")
internal fun Field.getSafe(target: Any?): Any? {
    if (target == null && !isStatic(modifiers)) {
        return null
    }
    return try {
        @Suppress("UnsafeThirdPartyFunctionCall") // null is checked above so no npe possible
        get(target)
    } catch (e: IllegalAccessException) {
        logReflectionException(name, LOG_TYPE_FIELD, LOG_REASON_FIELD_NO_ACCESSIBLE, e)
        null
    } catch (e: IllegalArgumentException) {
        logReflectionException(name, LOG_TYPE_FIELD, LOG_REASON_INCOMPATIBLE_TYPE, e)
        null
    } catch (e: ExceptionInInitializerError) {
        logReflectionException(name, LOG_TYPE_FIELD, LOG_REASON_INITIALIZATION_ERROR, e)
        null
    }
}

internal fun getClassSafe(className: String, isCritical: Boolean = true): Class<*>? {
    return try {
        // Load without running static initializers: only declared members are read here.
        Class.forName(className, false, ComposeReflection::class.java.classLoader)
    } catch (e: ExceptionInInitializerError) {
        if (isCritical) {
            logReflectionException(className, LOG_TYPE_CLASS, LOG_REASON_INITIALIZATION_ERROR, e)
        }
        null
    } catch (e: LinkageError) {
        if (isCritical) {
            logReflectionException(className, LOG_TYPE_CLASS, LOG_REASON_LINKAGE_ERROR, e)
        }
        null
    } catch (e: ClassNotFoundException) {
        if (isCritical) {
            logNoSuchException(className, LOG_TYPE_CLASS, e)
        }
        null
    }
}

@Suppress("UnsafeThirdPartyFunctionCall") // Kotlin guarantees a non-null field name.
internal fun Class<*>.getDeclaredFieldSafe(fieldName: String, isCritical: Boolean = true): Field? {
    return try {
        getDeclaredField(fieldName).accessible()
    } catch (e: SecurityException) {
        if (isCritical) {
            logSecurityException(fieldName, LOG_TYPE_FIELD, e)
        }
        null
    } catch (e: NoSuchFieldException) {
        if (isCritical) {
            logNoSuchException(fieldName, LOG_TYPE_FIELD, e)
        }
        null
    }
}

@Suppress("UnsafeThirdPartyFunctionCall") // Kotlin guarantees a non-null method name.
internal fun Class<*>.getDeclaredMethodSafe(
    methodName: String,
    isCritical: Boolean = true
): Method? {
    return try {
        getDeclaredMethod(methodName).accessible()
    } catch (e: SecurityException) {
        if (isCritical) {
            logSecurityException(methodName, LOG_TYPE_METHOD, e)
        }
        null
    } catch (e: NoSuchMethodException) {
        if (isCritical) {
            logNoSuchException(methodName, LOG_TYPE_METHOD, e)
        }
        null
    }
}

private fun logSecurityException(name: String, type: String, e: SecurityException) {
    logReflectionException(name = name, type = type, reason = LOG_REASON_SECURITY, e = e)
}

private fun logNoSuchException(name: String, type: String, e: ReflectiveOperationException) {
    logReflectionException(name = name, type = type, reason = LOG_REASON_DEFAULT, e = e)
}

private fun logReflectionException(name: String, type: String, reason: String, e: Throwable) {
    (Datadog.getInstance() as? FeatureSdkCore)?.internalLogger?.log(
        level = InternalLogger.Level.ERROR,
        targets = listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
        messageBuilder = { "Unable to get $type [$name] through reflection: $reason" },
        throwable = e,
        onlyOnce = true,
        additionalProperties = mapOf(
            "reflection.type" to type,
            "reflection.name" to name
        )
    )
}

private const val LOG_TYPE_METHOD = "Method"
private const val LOG_TYPE_FIELD = "Field"
private const val LOG_TYPE_CLASS = "Class"
private const val LOG_REASON_FIELD_NO_ACCESSIBLE = "Field is not accessible"
private const val LOG_REASON_INCOMPATIBLE_TYPE = "Target has incompatible type"
private const val LOG_REASON_DEFAULT =
    "Either because of obfuscation or dependency version mismatch"
private const val LOG_REASON_SECURITY = "Security exception"
private const val LOG_REASON_LINKAGE_ERROR = "Linkage error"
private const val LOG_REASON_INITIALIZATION_ERROR = "Error in initialization"

internal const val ANDROID_COMPOSE_VIEW_CLASS_NAME = "androidx.compose.ui.platform.AndroidComposeView"
