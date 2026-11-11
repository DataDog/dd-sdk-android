/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import android.graphics.Bitmap
import android.text.StaticLayout
import android.view.View
import android.widget.EdgeEffect
import androidx.compose.animation.core.AnimationState
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.VectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.ModifierInfo
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.MultiParagraph
import com.datadog.android.sessionreplay.compose.internal.reflection.ANDROID_COMPOSE_VIEW_CLASS_NAME
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.AlignmentField
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.BitmapField
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.ChildFieldOfModifierNode
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.Coil.AsyncImagePainterClass
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.Coil.ContentPainterElementClass
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.Coil.ContentPainterModifierClass
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.Coil.PainterFieldOfContentPainterElement
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.Coil.PainterFieldOfContentPainterModifier
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.Coil3.AsyncImagePainter3Class
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.Coil3.PainterFieldOfPainterNode
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.Coil3.PainterNodeClass
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.ContentScaleField
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.GetInteropViewMethod
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.Gradients
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.HeadFieldOfNodeChain
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.ImageField
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.Material
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.MultiParagraphText
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.NodesFieldOfLayoutNode
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.PainterElementClass
import com.datadog.android.sessionreplay.compose.internal.reflection.ComposeReflection.PainterField
import com.datadog.android.sessionreplay.compose.internal.reflection.VectorPainterStateFields
import com.datadog.android.sessionreplay.compose.internal.reflection.getSafe
import java.lang.reflect.Field

@Suppress("TooManyFunctions")
internal class ReflectionUtils {

    private val coilPainterResolver by lazy { if (AsyncImagePainterClass != null) CoilPainterResolver() else null }
    private val coil3PainterResolver by lazy { if (AsyncImagePainter3Class != null) Coil3PainterResolver() else null }

    fun isBackgroundElement(modifier: Modifier): Boolean {
        return ComposeReflection.BackgroundElementClass?.isInstance(modifier) == true
    }

    fun isPaddingElement(modifier: Modifier): Boolean {
        return ComposeReflection.PaddingElementClass?.isInstance(modifier) == true
    }

    fun isTextStringSimpleElement(modifier: Modifier): Boolean {
        return ComposeReflection.TextStringSimpleElement?.isInstance(modifier) == true
    }

    // AndroidComposeView is final, and comparing its name answers even when composition reflection
    // cannot initialize.
    fun isAndroidComposeViewByName(view: View): Boolean = view.javaClass.name == ANDROID_COMPOSE_VIEW_CLASS_NAME

    fun isAsyncImagePainter(painter: Painter): Boolean {
        // Built-in painters are never Coil painters: skip resolving the Coil classes for them.
        if (painter is BitmapPainter || painter is VectorPainter) return false
        return AsyncImagePainterClass?.isInstance(painter) == true ||
            AsyncImagePainter3Class?.isInstance(painter) == true
    }

    /** Painter coordinates exclude layout modifiers, such as padding, that precede the painter. */
    fun isImagePainterModifier(modifier: Modifier): Boolean = when {
        PainterElementClass?.isInstance(modifier) == true -> true
        ContentPainterModifierClass?.isInstance(modifier) == true -> true
        ContentPainterElementClass?.isInstance(modifier) == true -> true
        ComposeReflection.ContentPainterElement3Class?.isInstance(modifier) == true -> true
        else -> false
    }

    fun isDrawBehindElementClass(modifier: Modifier): Boolean {
        return ComposeReflection.DrawBehindElementClass?.isInstance(modifier) == true
    }

    /** ModifierInfo contains elements, rather than the DrawModifierNodes those elements create. */
    fun isDrawModifierElement(modifier: Modifier): Boolean =
        isDrawBehindElementClass(modifier) ||
            ComposeReflection.DrawWithContentElementClass?.isInstance(modifier) == true ||
            ComposeReflection.DrawWithCacheElementClass?.isInstance(modifier) == true

    /** An inactive platform overscroll modifier only forwards drawContent; unknown versions still rasterize. */
    fun isInactiveOverscrollModifier(modifier: Modifier): Boolean {
        val effect = if (ComposeReflection.DrawOverscrollModifierClass?.isInstance(modifier) == true) {
            ComposeReflection.OverscrollEffectField?.getSafe(modifier)
        } else {
            null
        }
        if (effect == null) return false
        // Include negation effects: a release may still need to clear the previous stretch.
        return ComposeReflection.OverscrollEdgeFields.all { field ->
            (field?.getSafe(effect) as? EdgeEffect)?.isFinished == true
        }
    }

