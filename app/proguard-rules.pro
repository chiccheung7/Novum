# Novum R8 混淆规则

# 保留行号信息，便于崩溃栈还原
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# FlutterEngine invokes this entry point by reflection. The generated module
# AAR does not retain its source @Keep annotation or publish consumer rules.
# Keep the exact class/method contract in minified add-to-app releases.
-keep class io.flutter.plugins.GeneratedPluginRegistrant {
    public static void registerWith(io.flutter.embedding.engine.FlutterEngine);
}
