package com.leapsea.aibrowser.data.download.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class DownloadTaskSideEffectLocksTest {
    @Test
    fun `same task never has two concurrent lease holders under removal pressure`() {
        val active = AtomicInteger(0)
        val maximum = AtomicInteger(0)
        val failures = ConcurrentLinkedQueue<Throwable>()
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(12)

        // 高频获取/释放会反复触发引用归零和 map 移除，专门覆盖旧实现的 remove 竞态。
        // 12 个并发线程既包含等待者也包含刚释放后重入者，覆盖 Entry 替换窗口。
        repeat(12) {
            executor.submit {
                start.await()
                repeat(300) {
                    val lease = DownloadTaskSideEffectLocks.tryAcquire("same-task", 5)
                    var entered = false
                    try {
                        // active 是独立于被测锁的观测计数，任何值大于 1 都是互斥失效。
                        assertNotNull(lease)
                        val now = active.incrementAndGet()
                        entered = true
                        maximum.accumulateAndGet(now, ::maxOf)
                        if (now != 1) failures.add(AssertionError("同一任务出现并发 lease"))
                        Thread.yield()
                        // 主动让出 CPU 增大 unlock、引用递减与新 compute 交错的概率。
                    } catch (error: Throwable) {
                        failures.add(error)
                    } finally {
                        // 即使断言失败也对称释放 lease，避免一个发现掩盖后续竞态。
                        if (entered) active.decrementAndGet()
                        lease?.let(DownloadTaskSideEffectLocks::release)
                    }
                }
            }
        }
        start.countDown()
        executor.shutdown()

        // 所有等待者必须在有界时间结束，既验证互斥也验证引用计数未造成锁泄漏。
        // failures 使用并发队列，工作线程不会因首个异常而静默提前退出测试。
        assertEquals(true, executor.awaitTermination(30, TimeUnit.SECONDS))
        assertEquals(emptyList<Throwable>(), failures.toList())
        // 空失败队列比只检查 maximum 更能暴露获取超时、引用断言等非互斥故障。
        assertEquals(1, maximum.get())
        // maximum 恰为 1 同时证明测试确实至少进入过一次临界区。
    }
}