    fun getColorProducerColor(modifier: Modifier): Color? {
        return (ComposeReflection.ColorProducerField?.getSafe(modifier) as? ColorProducer)?.invoke()
    }

    fun getTextStringSimpleElementOverflow(modifier: Modifier): Any? {
        return ComposeReflection.TextStringSimpleElementOverflowField?.getSafe(modifier)
    }

    fun getTopPadding(modifier: Modifier): Float {
        return ComposeReflection.TopField?.getSafe(modifier) as? Float ?: 0.0f
    }

    fun getStartPadding(modifier: Modifier): Float {
        return ComposeReflection.StartField?.getSafe(modifier) as? Float ?: 0.0f
    }

    fun getBottomPadding(modifier: Modifier): Float {
        return ComposeReflection.BottomField?.getSafe(modifier) as? Float ?: 0.0f
    }

    fun getEndPadding(modifier: Modifier): Float {
        return ComposeReflection.EndField?.getSafe(modifier) as? Float ?: 0.0f
    }

    fun getColor(modifier: Modifier): Long? {
        return ComposeReflection.ColorField?.getSafe(modifier) as? Long
    }

    fun getBrush(modifier: Modifier): Brush? {
        return ComposeReflection.BrushField?.getSafe(modifier) as? Brush
    }

    fun getAlpha(modifier: Modifier): Float? {
        return ComposeReflection.AlphaField?.getSafe(modifier) as? Float
    }

    fun getBrushColors(brush: Brush): List<Color>? = when {
        brush is SolidColor -> listOf(brush.value)
        Gradients.LinearGradientClass?.isInstance(brush) == true ->
            extractColors(Gradients.LinearGradientColorsField?.getSafe(brush))
        Gradients.RadialGradientClass?.isInstance(brush) == true ->
            extractColors(Gradients.RadialGradientColorsField?.getSafe(brush))
        Gradients.SweepGradientClass?.isInstance(brush) == true ->
            extractColors(Gradients.SweepGradientColorsField?.getSafe(brush))
        else -> null
    }

    private fun extractColors(fieldValue: Any?): List<Color> =
        (fieldValue as? List<*>)?.filterIsInstance<Color>() ?: emptyList()

    fun getShape(modifier: Modifier): Shape? {
        return ComposeReflection.ShapeField?.getSafe(modifier) as? Shape
    }

    /** [effect]'s (radiusX, radiusY) in raw pixels, or null if either field couldn't be read. */
    @Suppress("ReturnCount") // Each guard bails out at the point one of the two fields couldn't be read.
    fun getBlurRadii(effect: BlurEffect): Pair<Float, Float>? {
        val radiusX = ComposeReflection.RadiusXFieldOfBlurEffect?.getSafe(effect) as? Float ?: return null
        val radiusY = ComposeReflection.RadiusYFieldOfBlurEffect?.getSafe(effect) as? Float ?: return null
        return radiusX to radiusY
    }

    fun getBitmapInVectorPainter(vectorPainter: VectorPainter): Bitmap? {
        val vector = ComposeReflection.VectorField?.getSafe(vectorPainter)
        val cacheDrawScope = ComposeReflection.CacheDrawScopeField?.getSafe(vector)
        val mCachedImage = ComposeReflection.CachedImageField?.getSafe(cacheDrawScope)
        return mCachedImage?.let {
            BitmapField?.getSafe(it) as? Bitmap
        }
    }

    /** The packed size the application last drew [painter] at, read even while its renderer is dirty. */
    fun getVectorPreviousDrawSize(painter: VectorPainter): Long? {
        val vector = ComposeReflection.VectorField?.getSafe(painter)
        return ComposeReflection.VectorPreviousDrawSizeField?.getSafe(vector) as? Long
    }

