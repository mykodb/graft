package cn.mykodb.graft.computer

import com.mojang.serialization.Codec
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.IntTag
import net.minecraft.nbt.ListTag
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput

/**
 * 定长物品槽的存档/读档。
 *
 * **为什么要这个工具**：`ItemStack` 列表存不了 air，所以空槽必须跳过。
 * 一旦存盘"跳空槽"、读档"按顺序回填"，中间只要有一个空槽，后面的物品就整体前移
 * （表现：重启后硬盘/固件跑到别的槽）。所有定长槽容器都必须走这里，
 * 存盘时连同槽位号一起落盘，读档按槽位号精确放回。
 *
 * 旧存档没有槽位号列表时，退回按顺序读——那是历史错位的来源，救不回来，
 * 但至少不会再错。
 *
 * **规范（新增定长槽容器请遵守）**：
 * - 一律用本工具读写，不要手写 `for (item in items) if (!item.isEmpty) list.add(item)`。
 * - `BlockEntity` 用 [write] / [load]；方块物品的 `CUSTOM_DATA` 用 [writeRaw] / [readRaw]。
 * - 槽位号键固定为 `<key>_slots`，与物品列表 `<key>` 等长。
 * - 有断言测试兜底：`SlottedItemsStorageTest` 会扫源码，发现手写跳空槽写法就失败。
 */
object SlottedItems {

    /** 槽位号列表的键名后缀：`<key>` + `_slots`（如 `modules_slots`）。 */
    const val SLOTS_KEY = "slots"

    /**
     * 历史键名。电脑的模块槽最初写成 `module_slots`（单数），已存在存档里，
     * 读的时候两个名字都认，写只用新名字。
     */
    private val LEGACY_KEYS = mapOf("modules_slots" to "module_slots")

    /**
     * 把一个定长槽容器写进 `output`。
     *
     * 写两个等长列表：`<key>`（非空物品，顺序与 `<key>_slots` 对应）
     * 和 `<key>_slots`（每件物品的真实槽位号）。
     */
    fun write(output: ValueOutput, key: String, items: List<ItemStack>) {
        val list = output.list(key, ItemStack.CODEC)
        val slots = output.list("${key}_$SLOTS_KEY", Codec.INT)
        items.forEachIndexed { index, item ->
            if (item.isEmpty) return@forEachIndexed
            list.add(item)
            slots.add(index)
        }
    }

    /**
     * 把 `input` 里的物品读回 [container]（长度 = 槽位数）。
     *
     * 新格式按 `<key>_slots` 给出的槽位精确放回；没有该表时（旧存档）
     * 退回按顺序填 [0, 1, 2, …]。
     */
    fun load(input: ValueInput, key: String, container: List<ItemStack>, setter: (Int, ItemStack) -> Unit) {
        val slotsKey = "${key}_$SLOTS_KEY"
        val legacy = LEGACY_KEYS[slotsKey]
        val slotList = input.listOrEmpty(slotsKey, Codec.INT).toList()
            .ifEmpty { legacy?.let { input.listOrEmpty(it, Codec.INT).toList() } ?: emptyList() }
        var index = 0
        for (item in input.listOrEmpty(key, ItemStack.CODEC)) {
            if (index >= container.size) break
            val slot = slotList.getOrNull(index)?.takeIf { it in container.indices } ?: index
            setter(slot, item.copy())
            index++
        }
    }

    /**
     * 方块的物品形态（`CUSTOM_DATA` 里的原始 NBT）用同一套格式。
     * 把 `stacks` 编码成 `tag` 的 `<key>` + `<key>_slots` 两个列表。
     */
    fun writeRaw(tag: CompoundTag, key: String, stacks: List<ItemStack>) {
        val list = ListTag()
        val slots = ListTag()
        stacks.forEachIndexed { index, stack ->
            if (stack.isEmpty) return@forEachIndexed
            ItemStack.CODEC
                .encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, stack)
                .result()
                .orElse(null)
                ?.let {
                    list.addAndUnwrap(it)
                    slots.add(IntTag.valueOf(index))
                }
        }
        tag.put(key, list)
        tag.put("${key}_$SLOTS_KEY", slots)
    }

    /**
     * [writeRaw] 的逆操作：把 `tag` 里的物品读出来。
     * 没有槽位号列表的旧物品按顺序读。
     */
    fun readRaw(tag: CompoundTag, key: String, slotCount: Int): List<Pair<Int, ItemStack>> {
        val list = tag.getListOrEmpty(key)
        if (list.isEmpty) return emptyList()
        val slotsKey = "${key}_$SLOTS_KEY"
        val slotList = tag.getListOrEmpty(slotsKey).takeUnless { it.isEmpty }
            ?: LEGACY_KEYS[slotsKey]?.let { tag.getListOrEmpty(it) }
            ?: ListTag()
        val out = ArrayList<Pair<Int, ItemStack>>(list.size)
        for (index in 0 until minOf(list.size, slotCount)) {
            ItemStack.CODEC
                .parse(net.minecraft.nbt.NbtOps.INSTANCE, list.getCompoundOrEmpty(index))
                .result()
                .orElse(null)
                ?.let { stack ->
                    val slot = slotList.getIntOr(index, index).takeIf { it in 0 until slotCount } ?: index
                    out.add(slot to stack)
                }
        }
        return out
    }
}