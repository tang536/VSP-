# Chaquopy: Python 通过 JNI 按名称访问 Java 类与方法，不能混淆。
-keep class com.chaquo.python.** { *; }
-keep class kotlin.jvm.functions.** { *; }
-keep class kotlin.jvm.internal.FunctionBase { *; }
-keep class kotlin.reflect.KAnnotatedElement { *; }
-dontwarn org.jetbrains.annotations.NotNull

# 应用代码保留原名称，避免 Python 侧 callAttr 找不到方法。
-keep class com.vsp.app.** { *; }

# 保留注解与泛型签名，供反射和序列化使用。
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod