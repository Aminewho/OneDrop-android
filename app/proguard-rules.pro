# ONNX Runtime's Java API is called from its JNI library.
-keep class ai.onnxruntime.** { *; }

# Media3's libopus decoder (src/main/java/androidx/media3/decoder/opus): its JNI registers the
# native methods by class name and calls SimpleDecoderOutputBuffer.init(long, int).
-keep class androidx.media3.decoder.opus.OpusDecoder { native <methods>; }
-keep class androidx.media3.decoder.opus.OpusLibrary { native <methods>; }
-keepclassmembers class androidx.media3.decoder.SimpleDecoderOutputBuffer { *** init(long, int); }
