# Classes geradas pelo gomobile são chamadas via JNI.
-keep class go.** { *; }
-keep class app.passgestor.core.** { *; }

# Remove do release qualquer log esquecido (inclusive de bibliotecas).
-assumenosideeffects class android.util.Log {
    public static *** v(...);
    public static *** d(...);
    public static *** i(...);
}
