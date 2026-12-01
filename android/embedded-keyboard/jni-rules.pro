# ExecuTorch constructs fbjni's HybridData and accesses its destructor and pointer through JNI.
-keep class com.facebook.jni.** { *; }
-keep class org.pytorch.executorch.Module { *; }
