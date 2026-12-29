# Keep the Compose internals class name. We need this in the RUM actions tracking.
-keep class androidx.compose.foundation.ClickableElement {
    <fields>;
}
-keep class androidx.compose.foundation.CombinedClickableElement {
    <fields>;
}

# Preserve the cached bounds accessor across Compose's Kotlin module suffixes.
-keepclassmembers class androidx.compose.ui.node.LayoutNode {
    public *** getOuterCoordinator*();
}
