# Keep Crypto class — its methods are called directly from Java,
# but keep rules ensure reflection-based access patterns work
-keep class org.vekendian.Crypto { *; }

# Preserve line numbers for debugging
-keepattributes SourceFile,LineNumberTable
