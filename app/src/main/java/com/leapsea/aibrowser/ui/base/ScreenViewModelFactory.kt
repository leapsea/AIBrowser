package com.leapsea.aibrowser.ui.base

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider

/**
 * 屏幕级 ViewModel 的轻量组合工厂。
 *
 * 依赖仍由 AppGraph 在 Activity 组合，ViewModel 只接收领域接口或稳定客户端；
 * 工厂不保存 Context，也不使用反射构造未声明的屏幕对象。
 */
class ScreenViewModelFactory<VM : ViewModel>(
    private val creator: () -> VM,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        val instance = creator()
        require(modelClass.isInstance(instance)) {
            "ViewModel factory created ${instance::class.java.name} for ${modelClass.name}"
        }
        return instance as T
    }
}
