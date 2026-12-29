# SMBJ/NTLM and BC register implementations by class name.
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.jce.provider.** { *; }
-keep class com.hierynomus.** { *; }
-dontwarn org.ietf.jgss.**
-dontwarn javax.security.auth.kerberos.**
-dontwarn javax.naming.**
-dontwarn java.lang.management.**
-dontwarn org.slf4j.impl.**
-dontwarn java.beans.**
-dontwarn java.awt.**
-dontwarn org.bouncycastle.jsse.**
-dontwarn javax.security.auth.login.**
# SMBJ uses MBassador annotations but does not use its optional Java EE expression language.
-dontwarn javax.el.**
-keep class net.engio.mbassy.** { *; }
-keep class com.example.worker.PhotoSyncWorker { *; }
