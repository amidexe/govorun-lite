# ExecuTorch constructs fbjni's HybridData and accesses its destructor and pointer through JNI.
-keep class com.facebook.jni.** { *; }
-keep class org.pytorch.executorch.Module { *; }


# The contextual prefix scorer is registered by its JNI method names.
-keep class ru.govorun.keyboard.suggestions.ContextualPrefixNative { native <methods>; }
