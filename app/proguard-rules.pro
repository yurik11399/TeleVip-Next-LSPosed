# Preserve generic type signatures for Gson List<T>/Map<K,V> fields and readable stack traces for BugReport diagnostics
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-keepattributes SourceFile,LineNumberTable

# Legacy Xposed API 93 entry point is named by app/src/main/assets/xposed_init.
# Keep the class and its lifecycle methods from R8 renaming or removal.
-keep public class com.magiii.televipnext.MainHook {
    public <init>();
    public void initZygote(de.robv.android.xposed.IXposedHookZygoteInit$StartupParam);
    public void handleLoadPackage(de.robv.android.xposed.callbacks.XC_LoadPackage$LoadPackageParam);
}

# Modern Xposed API 101/102 (compileOnly libxposed-api)
-dontwarn io.github.libxposed.**
-adaptresourcefilecontents META-INF/xposed/java_init.list
-keep public class com.magiii.televipnext.ModernMainHook {
    public <init>();
}
-keep public class * extends io.github.libxposed.api.XposedModule {
    public <init>();
}

# Client parameter resolvers invoked via reflection in ResolverRegistry & DiagnosticReportBuilder
-keep class com.magiii.televipnext.telegram.clients.Momogram {
    public static void loadParameter();
}
-keep class com.magiii.televipnext.telegram.clients.Momogram$ParameterResolver {
    public static boolean has(java.lang.String);
    public static java.lang.Class[] resolve(java.lang.String);
}

# Gson-serialized Config/Store State POJOs and top-level DTO models
-keep class com.magiii.televipnext.**Config$* { *; }
-keep class com.magiii.televipnext.**Store$* { *; }
-keep class com.magiii.televipnext.design.custom.CustomThemeSpec { *; }
-keep class com.magiii.televipnext.design.custom.CustomThemeSpec$* { *; }
-keep class com.magiii.televipnext.features.ai.core.AiProvider { *; }
-keep class com.magiii.televipnext.features.ai.core.AiModelEntry { *; }
-keep class com.magiii.televipnext.features.ai.core.AiModelRef { *; }
-keep class com.magiii.televipnext.features.ai.core.AiToolConnector { *; }
-keep class com.magiii.televipnext.features.ai.core.AiToolConnector$* { *; }
-keep class com.magiii.televipnext.features.ai.actions.AiAction { *; }
-keep class com.magiii.televipnext.features.ai.actions.AiAction$* { *; }
-keep class com.magiii.televipnext.features.ai.actions.AiActionRegistry$* { *; }

# Embedded LSPlant entry points
-keep class com.magiii.televipnext.embedded.EmbeddedEntry {
    public static void init(java.lang.ClassLoader, android.content.pm.ApplicationInfo, java.lang.String);
    public static void init(java.lang.ClassLoader, android.content.pm.ApplicationInfo, java.lang.String, java.lang.String);
}
-keep public class com.magiii.televipnext.embedded.EmbeddedLsplantBackend$HookSlot {
    public java.lang.Object callback(java.lang.Object[]);
}
-keep class com.magiii.televipnext.embedded.bootstrap.** { *; }
-keep class org.lsposed.hiddenapibypass.** { *; }
