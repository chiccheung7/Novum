# The upstream native library looks this JNI class/method names up directly.
-keep class is.xyz.mpv.MPVLib { *; }
-keep class is.xyz.mpv.MPVLib$* { *; }
-keep interface is.xyz.mpv.MPVLib$Stream { *; }
# Native callbacks construct node subclasses and look up their constructors by name.
-keep class is.xyz.mpv.MPVNode { *; }
-keep class is.xyz.mpv.MPVNode$* { *; }
