package com.leapsea.aibrowser.domain.webmedia

import com.leapsea.aibrowser.domain.navigation.ActivityResultRequestGate
import org.junit.Assert.*
import org.junit.Test

/** 真实状态机执行交错事件，不能以源码含 grant/deny 字样代替授权验证。 */
class WebMediaPermissionSessionTest {
    @Test fun `old runtime result cannot approve replacement awaiting site consent`() {
        val session = WebMediaPermissionSession(ActivityResultRequestGate())
        val first = session.begin()
        assertTrue(session.confirmSite(first))
        assertTrue(session.beginRuntime(first))
        // A 已打开系统弹框，B 此时只进入网页来源确认，尚未得到用户同意。
        val replacement = session.begin()
        // A 的系统授权结果只消费 A 的身份，不能为 B 补齐网站确认。
        assertNull(session.completeRuntime())
        assertFalse(session.canGrant(replacement))
        // 原网站弹框的迟到按钮也不能重新成为当前请求。
        assertFalse(session.confirmSite(first))
    }

    @Test fun `cancelled request keeps runtime slot until old result arrives`() {
        val session = WebMediaPermissionSession(ActivityResultRequestGate())
        val first = session.begin()
        session.confirmSite(first)
        session.beginRuntime(first)
        // 页面导航撤销请求，不等于撤销已经发出的系统权限界面。
        session.finish(first)
        val second = session.begin()
        session.confirmSite(second)
        // 即使 B 已同意网站授权，仍须等待 A 的系统结果槽位释放。
        assertFalse(session.beginRuntime(second))
        assertNull(session.completeRuntime())
        assertTrue(session.beginRuntime(second))
        assertEquals(second, session.completeRuntime())
        assertNull(session.completeRuntime())
    }

    @Test fun `recreated coordinator cannot inherit site consent`() {
        val gate = ActivityResultRequestGate()
        val original = WebMediaPermissionSession(gate)
        val first = original.begin()
        original.confirmSite(first)
        original.beginRuntime(first)
        original.finish(first)
        // 同一 ViewModel 的槽位进入新控制器，旧平台结果不会变成新网站确认。
        val recreated = WebMediaPermissionSession(gate)
        // 控制器重新创建时来源同意从零开始，只有系统结果身份跨配置保留。
        val second = recreated.begin()
        assertNull(recreated.completeRuntime())
        assertFalse(recreated.canGrant(second))
    }

    @Test fun `runtime requires site confirmation and launch failure permits retry`() {
        val session = WebMediaPermissionSession(ActivityResultRequestGate())
        val request = session.begin()
        // 宿主不能跳过网站确认，直接申请应用权限作为隐式许可。
        assertFalse(session.beginRuntime(request))
        assertFalse(session.canGrant(request))
        session.confirmSite(request)
        assertTrue(session.beginRuntime(request))
        // 模拟 launcher 同步抛错，此时允许同一请求重新发起系统申请。
        session.runtimeLaunchFailed(request)
        assertTrue(session.beginRuntime(request))
        assertEquals(request, session.completeRuntime())
        assertTrue(session.canGrant(request))
        // 已结束的请求没有可再次使用的站点许可。
        session.finish(request)
        assertFalse(session.canGrant(request))
    }
}
