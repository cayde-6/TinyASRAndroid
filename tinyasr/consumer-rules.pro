# Static JNI symbol names must survive R8 shrinking/obfuscation.
-keep class dev.uagency.tinyasr.Native { *; }
