# LSPosed provides these classes at run time. R8 has to see them, or it takes the callbacks that
# override them for unused code.
-libraryjars libs/libxposed/api.jar
# An annotation in service.jar that its library does not ship.
-dontwarn io.github.libxposed.annotation.SinceApi

# Created by name from META-INF/xposed/java_init.list.
-keep class top.goldbro.gemini4hyper.HookEntry { <init>(); }

# The source is public, and readable stack traces are worth more in bug reports than the size.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
