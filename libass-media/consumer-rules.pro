# MatroskaExtractor's public extension hooks do not expose raw ASS samples or its output.
# These exact private members are checked by unit tests against the pinned Media3 version.
-keepclassmembers class androidx.media3.extractor.mkv.MatroskaExtractor {
    androidx.media3.extractor.ExtractorOutput extractorOutput;
    androidx.media3.common.util.ParsableByteArray subtitleSample;
}

# Native ass-kt entry points, constructors and data classes are looked up by name.
-keep class io.github.peerless2012.ass.** { *; }
