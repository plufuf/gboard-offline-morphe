# Defensive keep rules only. Release minification is intentionally disabled in build.gradle.kts.
# The extension DEX is merged into Gboard; global R8 synthetic names can collide with
# Gboard's own obfuscated classes even when the primary runtime class is kept.
-keep class offline.gboard.runtime.** { *; }
-keep class app.johninnl.modelhost.api.** { *; }
-keep interface app.johninnl.modelhost.api.** { *; }
