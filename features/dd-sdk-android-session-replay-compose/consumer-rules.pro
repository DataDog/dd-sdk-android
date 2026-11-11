# Keep the Compose internals class name. We need this in the SR recorder.
-keepnames class androidx.compose.ui.platform.ComposeView
-keepnames class androidx.compose.material.DefaultButtonColors
-keepnames class androidx.compose.foundation.BackgroundElement
-keep class androidx.compose.foundation.text.modifiers.TextStringSimpleElement {
     <fields>;
}
-keep class androidx.compose.material.CheckDrawingCache {
     <fields>;
}
-keep class androidx.compose.material.CheckboxKt$CheckboxImpl$1$1 {
     <fields>;
}
-keep class androidx.compose.material.RadioButtonKt$RadioButton$2$1 {
     <fields>;
}
-keep class androidx.compose.ui.draw.DrawBehindElement {
     <fields>;
}
# Used to classify drawing modifiers for composition-tree pixel capture.
-keep class androidx.compose.ui.draw.DrawWithContentElement {
    <fields>;
}
-keep class androidx.compose.ui.draw.DrawWithCacheElement {
    <fields>;
}
# Optional recognition of the platform overscroll modifier when all eight edge effects are finished.
-keep,allowoptimization class androidx.compose.foundation.DrawOverscrollModifier {
    <fields>;
}
-keep,allowoptimization class androidx.compose.foundation.AndroidEdgeEffectOverscrollEffect {
    <fields>;
}
-keep class androidx.compose.foundation.BackgroundElement {
     <fields>;
}
-keep class androidx.compose.ui.node.LayoutNode {
     *;
}
-keep class androidx.compose.ui.node.NodeChain {
    <fields>;
}
-keep class androidx.compose.ui.Modifier$Node{
    <fields>;
}
-keep class coil3.compose.internal.ContentPainterNode{
    <fields>;
}
# Coil3 ships no consumer rules; image bounds, scaling, alignment, tint and alpha read these fields.
-keep class coil3.compose.internal.ContentPainterElement {
    <fields>;
}
-keepnames class coil3.compose.AsyncImagePainter

-keep class androidx.compose.ui.semantics.SemanticsNode {
     <fields>;
}
-keep class androidx.compose.ui.draw.PainterElement {
     <fields>;
}
-keep class androidx.compose.ui.graphics.vector.VectorPainter {
     <fields>;
}
-keep class androidx.compose.ui.graphics.painter.BitmapPainter {
     <fields>;
}
-keep class androidx.compose.ui.graphics.vector.VectorComponent {
     <fields>;
}
-keep class androidx.compose.ui.graphics.BlendModeColorFilter {
     <fields>;
}
-keep class androidx.compose.ui.graphics.vector.DrawCache {
     <fields>;
}
-keep class androidx.compose.ui.graphics.AndroidImageBitmap {
     <fields>;
}
-keep class coil.compose.ContentPainterElement {
     <fields>;
}
-keep class coil.compose.ContentPainterModifier {
     <fields>;
}
-keepnames class coil.compose.AsyncImagePainter
-keep class androidx.compose.foundation.layout.PaddingElement{
    <fields>;
}
-keep class androidx.compose.ui.graphics.GraphicsLayerElement{
    <fields>;
}
-keep class androidx.compose.ui.text.ParagraphInfo{
    <fields>;
}
-keep class androidx.compose.ui.text.AndroidParagraph{
    <fields>;
}
-keep class androidx.compose.ui.text.android.TextLayout{
    <fields>;
}

# Coil is optional. Public Coil APIs are called only after checking that its classes exist.
-dontwarn coil.compose.AsyncImagePainter
-dontwarn coil.compose.AsyncImagePainter$State
-dontwarn coil3.compose.AsyncImagePainter
-dontwarn coil3.compose.AsyncImagePainter$State

# Optional measured plain-text metadata and glyph capture.
-keep,allowoptimization class androidx.compose.foundation.text.modifiers.TextStringSimpleNode {
    *** _layoutCache;
    java.lang.String text;
    androidx.compose.ui.text.TextStyle style;
    *** textSubstitution;
    *** semanticsTextLayoutResult;
    androidx.compose.ui.graphics.ColorProducer overrideColor;
}
-keep,allowoptimization class androidx.compose.foundation.text.modifiers.ParagraphLayoutCache {
    java.lang.String text;
    *** paragraph;
    *** paragraphIntrinsics;
    long prevConstraints;
    long layoutSize;
    boolean softWrap;
}

# Optional composition layout traversal and already-applied placement properties.
-keepclassmembers class androidx.compose.runtime.collection.MutableVector {
    java.lang.Object[] getContent();
    int getSize();
}
-keepclassmembers class androidx.compose.ui.semantics.SemanticsNode {
    public <init>(androidx.compose.ui.Modifier$Node, boolean, androidx.compose.ui.node.LayoutNode, androidx.compose.ui.semantics.SemanticsConfiguration);
}
-keep,allowoptimization class androidx.compose.ui.node.NodeCoordinator {
    *** getLastClip*();
    *** getLastShape*();
}
-keep,allowoptimization class androidx.compose.ui.platform.GraphicsLayerOwnerLayer {
    *** graphicsLayer;
}
-keep,allowoptimization class androidx.compose.ui.graphics.layer.GraphicsLayer {
    float getShadowElevation();
    long getSpotShadowColor*();
}

# Structural drawing callbacks use stable fields across Compose module-name changes.
-keepclassmembers class androidx.compose.ui.draw.CacheDrawScope {
    androidx.compose.ui.draw.BuildDrawCacheParams cacheParams;
}
-keepclassmembers class androidx.compose.ui.draw.DrawResult {
    kotlin.jvm.functions.Function1 block;
}

# Recognize the legacy ripple draw modifier without relying on obfuscated class names.
-keep,allowoptimization class androidx.compose.foundation.IndicationModifier

# Preserve gradient parameters read by the structural drawing resolver.
-keep,allowoptimization class androidx.compose.ui.graphics.LinearGradient {
    <fields>;
}

# Recognize standalone modern indication leaves and their layout-only elements.
-keepnames class androidx.compose.foundation.IndicationModifierElement
-keepnames class androidx.compose.ui.layout.LayoutIdElement
-keepnames class androidx.compose.ui.graphics.BlockGraphicsLayerElement

# Resolve the measured paragraph inside decorated legacy TextFields without drawing the host.
-keep class androidx.compose.foundation.text.input.internal.CoreTextFieldSemanticsModifier {
    *** state;
}
-keepclassmembers class androidx.compose.foundation.text.LegacyTextFieldState {
    *** getLayoutCoordinates*();
}
-keepclassmembers class androidx.compose.foundation.text.TextFieldState {
    *** getLayoutCoordinates*();
}

# AndroidParagraph exposes its intrinsics' paint through a computed getter, not a backing field.
-keepclassmembers class androidx.compose.ui.text.AndroidParagraph {
    *** getTextPaint*(...);
}
