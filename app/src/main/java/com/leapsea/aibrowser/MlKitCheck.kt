package com.leapsea.aibrowser

import com.google.mlkit.common.MlKit
import android.content.Context

/**
 * 封装 ML Kit 的进程级初始化入口。
 *
 * AndroidManifest 中仅注册 provider 的方式会在该进程启动时触发初始化，
 * 但在某些测试场景需要明确验证启动路径是否真正按进程策略生效。
 * 该类仅保留最小调用，不承担能力检测、错误吞吐或重试。
 */
class MlKitCheck {
    /**
     * 在指定上下文内触发 ML Kit 初始化。
     *
     * 方法必须使用宿主进程/浏览器进程同一上下文入口，
     * 避免在 Web 进程重复执行初始化逻辑。
     */
    fun check(context: Context) {
        MlKit.initialize(context)
    }
}
