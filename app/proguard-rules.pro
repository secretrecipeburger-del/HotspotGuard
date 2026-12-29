# Keep reflection calls safe and preserve model names for serialization
-keepattributes *Annotation*
-keep class com.hotspotguard.app.model.** { *; }
