# PDFBox can decode JPEG 2000 images through the optional JP2ForAndroid library.
# DokuFlow does not bundle it; such images are skipped when PDFBox renders or rewrites them.
-dontwarn com.gemalto.jp2.**

# ML Kit (document scanner, text recognition): its obfuscated internals break when R8 optimizes
# them again (NullPointerException inside the client constructor). Keep them exactly as shipped.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit_** { *; }
