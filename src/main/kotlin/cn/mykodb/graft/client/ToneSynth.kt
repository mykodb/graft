package cn.mykodb.graft.client

import org.lwjgl.openal.AL10
import java.nio.IntBuffer
import java.nio.ShortBuffer

/**
 * 客户端实时合成：把频率/时长算成 PCM，用 OpenAL 播放。
 *
 * 不落盘、不走 MC 的声音管理器。源和缓冲都**复用**：初始化时建一个槽池
 * （source + buffer），播放时找空闲槽重填缓冲，避免高频创建/销毁。
 */
object ToneSynth {

    private const val SAMPLE_RATE = 44100
    private const val POOL = 32
    private const val MAX_MILLIS = 5000

    private class Slot {
        var source = 0
        var buffer = 0
        var until = 0L
        var startedAt = 0L
    }

    private var slots: Array<Slot>? = null
    private val noise = java.util.Random()

    private var scratch = ShortArray(SAMPLE_RATE * MAX_MILLIS / 1000)
    private var scratchView: ShortBuffer? = null

    @Volatile
    private var broken = false

    fun play(
        x: Double,
        y: Double,
        z: Double,
        freq: Float,
        millis: Int,
        volume: Float,
        wave: Int,
        env: FloatArray? = null,
    ) {
        if (broken || millis <= 0 || freq <= 0f || volume <= 0f) return
        // 跟随玩家的"方块 + 主音量"：和原版音效用同一套设置
        val playerVolume = runCatching {
            net.minecraft.client.Minecraft.getInstance().options
                .getFinalSoundSourceVolume(net.minecraft.sounds.SoundSource.BLOCKS)
        }.getOrDefault(1f)
        if (playerVolume <= 0f) return
        val finalVolume = volume * playerVolume
        val pool = slots ?: createPool() ?: return
        val now = System.nanoTime()
        // 先找空闲槽；全忙就抢最早开始的那个（合成器惯例）
        val slot = pool.firstOrNull { it.until <= now || state(it.source) != AL10.AL_PLAYING }
            ?: pool.minByOrNull { it.startedAt }
            ?: return
        try {
            val count = synth(freq, millis.coerceAtMost(MAX_MILLIS), wave, env)
            val view = scratchView ?: ShortBuffer.wrap(scratch).also { scratchView = it }
            view.clear()
            view.put(scratch, 0, count)
            view.flip()

            AL10.alSourceStop(slot.source)
            AL10.alBufferData(slot.buffer, AL10.AL_FORMAT_MONO16, view, SAMPLE_RATE)
            AL10.alSourcei(slot.source, AL10.AL_BUFFER, slot.buffer)
            AL10.alSourcef(slot.source, AL10.AL_GAIN, finalVolume.coerceIn(0f, 1f))
            AL10.alSource3f(slot.source, AL10.AL_POSITION, x.toFloat(), y.toFloat(), z.toFloat())
            AL10.alSourcei(slot.source, AL10.AL_LOOPING, AL10.AL_FALSE)
            AL10.alSourcePlay(slot.source)
            slot.startedAt = now
            slot.until = now + (millis + 20) * 1_000_000L
        } catch (t: Throwable) {
            broken = true
        }
    }

    /** 每客户端 tick 调用：把停下来的槽清干净（不重建，只停源）。 */
    fun tick() {
        val pool = slots ?: return
        val now = System.nanoTime()
        for (slot in pool) {
            if (slot.until > now) continue
            if (state(slot.source) == AL10.AL_PLAYING) {
                AL10.alSourceStop(slot.source)
            }
        }
    }

    private fun state(source: Int): Int = runCatching { AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE) }
        .getOrDefault(AL10.AL_STOPPED)

    private fun createPool(): Array<Slot>? = try {
        val sources = IntBuffer.allocate(POOL)
        AL10.alGenSources(sources)
        val pool = Array(POOL) {
            val slot = Slot()
            slot.source = sources.get(it)
            val buffers = IntBuffer.allocate(1)
            AL10.alGenBuffers(buffers)
            slot.buffer = buffers.get(0)
            slot
        }
        slots = pool
        pool
    } catch (t: Throwable) {
        broken = true
        null
    }

    /** ADSR：a 起音、d 衰减、s 持续电平、r 释放（都在音符总时长内）。 */
    private fun envelopeAt(t: Double, total: Double, env: FloatArray): Double {
        val a = env[0].toDouble()
        val d = env[1].toDouble()
        val s = env[2].toDouble()
        val r = env[3].toDouble()
        val releaseStart = (total - r).coerceAtLeast(a + d)
        return when {
            t < a -> t / a                            // 起音
            t < a + d -> 1.0 - (1.0 - s) * ((t - a) / d.coerceAtLeast(1e-4))   // 衰减
            t < releaseStart -> s                     // 持续
            else -> s * ((total - t) / r.coerceAtLeast(1e-4)).coerceIn(0.0, 1.0)  // 释放
        }
    }

    /** 合成到 scratch，返回样本数。 */
    /** 包络预设：起音、衰减、持续电平、释放（秒 / 0..1）。 */
    fun envelope(code: Int): FloatArray? = when (code) {
        1 -> floatArrayOf(0.002f, 0.08f, 0.0f, 0.02f)    // perc 打击
        2 -> floatArrayOf(0.005f, 0.15f, 0.3f, 0.12f)    // pluck 拨弦
        3 -> floatArrayOf(0.12f, 0.30f, 0.8f, 0.40f)     // pad 铺底
        4 -> floatArrayOf(0.010f, 0.00f, 1.0f, 0.05f)    // organ 持续
        else -> null                                      // 无包络：固定音量 + 淡入淡出
    }

    private fun synth(freq: Float, millis: Int, wave: Int, env: FloatArray?): Int {
        // scratch 是最大时长对应的容量，count 永远够写
        val count = (SAMPLE_RATE * millis / 1000).coerceIn(1, scratch.size)
        val step = freq / SAMPLE_RATE
        val fade = (SAMPLE_RATE / 200).coerceAtMost(count / 2)
        var phase = 0.0
        for (i in 0 until count) {
            val v = when (wave) {
                1 -> if (phase < 0.5) 1.0 else -1.0                                  // 方波
                2 -> 4.0 * kotlin.math.abs(phase - 0.5) - 1.0                        // 三角
                3 -> 2.0 * phase - 1.0                                               // 锯齿
                4 -> noise.nextDouble() * 2.0 - 1.0                                  // 白噪声
                else -> kotlin.math.sin(phase * 2 * Math.PI)                         // 正弦
            }
            var gain = 0.35
            if (env != null) {
                gain *= envelopeAt(i.toDouble() / SAMPLE_RATE, millis / 1000.0, env)
            } else {
                if (i < fade) gain *= i.toDouble() / fade
                if (i > count - fade) gain *= (count - i).toDouble() / fade
            }
            scratch[i] = (v * gain * Short.MAX_VALUE).toInt().toShort()
            phase += step
            if (phase >= 1.0) phase -= 1.0
        }
        return count
    }
}
