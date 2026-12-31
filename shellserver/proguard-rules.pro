-keep class com.jemcik.jemrec.shell.Main {
    public static void main(java.lang.String[]);
}

-renamesourcefileattribute SourceFile
-allowaccessmodification
-overloadaggressively
-repackageclasses 'o'
-obfuscationdictionary ../app/proguard-dict.txt
-classobfuscationdictionary ../app/proguard-dict.txt
-packageobfuscationdictionary ../app/proguard-dict.txt

-dontwarn android.**
-dontwarn java.**
-dontwarn javax.**
-dontwarn dalvik.**
