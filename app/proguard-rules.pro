# AeroxChat: Regeln für die Verkleinerung (R8).
# OkHttp, Compose und AndroidX bringen ihre eigenen Regeln mit. Hier steht nur, was die App selbst braucht.

# Stacktraces lesbar halten (Zeilennummern), Dateinamen verbergen.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Dienst, Activity und Datenmodelle werden per Manifest bzw. JSON-Handarbeit benutzt, nicht per Reflexion.
# Trotzdem die Modellklassen behalten, damit gespeicherte Daten und Debug-Ausgaben stabil bleiben.
-keep class de.devteck.aeroxchat.model.** { *; }
-keep class de.devteck.aeroxchat.network.EncryptedMessageEnvelope { *; }

# Optionale Abhängigkeiten von OkHttp, die auf Android fehlen dürfen.
-dontwarn org.bouncycastle.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# Release schreibt nichts ins Android-Log (Fehlertexte vom Server, Ausnahmen): Aufrufe werden entfernt.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
    public static int println(...);
}

# Tor: Die Bibliothek greift über Namen auf Felder und Methoden des Dienstes zu.
-keep class org.torproject.jni.TorService { *; }

# libsignal: Rust ruft diese Methoden über ihren Namen auf. Die mitgelieferten Regeln reichen bei R8 hier nicht.
-keep interface org.signal.libsignal.protocol.state.internal.** { *; }
-keepclassmembers class * implements org.signal.libsignal.protocol.state.internal.** { *; }
-keep class org.signal.libsignal.internal.NativeHandleGuard$Owner { *; }
