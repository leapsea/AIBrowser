package com.leapsea.aibrowser.domain.bottomsheet

/**
 * 底部弹框的应用级外缘偏好，不随 Tab、分组或自动化任务复制。
 * 兼容旧安装时缺失键仍默认贴边，显式保存的 false 必须由仓储原样保留。
 */
data class BottomSheetPresentationSettings(
    val edgeToEdge: Boolean = true,
)

interface BottomSheetPresentationSettingsRepository {
    fun load(): BottomSheetPresentationSettings

    fun save(settings: BottomSheetPresentationSettings)
}
