# R8 rules for the release build; docs/architecture/android.md, "R8", says why.
# The libraries' own rules travel inside their artifacts.

# The engine's JNI surface: shoes calls the callback interfaces from Rust by
# name, so their methods must survive unused. ReleaseKeepRulesTest pins this
# line and the AAR's package
-keep class com.shoesproxy.** { *; }

# The QR scanner: Firebase's ComponentDiscovery instantiates ML Kit's
# registrars by reflection, and the rule inside firebase-components 16.1.0,
# the version ML Kit pulls in, keeps the classes without their constructors.
# This is the line its newer releases ship. ReleaseKeepRulesTest pins it
-keep class * implements com.google.firebase.components.ComponentRegistrar { void <init>(); }

# Shrink only. With optimization or obfuscation on, R8 rewrites line numbers
# into positions only its mapping file can read back, and nothing archives one
-dontobfuscate
-dontoptimize
-keepattributes SourceFile,LineNumberTable
