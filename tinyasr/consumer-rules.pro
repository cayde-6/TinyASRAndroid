# Static JNI symbol names must survive R8 shrinking/obfuscation.
-keep class io.github.cayde6.tinyasr.Native { *; }
