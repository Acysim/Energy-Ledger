package com.energy.ledger.data

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ProcessTaskTest {
    @Test fun leavingTabDropsOnlyItsCollectorAndReturningTabSeesResult() = runBlocking {
        val app = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val reply = CompletableDeferred<String>()
            val task = ProcessTask<String>(app)
            val attached = CompletableDeferred<Unit>()
            val screen = launch {
                task.state.collect { if (it is TaskState.Running) attached.complete(Unit) }
            }
            assertEquals(TaskState.Idle, task.state.value)
            assertTrue(task.start("正在生成…") { reply.await() })
            withTimeout(5000) { attached.await() }
            screen.cancelAndJoin()
            assertEquals(TaskState.Running("正在生成…"), task.state.first())
            task.reset()
            assertFalse(task.start("再次点击") { "重复请求" })
            reply.complete("完成")
            val result = withTimeout(5000) { task.state.first { it is TaskState.Success } }
            assertEquals(TaskState.Success("完成"), result)
            assertEquals(result, task.state.first())
            task.reset()
            assertEquals(TaskState.Idle, task.state.first())
        } finally { app.cancel() }
    }

    @Test fun independentTasksSurviveFailureAndConcurrentTapsSubmitOnce() = runBlocking {
        val app = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val write = ProcessTask<Int>(app)
            val other = ProcessTask<Int>(app)
            val release = CompletableDeferred<Unit>()
            val calls = AtomicInteger()
            val accepted = List(48) {
                async(Dispatchers.Default) { write.start("入账") { release.await(); calls.incrementAndGet() } }
            }.awaitAll()
            assertEquals(1, accepted.count { it })
            other.start("解析") { throw IllegalArgumentException("活动已归档") }
            assertEquals(TaskState.Error("活动已归档"),
                withTimeout(5000) { other.state.first { it is TaskState.Error } })
            assertTrue(write.state.value is TaskState.Running)
            release.complete(Unit)
            assertEquals(TaskState.Success(1), withTimeout(5000) { write.state.first { it is TaskState.Success } })
            assertEquals(1, calls.get())
        } finally { app.cancel() }
    }
}
