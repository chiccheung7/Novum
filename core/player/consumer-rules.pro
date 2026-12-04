# The upstream native library looks this JNI class/method names up directly.
-keep class is.xyz.mpv.MPVLib { *; }
-keep class is.xyz.mpv.MPVLib$* { *; }

# libvlcjni uses FindClass/GetMethodID/GetFieldID for Java entry points and DTOs,
# including types unused by our Kotlin code (Title, Chapter, Equalizer, Dialog,
# MediaDiscoverer and RendererDiscoverer). The 3.7.8 AAR ships no consumer rules.
# Keep the upstream Java ABI as a unit: keeping only native method declarations
# still lets R8 remove these classes, and LibVLC then calls System.exit(1) from
# its library loader before the backend can report a recoverable player error.
-keep,includedescriptorclasses class org.videolan.libvlc.** { *; }
