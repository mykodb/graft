package cn.mykodb.graft.client

import org.lwjgl.openal.ALC10
import java.util.concurrent.locks.LockSupport
import kotlin.math.pow

/**
 * 客户端音符序列调度：按绝对时间（纳秒）逐个触发 [ToneSynth]。
 *
 * 用独立 daemon 线程 + parkNanos 精确等待，精度约 1ms——比"每 tick 发一个音"高两个数量级。
 * OpenAL 的上下文是线程局部的，所以线程里要先 alcMakeContextCurrent。
 */
object ToneSequencer {

    @Volatile
    private var broken = false

    fun play(
        x: Double,
        y: Double,
        z: Double,
        notes: List<IntArray>,
        volume: Float,
        cues: List<Array<Any>> = emptyList(),
    ) {
        if (broken || (notes.isEmpty() && cues.isEmpty())) return
        val context = runCatching { ALC10.alcGetCurrentContext() }.getOrNull()
        if (context == null || context == 0L) return

        val thread = Thread({
            runCatching { ALC10.alcMakeContextCurrent(context) }
            val start = System.nanoTime()
            // 音符和音效事件按开始时间合并排序
            data class Event(val atMs: Int, val run: () -> Unit)
            val events = ArrayList<Event>(notes.size + cues.size)
            for (note in notes) events.add(Event(note[0]) {
                // freq=0 是休止；噪声（wave=4）不需要频率
                val freq = note[2]
                if (freq > 0 || note[3] == 4) {
                    val gain = volume * (note[4].coerceIn(0, 100) / 100f)
                    val hz = if (freq <= 0) 440f else freq.toFloat()
                    ToneSynth.play(x, y, z, hz, note[1], gain, note[3], ToneSynth.envelope(note[5]))
                }
            })
            for (cue in cues) events.add(Event(cue[0] as Int) {
                playSoundCue(cue, x, y, z, volume)   // 序列音量也要乘上
            })
            events.sortBy { it.atMs }
            for (event in events) {
                val due = start + event.atMs * 1_000_000L
                val wait = due - System.nanoTime()
                if (wait > 0) LockSupport.parkNanos(wait)
                event.run()
            }
        }, "graft-sequencer")
        thread.isDaemon = true
        thread.start()
    }

    /** 原版/模组音效：必须回客户端主线程调用 SoundManager。 */
    private fun playSoundCue(cue: Array<Any>, x: Double, y: Double, z: Double, base: Float) {
        val volume = base * ((cue[1] as Int).coerceIn(0, 100)) / 100f
        val pitch = ((cue[2] as Int).coerceIn(1, 400)) / 100f
        val id = cue[3] as String
        val key = runCatching { net.minecraft.resources.Identifier.tryParse(id) }.getOrNull() ?: return
        val sound = net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.get(key).orElse(null) ?: return
        net.minecraft.client.Minecraft.getInstance().execute {
            runCatching {
                net.minecraft.client.Minecraft.getInstance().soundManager.play(
                    net.minecraft.client.resources.sounds.SimpleSoundInstance(
                        sound.value(),
                        net.minecraft.sounds.SoundSource.BLOCKS,
                        volume,
                        pitch,
                        net.minecraft.util.RandomSource.create(),
                        x, y, z,
                    ),
                )
            }
        }
    }
}
