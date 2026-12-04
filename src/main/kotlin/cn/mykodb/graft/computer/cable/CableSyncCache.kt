package cn.mykodb.graft.computer.cable

import net.minecraft.core.BlockPos
import java.util.concurrent.ConcurrentHashMap

/**
 * 客户端缓存：同步包可能比方块实体先到（方块包和 BE 包是两条路径）。
 * 先按位置存下来，等客户端 BE 创建时再取用。
 */
object CableSyncCache {

    private val pending = ConcurrentHashMap<BlockPos, CableSyncPayload>()

    fun put(payload: CableSyncPayload) {
        if (pending.size > 512) pending.clear()
        pending[payload.pos.immutable()] = payload
    }

    fun clear() = pending.clear()

    fun take(pos: BlockPos): CableSyncPayload? = pending.remove(pos.immutable())
}
