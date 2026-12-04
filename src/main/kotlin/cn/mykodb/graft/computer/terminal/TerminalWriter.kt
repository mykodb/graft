package cn.mykodb.graft.computer.terminal

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantLock

/**
 * 把终端解析搬到独立线程：主线程只入队，不再被大突发阻塞。
 *
 * - [write] 只是入队，立即返回；
 * - 后台线程（daemon）按块解析，拿 [lock] 保护网格；
 * - 主线程读状态（渲染）用 [withLock]，最多等一个块的时间；
 * - [busy] 表示还有积压，宿主可以据此做"帧粘滞"（不把半帧推给客户端）。
 */
class TerminalWriter(
    private val terminal: AnsiTerminal,
    private val name: String = "graft-terminal",
    /** 空闲多久后自动退出线程；<=0 表示常驻。下次写入会重建。 */
    private val idleExitNanos: Long = DEFAULT_IDLE_EXIT_NANOS,
) {

    /** 阻塞队列：空闲时线程真正睡下去，不做 0.5ms 轮询。 */
    private val queue = LinkedBlockingQueue<String>()
    private val busy = AtomicBoolean(false)
    /** 公平锁：解析线程连续持锁时，主线程不会被饿死（synchronized 不保证 FIFO）。 */
    private val lock = ReentrantLock(true)

    @Volatile
    private var running = true

    /** 每解析完一片（锁已释放）回调一次：宿主用来把应答写回程序，避免持锁阻塞。 */
    @Volatile
    var afterSlice: (() -> Unit)? = null

    /** 解析出错时回调一次（默认吞掉，宿主可以接日志）。 */
    @Volatile
    var onError: ((Throwable) -> Unit)? = null

    private companion object {
        /** 默认空闲 60 秒退出。 */
        const val DEFAULT_IDLE_EXIT_NANOS = 60_000_000_000L

        /** 每次持锁解析的字符数：4K 约 0.7ms，主线程最多等这么久。 */
        const val SLICE_CHARS = 4096
    }

    /** 懒启动：从来没输出过的终端不会创建线程。 */
    private val startLock = Any()

    @Volatile
    private var thread: Thread? = null

    @Volatile
    private var stopped = false

    private fun ensureStarted() {
        if (thread != null || stopped) return
        synchronized(startLock) {
            if (thread != null || stopped) return
            val t = runCatching {
                Thread.ofVirtual().name(name).unstarted { loop() }
            }.getOrElse {
                Thread({ loop() }, name)
            }
            t.isDaemon = true
            thread = t
            t.start()
        }
    }

    fun write(text: String) {
        if (text.isEmpty() || stopped) return
        busy.set(true)
        queue.add(text)
        ensureStarted()
    }

    /** 还有没解析完的数据。 */
    fun busy(): Boolean = busy.get()

    fun <T> withLock(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    /** 等积压解析完（测试和"关屏前刷完"用）。 */
    fun flush(timeoutMs: Long = 1000) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (busy.get() && System.nanoTime() < end) LockSupport.parkNanos(200_000)
    }

    /** 丢弃积压（关机时用）。 */
    fun clear() {
        queue.clear()
        busy.set(false)
    }

    fun stop() {
        stopped = true
        running = false
        queue.clear()
        busy.set(false)
        thread?.interrupt()
    }

    private fun loop() {
        var idleSince = System.nanoTime()
        while (running) {
            val chunk = try {
                queue.poll(200, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                // stop() 会中断这里：干净退出，别再抛未捕获异常
                Thread.currentThread().interrupt()
                break
            }
            if (chunk == null) {
                busy.set(false)
                // 空闲太久就退出，防止"生命周期被绕过"的孤儿任务一直挂着线程。
                // 下次 write() 会自动重建，代价只是重新起一个虚拟线程。
                if (idleExitNanos > 0 && System.nanoTime() - idleSince > idleExitNanos) {
                    synchronized(startLock) {
                        if (queue.isEmpty() && thread === Thread.currentThread()) {
                            thread = null
                            return
                        }
                    }
                }
                continue
            }
            idleSince = System.nanoTime()
            // 大块切小片：每次持锁只解析一小段，主线程渲染最多等一片
            var offset = 0
            while (offset < chunk.length && running) {
                val end = minOf(chunk.length, offset + SLICE_CHARS)
                val part = if (offset == 0 && end == chunk.length) chunk else chunk.substring(offset, end)
                lock.lock()
                try {
                    terminal.write(part)
                } catch (t: Throwable) {
                    runCatching { onError?.invoke(t) }
                } finally {
                    lock.unlock()
                }
                offset = end
                runCatching { afterSlice?.invoke() }
            }
            runCatching { afterSlice?.invoke() }
        }
    }
}
