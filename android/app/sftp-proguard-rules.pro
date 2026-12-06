# JSch resolves these classes by configured name. Match the explicit allowlist
# in newSession() and its JCE primitives, rather than keeping the SSH library.
-keep,allowoptimization class com.jcraft.jsch.DHEC256 { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.DHG14256 { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.UserAuthNone { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.UserAuthPassword { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.jce.ECDHN { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.jce.DH { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.jce.Random { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.jce.SHA256 { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.jce.SignatureECDSA256 { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.jce.SignatureRSASHA256 { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.jce.SignatureRSASHA512 { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.jce.AES128GCM { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.jce.AES256GCM { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.jce.HMACSHA256 { <init>(); }
-keep,allowoptimization class com.jcraft.jsch.jce.HMACSHA512 { <init>(); }

# The multi-release JAR has optional Bouncy Castle and Java GSS adapters. This
# client never enables them; Android has neither the optional provider JAR nor
# the standard Java Kerberos API.
-dontwarn org.bouncycastle.**
-dontwarn org.ietf.jgss.**
