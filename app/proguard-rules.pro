# Eigener Code bleibt vollständig erhalten (klein; Tests und JNI greifen darauf zu)
-keep class de.protokollki.** { *; }
-keep interface de.protokollki.** { *; }

# sherpa-onnx: der native Teil liest Konfigurationsfelder und ruft Klassen per JNI über ihren Namen auf
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Kotlin-Metadaten und Laufzeit (von App und Test-APK gemeinsam genutzt)
-keep class kotlin.Metadata { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, SourceFile, LineNumberTable
-dontwarn org.slf4j.**
