# Reglas de ProGuard / R8 para DWP Converter

# Mantener atributos de anotaciones, firmas genéricas y nombres de parámetros
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Mantener clases principales de la aplicación y paquete
-keep class com.example.dwpconverter.** { *; }

# Mantener componentes de Android (Activities, Services, Receivers, etc.)
-keep public class * extends android.app.Activity
-keep public class * extends androidx.appcompat.app.AppCompatActivity
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider

# Mantener constructores usados por reflexión o layouts XML
-keepclassmembers class * extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# Reglas base recomendadas para Kotlin y Coroutines
-dontwarn kotlin.**
-dontwarn kotlinx.coroutines.**
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# Reglas base para Material Components y AndroidX
-dontwarn com.google.android.material.**
-keep class com.google.android.material.** { *; }
