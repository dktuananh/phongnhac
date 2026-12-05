# JNA + binding UniFFI được gọi qua reflection/native — không được để R8 đổi tên/xoá.
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { public *; }
-keep class dev.musicapp.core.** { *; }
-dontwarn java.awt.**
