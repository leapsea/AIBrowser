package com.leapsea.aibrowser.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 校验 ML Kit 的初始化入口：翻译进程由 provider 初始化，扫码进程在扫码页内自行初始化；
 * 不在 Application 中对所有进程统一初始化。
 */
class MlKitProcessInitializationContractTest {
    @Test
    /**
     * Provider 与非导出 Service 同处独立翻译进程，翻译服务启动即可使用 ML Kit。
     */
    fun `ml kit provider initializes the translation process`() {
        val manifest = resource("AndroidManifest.xml").readText()
        val providerStart = manifest.indexOf(
            "android:name=\"com.google.mlkit.common.internal.MlKitInitProvider\"",
        )
        val providerEnd = manifest.indexOf("/>", startIndex = providerStart)
        val provider = manifest.substring(providerStart, providerEnd)

        assertTrue(provider.contains("android:process=\":translation\""))
        val serviceStart = manifest.indexOf("android:name=\".service.TranslationProcessService\"")
        val serviceEnd = manifest.indexOf("/>", startIndex = serviceStart)
        val service = manifest.substring(serviceStart, serviceEnd)
        assertTrue(service.contains("android:exported=\"false\""))
        assertTrue(service.contains("android:process=\":translation\""))
    }

    @Test
    /**
     * 扫码页与结果页在独立 :scan 进程，ML Kit 条码识别在该进程首次使用时自行初始化。
     */
    fun `scan pages run in their own process and initialize ml kit on demand`() {
        val manifest = resource("AndroidManifest.xml").readText()
        listOf(".ui.scan.ScanActivity", ".ui.scan.ScanResultActivity").forEach { name ->
            val start = manifest.indexOf("android:name=\"$name\"")
            val activity = manifest.substring(start, manifest.indexOf("/>", startIndex = start))
            assertTrue(name, activity.contains("android:process=\":scan\""))
        }
        val scanner = resource("java/com/leapsea/aibrowser/ui/scan/MlKitBarcodeFrameScanner.kt").readText()
        assertTrue(scanner.contains("MlKitContext.initializeIfNeeded(context.applicationContext)"))
    }

    @Test
    /**
     * 应用层不应在每个进程手动调用初始化；避免重复启动与资源抖动。
     */
    fun `application does not manually initialize ml kit in every process`() {
        val application = resource(
            "java/com/leapsea/aibrowser/AIBrowserApplication.kt",
        ).readText()

        assertFalse(application.contains("MlKit.initialize"))
    }

    @Test
    /**
     * 混淆规则需保留 ML Kit registrar 的可达性，避免 Release 下无法反射创建。
     */
    fun `release keeps manifest discovered ml kit registrars constructible`() {
        val rules = appFile("proguard-rules.pro").readText()

        assertTrue(rules.contains("-keep class com.google.mlkit.common.internal.CommonComponentRegistrar"))
        assertTrue(rules.contains("-keep class com.google.mlkit.nl.translate.NaturalLanguageTranslateRegistrar"))
        assertTrue(rules.contains("ThickLanguageIdRegistrar"))
        assertTrue(rules.contains("-keep class com.google.mlkit.vision.barcode.internal.BarcodeRegistrar"))
        assertTrue(rules.contains("-keep class com.google.mlkit.vision.common.internal.VisionCommonRegistrar"))
        assertTrue(rules.contains("public <init>();"))
    }

    private fun resource(path: String): File =
        listOf(File("src/main/$path"), File("app/src/main/$path")).firstOrNull(File::isFile)
            ?: error("Missing resource: $path")

    private fun appFile(path: String): File =
        listOf(File(path), File("app/$path")).firstOrNull(File::isFile)
            ?: error("Missing app file: $path")
}
