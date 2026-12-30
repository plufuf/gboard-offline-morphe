# Gboard reaches this code through DEX-injected reflection, not ordinary Java calls.
# Keep the entry point and SDK protocol classes from R8 shrinking/renaming.
-keep class offline.gboard.runtime.** { *; }
-keep class app.johninnl.modelhost.api.** { *; }
-keep interface app.johninnl.modelhost.api.** { *; }
