# Keep BouncyCastle provider classes loaded dynamically by JCA/SSHJ
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# Keep SSHJ algorithms and factories instantiated via reflection
-keep class net.schmizz.sshj.** { *; }
-keep class com.hierynomus.sshj.** { *; }
-dontwarn net.schmizz.sshj.**
-dontwarn com.hierynomus.sshj.**