    /** Only clean, readable renderer state permits reuse; no asynchronous invalidation is required. */
    @Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall") // Optional fields are kept by consumer rules.
    fun getVectorPainterState(painter: VectorPainter): VectorPainterState? {
        val fields = ComposeReflection.VectorStateFields ?: return null
        return try {
            val vector = fields.vector.get(painter) ?: return null
            if (fields.dirty.get(vector) != false) return null
            val geometry = vectorGeometry(painter, vector, fields) ?: return null
            val paint = vectorPaint(vector, fields) ?: return null
            if (fields.dirty.get(vector) != false) return null
            VectorPainterState(geometry.mirror, geometry.viewport, geometry.previousSize, paint.intrinsic, paint.cached)
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private data class VectorGeometry(val mirror: Boolean, val viewport: Size, val previousSize: Long)
    private data class VectorPaint(val intrinsic: VectorPainterTint?, val cached: VectorPainterTint?)

    @Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall") // Called inside the guarded reflection read.
    private fun vectorGeometry(painter: VectorPainter, vector: Any, fields: VectorPainterStateFields): VectorGeometry? {
        val mirror = (fields.mirror.get(painter) as? State<*>)?.value as? Boolean ?: return null
        val viewport = (fields.viewport.get(vector) as? State<*>)?.value as? Size ?: return null
        val finite = viewport.width.isFinite() && viewport.height.isFinite()
        val positive = viewport.width > 0f && viewport.height > 0f
        if (!finite || !positive) return null
        val previousSize = fields.previousSize.get(vector) as? Long ?: return null
        return VectorGeometry(mirror, viewport, previousSize)
    }

    @Suppress("ReturnCount", "UnsafeThirdPartyFunctionCall") // Preserve valid null filters and reject failed reads.
    private fun vectorPaint(vector: Any, fields: VectorPainterStateFields): VectorPaint? {
        val intrinsicState = fields.intrinsic.get(vector) as? State<*> ?: return null
        val intrinsic = intrinsicState.value
        val intrinsicTint = (intrinsic as? ColorFilter)?.let(::getVectorColorFilterKey)
        if (intrinsic != null && intrinsicTint == null) return null
        val cached = fields.cachedTint.get(vector)
        val cachedTint = (cached as? ColorFilter)?.let(::getVectorColorFilterKey)
        if (cached != null && cachedTint == null) return null
        return VectorPaint(intrinsicTint, cachedTint)
    }

    @Suppress("ReturnCount")
    fun getVectorColorFilterKey(filter: ColorFilter): VectorPainterTint? {
        if (ComposeReflection.BlendModeColorFilterClass?.isInstance(filter) != true) return null
        val color = ComposeReflection.TintColorField?.getSafe(filter) as? Long ?: return null
        val mode = ComposeReflection.TintBlendModeField?.getSafe(filter) as? Int ?: return null
        return VectorPainterTint(color, mode)
    }

    fun getBitmapInBitmapPainter(bitmapPainter: BitmapPainter): Bitmap? {
        return ImageField?.getSafe(bitmapPainter)?.let { image ->
            BitmapField?.getSafe(image) as? Bitmap
        }
    }

    fun getCoil3AsyncImagePainter(semanticsNode: SemanticsNode): Painter? {
        // Check if Coil3 ContentPainterNode is present first to optimize the performance
        // by skipping the node chain iteration
        if (PainterNodeClass == null) return null

        val layoutNode = semanticsNode.layoutInfo
        val nodeChain = NodesFieldOfLayoutNode?.getSafe(layoutNode)
        val headNode = HeadFieldOfNodeChain?.getSafe(nodeChain) as? Modifier.Node
        var currentNode = headNode
        var painterNode: Modifier.Node? = null
        // Iterate NodeChain to find Coil3 `ContentPainterNode`
        while (currentNode != null) {
            if (currentNode::class.java == PainterNodeClass) {
                painterNode = currentNode
                break
            }
            currentNode = ChildFieldOfModifierNode?.getSafe(currentNode) as? Modifier.Node
        }
        return coil3PainterResolver?.resolveStatePainter(PainterFieldOfPainterNode?.getSafe(painterNode))
    }

    fun getLocalImagePainter(painterModifier: Modifier): Painter? =
        PainterField?.getSafe(painterModifier) as? Painter

    fun getPainterModifierInfo(semanticsNode: SemanticsNode): ModifierInfo? =
        semanticsNode.layoutInfo.getModifierInfo().firstOrNull {
            PainterElementClass?.isInstance(it.modifier) == true
        }

    fun getPainterCoordinates(semanticsNode: SemanticsNode): LayoutCoordinates? =
        getPainterModifierInfo(semanticsNode)?.attachedCoordinates

    fun getContentScale(painterModifier: Modifier): ContentScale? =
        ContentScaleField?.getSafe(painterModifier) as? ContentScale

    fun getAlignment(painterModifier: Modifier): Alignment? =
        AlignmentField?.getSafe(painterModifier) as? Alignment

    private fun imagePainterProperty(modifier: Modifier, fields: List<Pair<Class<*>, Field>>): Any? =
        fields.firstOrNull { (type, _) -> type.isInstance(modifier) }?.second?.getSafe(modifier)

    fun getLocalImagePainter(modifiers: List<ModifierInfo>): Painter? =
        modifiers.firstOrNull { PainterElementClass?.isInstance(it.modifier) == true }
            ?.let { getLocalImagePainter(it.modifier) }

    fun getContentScale(modifiers: List<ModifierInfo>): ContentScale? =
        imagePainterProperty(modifiers, ComposeReflection.ImagePainterContentScaleFields) as? ContentScale

    fun getAlignment(modifiers: List<ModifierInfo>): Alignment? =
        imagePainterProperty(modifiers, ComposeReflection.ImagePainterAlignmentFields) as? Alignment

    fun getImageColorFilter(modifiers: List<ModifierInfo>): ColorFilter? =
        imagePainterProperty(modifiers, ComposeReflection.ImagePainterColorFilterFields) as? ColorFilter

    fun getImageAlpha(modifiers: List<ModifierInfo>): Float =
        imagePainterProperty(modifiers, ComposeReflection.ImagePainterAlphaFields) as? Float ?: 1f

    private fun imagePainterProperty(modifiers: List<ModifierInfo>, fields: List<Pair<Class<*>, Field>>): Any? =
        modifiers.firstNotNullOfOrNull { imagePainterProperty(it.modifier, fields) }

    fun getAsyncImagePainter(semanticsNode: SemanticsNode): Painter? {
        // Check if Coil AsyncImagePainter is present first to optimize the performance
        // by skipping the modifier iteration
        if (AsyncImagePainterClass == null) return null
        return getAsyncImagePainter(semanticsNode.layoutInfo.getModifierInfo())
    }

    fun getAsyncImagePainter(modifiers: List<ModifierInfo>): Painter? {
        if (AsyncImagePainterClass == null) return null
        val asyncPainter = modifiers.firstNotNullOfOrNull {
            if (ContentPainterModifierClass?.isInstance(it.modifier) == true) {
                PainterFieldOfContentPainterModifier?.getSafe(it.modifier)
            } else if (ContentPainterElementClass?.isInstance(it.modifier) == true) {
                PainterFieldOfContentPainterElement?.getSafe(it.modifier)
            } else {
                null
            }
        }
        return coilPainterResolver?.resolveStatePainter(asyncPainter)
    }

    fun getNestedPainter(painter: Painter): Painter? {
        return if (AsyncImagePainter3Class?.isInstance(painter) == true) {
            coil3PainterResolver?.resolveStatePainter(painter)
        } else {
            coilPainterResolver?.resolveStatePainter(painter)
        }
    }

    fun getMultiParagraphCapturedText(multiParagraph: MultiParagraph): String? {
        val infoList = MultiParagraphText.ParagraphInfoListField?.getSafe(multiParagraph) as? List<*>
        val paragraphInfo = infoList?.firstOrNull()
        val paragraph = MultiParagraphText.ParagraphField?.getSafe(paragraphInfo)
        val layout = MultiParagraphText.LayoutField?.getSafe(paragraph)
        val staticLayout = MultiParagraphText.StaticLayoutField?.getSafe(layout) as? StaticLayout
        return staticLayout?.text?.toString()
    }

    fun getInteropView(semanticsNode: SemanticsNode): View? {
        return GetInteropViewMethod?.invoke(semanticsNode.layoutInfo) as? View
    }

    fun getOnDraw(modifier: Modifier): Any? {
        return ComposeReflection.OnDrawField?.getSafe(modifier)
    }

    fun getBoxColor(onDrawInstance: Any): AnimationState<*, *>? {
        return Material.BoxColorField?.getSafe(onDrawInstance) as? AnimationState<*, *>
    }

    fun getRadioColor(onDrawInstance: Any): AnimationState<*, *>? {
        return Material.RadioColorField?.getSafe(onDrawInstance) as? AnimationState<*, *>
    }

    fun getCheckColor(onDrawInstance: Any): AnimationState<*, *>? {
        return Material.CheckColorField?.getSafe(onDrawInstance) as? AnimationState<*, *>
    }

    fun getBorderColor(onDrawInstance: Any): AnimationState<*, *>? {
        return Material.BorderColorField?.getSafe(onDrawInstance) as? AnimationState<*, *>
    }

    fun getCheckCache(onDrawInstance: Any): Any? {
        return Material.CheckCacheField?.getSafe(onDrawInstance)
    }

    fun getCheckPath(checkCache: Any): Path? {
        return Material.CheckPathField?.getSafe(checkCache) as? Path
    }
}

// The coordinates of the painter's own layout node, which leave out the padding applied before the painter.
internal val ModifierInfo.attachedCoordinates: LayoutCoordinates?
    get() = if (coordinates.isAttached) coordinates else null
