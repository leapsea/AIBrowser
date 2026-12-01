# Web automation exposes no Java object through addJavascriptInterface.
# ModelRuntime implementations can be replaced by explicit construction in AppGraph.

# Room derives generated implementation names and creates them reflectively. R8 full mode keeps
# the subclass name via Room's consumer rule but may still remove its otherwise-unreferenced public
# constructor; WorkManager then crashes while publishing its startup provider in the default process.
-keepclassmembers class * extends androidx.room.RoomDatabase {
    public <init>();
}

# ML Kit discovers these registrars by their manifest-declared class names. R8 full mode can keep
# the classes while removing their otherwise-unreferenced public constructors, causing startup to
# fail in MlKitInitProvider before BrowserActivity is created.
-keep class com.google.mlkit.common.internal.CommonComponentRegistrar {
    public <init>();
}
-keep class com.google.mlkit.nl.translate.NaturalLanguageTranslateRegistrar {
    public <init>();
}
-keep class com.google.mlkit.nl.languageid.bundled.internal.ThickLanguageIdRegistrar {
    public <init>();
}
# 扫码进程的条码识别同样通过 manifest 声明的 registrar 反射创建。
-keep class com.google.mlkit.vision.barcode.internal.BarcodeRegistrar {
    public <init>();
}
-keep class com.google.mlkit.vision.common.internal.VisionCommonRegistrar {
    public <init>();
}
