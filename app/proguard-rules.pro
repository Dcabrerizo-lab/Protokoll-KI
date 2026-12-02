# Eigener Code bleibt vollständig erhalten (klein; Tests und JNI greifen darauf zu)
-keep class de.protokollki.** { *; }
-keep interface de.protokollki.** { *; }

# sherpa-onnx: der native Teil liest Konfigurationsfelder und ruft Klassen per JNI über ihren Namen auf
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Kotlin-Metadaten und Laufzeit (von App und Test-APK gemeinsam genutzt)
-keep class kotlin.Metadata { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, SourceFile, LineNumberTable
-dontwarn org.slf4j.**

# PDF (pdfbox-android) und ZIP (commons-compress): vollständig behalten (laden teils per Reflexion/ServiceLoader);
# ihre optionalen Abhängigkeiten (JPEG2000, Verschlüsselung, xz/zstd/brotli) nutzt die App nicht
-keep class com.tom_roush.** { *; }
-keep class org.apache.commons.compress.** { *; }
-dontwarn com.gemalto.jp2.**
-dontwarn org.bouncycastle.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.objectweb.asm.**
-dontwarn org.osgi.**
-dontwarn javax.annotation.**

# Die Test-APK (Emulator- und Handytests) nutzt Kotlin, Coroutines und AndroidX aus der App mit:
# diese bleiben vollständig. Verkleinert werden nur die Material-Symbole (der Großteil des Codes).
-keep class kotlin.** { *; }
-keep class kotlinx.** { *; }
-keep class !androidx.compose.material.icons.**, androidx.** { *; }

# Keine Code-Optimierung (Inlining/Umschreiben): damit hing das Neuerstellen der Activity im Emulatortest
# reproduzierbar; die Größenersparnis kommt fast ganz vom Entfernen ungenutzter Symbole/Klassen
-dontoptimize
