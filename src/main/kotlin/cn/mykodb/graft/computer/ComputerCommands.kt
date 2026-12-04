package cn.mykodb.graft.computer

import cn.mykodb.graft.computer.drive.DriveRepository
import cn.mykodb.graft.computer.rtg.RtgBlockEntity
import cn.mykodb.graft.computer.drive.WriteResult
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.CommandContext
import net.minecraft.commands.CommandSourceStack
import net.minecraft.commands.Commands
import net.minecraft.commands.arguments.blocks.BlockStateArgument
import net.minecraft.network.chat.Component
import net.minecraft.world.phys.BlockHitResult
import net.neoforged.neoforge.event.RegisterCommandsEvent

/**
 * 开发/管理命令。目标方块 = 玩家准星 6 格内命中的计算机。
 */
object ComputerCommands {

    fun register(event: RegisterCommandsEvent) {
        event.dispatcher.register(
            Commands.literal("graft")
                .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
                .then(
                    Commands.literal("cable")
                        .then(
                            Commands.literal("near").executes { ctx ->
                                val player = ctx.source.playerOrException
                                val origin = player.blockPosition()
                                val found = mutableListOf<String>()
                                for (pos in net.minecraft.core.BlockPos.betweenClosed(
                                    origin.offset(-6, -3, -6),
                                    origin.offset(6, 3, 6),
                                )) {
                                    val be = ctx.source.level.getBlockEntity(pos)
                                        as? cn.mykodb.graft.computer.cable.CableBlockEntity
                                        ?: continue
                                    val lanes = be.laneList().joinToString(",") { it.key }
                                    val arms = be.laneList().joinToString("; ") { lane ->
                                        val dirs = net.minecraft.core.Direction.entries
                                            .filter { be.hasArm(lane, it) }
                                            .joinToString(",") { it.name.lowercase() }
                                        "${lane.key}=[$dirs]"
                                    }
                                    found += "${pos.toShortString()} lanes=[$lanes] $arms"
                                }
                                if (found.isEmpty()) {
                                    ok(ctx, "附近没有线缆方块实体")
                                } else {
                                    found.forEach { ctx.source.sendSuccess({ Component.literal(it) }, false) }
                                    found.size
                                }
                            },
                        )
                        .then(
                            Commands.literal("camo")
                                .then(
                                    Commands.literal("clear").executes { ctx ->
                                        val be = cableTarget(ctx) ?: return@executes fail(ctx, "看准线缆再执行")
                                        be.setCamouflage(null)
                                        ok(ctx, "已清除伪装")
                                    },
                                )
                                .then(
                                    Commands.argument("block", BlockStateArgument.block(event.buildContext))
                                        .executes { ctx ->
                                            val be = cableTarget(ctx) ?: return@executes fail(ctx, "看准线缆再执行")
                                            val state = BlockStateArgument.getBlock(ctx, "block").state
                                            be.setCamouflage(state)
                                            ok(ctx, "伪装为 ${state.block.name.string}")
                                        },
                                ),
                        )
                        .then(
                            Commands.literal("links").executes { ctx ->
                                val player = ctx.source.playerOrException
                                val hit = player.pick(6.0, 1f, false) as? BlockHitResult
                                    ?: return@executes fail(ctx, "没有命中方块")
                                val level = ctx.source.level
                                val node = level.getBlockEntity(hit.blockPos)
                                    as? cn.mykodb.graft.computer.cable.CableBlockEntity
                                    ?: return@executes fail(ctx, "命中的不是线缆")
                                var printed = 0
                                for (lane in node.laneList()) {
                                    for (direction in net.minecraft.core.Direction.entries) {
                                        if (!node.hasArm(lane, direction)) continue
                                        val machinePos = hit.blockPos.relative(direction)
                                        if (!level.isLoaded(machinePos)) continue
                                        if (level.getBlockState(machinePos).block is cn.mykodb.graft.computer.cable.CableBlock) continue
                                        if (!cn.mykodb.graft.computer.cable.CablePort.supports(level, machinePos, lane, direction.opposite)) continue
                                        ok(
                                            ctx,
                                            "${lane.key}: 机器 ${machinePos.toShortString()} 面=${direction.opposite.name.lowercase()}",
                                        )
                                        printed++
                                    }
                                }
                                if (printed == 0) ok(ctx, "这个线缆节点没有连接到机器")
                                printed
                            },
                        )
                        .then(
                            Commands.literal("net").executes { ctx ->
                                val player = ctx.source.playerOrException
                                val hit = player.pick(6.0, 1f, false) as? BlockHitResult
                                    ?: return@executes fail(ctx, "没有命中方块")
                                val node = ctx.source.level.getBlockEntity(hit.blockPos)
                                    as? cn.mykodb.graft.computer.cable.CableBlockEntity
                                    ?: return@executes fail(ctx, "命中的不是线缆")
                                val level = ctx.source.level
                                for (lane in node.laneList()) {
                                    val network = cn.mykodb.graft.computer.cable.CableNetworks
                                        .networkOf(level, hit.blockPos, lane)
                                    ok(ctx, "${lane.key}: ${network?.members?.size ?: 0} 个节点连通")
                                }
                                node.laneList().size
                            },
                        )
                        .then(
                            Commands.literal("dump").executes { ctx ->
                                val player = ctx.source.playerOrException
                                val hit = player.pick(6.0, 1f, false) as? BlockHitResult
                                    ?: return@executes fail(ctx, "没有命中方块")
                                val be = ctx.source.level.getBlockEntity(hit.blockPos)
                                    as? cn.mykodb.graft.computer.cable.CableBlockEntity
                                    ?: return@executes fail(ctx, "命中的不是线缆")
                                val lanes = be.laneList().joinToString(",") { it.key }
                                val arms = be.laneList().joinToString("; ") { lane ->
                                    val dirs = net.minecraft.core.Direction.entries
                                        .filter { be.hasArm(lane, it) }
                                        .joinToString(",") { it.name.lowercase() }
                                    "${lane.key}=[$dirs]"
                                }
                                ok(ctx, "pos=${hit.blockPos} lanes=[$lanes] arms=$arms")
                            },
                        ),
                )
                .then(
                    Commands.literal("computer")
                        .then(
                            Commands.literal("power")
                                .then(
                                    Commands.argument("amount", IntegerArgumentType.integer(0))
                                        .executes { ctx ->
                                            val be = target(ctx) ?: return@executes fail(ctx, "看准一台计算机再执行")
                                            be.setPower(IntegerArgumentType.getInteger(ctx, "amount"))
                                            ok(ctx, "电量设为 ${be.power()} FE")
                                            1
                                        },
                                ),
                        )
                        .then(
                            Commands.literal("status").executes { ctx ->
                                val be = target(ctx) ?: return@executes fail(ctx, "看准一台计算机再执行")
                                val usage = be.driveUsage()
                                ok(
                                    ctx,
                                    "status=${be.status} power=${be.power()} drive=${be.activeDrive()} " +
                                        "used=${usage?.usedBytes ?: 0}/${usage?.capacityBytes ?: 0}",
                                )
                                1
                            },
                        ),
                )
                .then(
                    Commands.literal("rtg")
                        .then(
                            Commands.literal("age")
                                .then(
                                    Commands.argument("years", IntegerArgumentType.integer(0))
                                        .executes { ctx ->
                                            val be = rtgTarget(ctx) ?: return@executes fail(ctx, "看准一块 RTG 再执行")
                                            val years = IntegerArgumentType.getInteger(ctx, "years")
                                            be.setAgeYears(years.toLong())
                                            ok(ctx, "RTG 年龄设为 $years 年（约 ${"%.1f".format(be.percent())}%）")
                                            1
                                        },
                                ),
                        )
                        .then(
                            Commands.literal("info").executes { ctx ->
                                val be = rtgTarget(ctx) ?: return@executes fail(ctx, "看准一块 RTG 再执行")
                                ok(
                                    ctx,
                                    "RTG ${"%.1f".format(be.percent())}% · ${"%.3f".format(be.outputPerTick())} FE/t · " +
                                        "${"%.1f".format(be.ageYears())} 年",
                                )
                                1
                            },
                        ),
                )
                .then(
                    Commands.literal("drive")
                        .then(
                            Commands.literal("list").executes { ctx ->
                                val be = target(ctx) ?: return@executes fail(ctx, "看准一台计算机再执行")
                                val files = be.programFiles()
                                val usage = be.driveUsage()
                                ok(ctx, "files=${files.joinToString(",")} used=${usage?.usedBytes ?: 0}/${usage?.capacityBytes ?: 0}")
                                1
                            },
                        )
                        .then(
                            Commands.literal("write")
                                .then(
                                    Commands.argument("path", StringArgumentType.string())
                                        .then(
                                            Commands.argument("text", StringArgumentType.greedyString())
                                                .executes { ctx ->
                                                    val be = target(ctx) ?: return@executes fail(ctx, "看准一台计算机再执行")
                                                    val store = DriveRepository.store() ?: return@executes fail(ctx, "仓库未初始化")
                                                    val drive = be.activeDrive() ?: return@executes fail(ctx, "没有盘")
                                                    val path = StringArgumentType.getString(ctx, "path")
                                                    val text = StringArgumentType.getString(ctx, "text")
                                                    when (store.write(drive, be.activeTier(), path, text)) {
                                                        WriteResult.OK -> {
                                                            be.reloadProgram()
                                                            ok(ctx, "已写入 $path")
                                                            1
                                                        }
                                                        else -> fail(ctx, "写入失败：${store.write(drive, be.activeTier(), path, text)}")
                                                    }
                                                },
                                        ),
                                ),
                        )
                        .then(
                            Commands.literal("format").executes { ctx ->
                                val be = target(ctx) ?: return@executes fail(ctx, "看准一台计算机再执行")
                                val store = DriveRepository.store() ?: return@executes fail(ctx, "仓库未初始化")
                                val drive = be.activeDrive() ?: return@executes fail(ctx, "没有盘")
                                store.format(drive)
                                be.reloadProgram()
                                ok(ctx, "已格式化")
                                1
                            },
                        )
                        .then(
                            Commands.literal("eject").executes { ctx ->
                                val be = target(ctx) ?: return@executes fail(ctx, "看准一台计算机再执行")
                                be.ejectDrive(ctx.source.playerOrException)
                                ok(ctx, "已拔盘")
                                1
                            },
                        ),
                ),
        )
    }

    private fun cableTarget(ctx: CommandContext<CommandSourceStack>): cn.mykodb.graft.computer.cable.CableBlockEntity? {
        val player = ctx.source.playerOrException
        val hit = player.pick(6.0, 0f, false) as? BlockHitResult ?: return null
        return ctx.source.level.getBlockEntity(hit.blockPos) as? cn.mykodb.graft.computer.cable.CableBlockEntity
    }

    private fun rtgTarget(ctx: CommandContext<CommandSourceStack>): RtgBlockEntity? {
        val player = ctx.source.playerOrException
        val hit = player.pick(6.0, 0f, false) as? BlockHitResult ?: return null
        return ctx.source.level.getBlockEntity(hit.blockPos) as? RtgBlockEntity
    }

    private fun target(ctx: CommandContext<CommandSourceStack>): ComputerBlockEntity? {
        val player = ctx.source.playerOrException
        val hit = player.pick(6.0, 0f, false) as? BlockHitResult ?: return null
        return ctx.source.level.getBlockEntity(hit.blockPos) as? ComputerBlockEntity
    }

    private fun ok(ctx: CommandContext<CommandSourceStack>, message: String): Int {
        ctx.source.sendSuccess({ Component.literal(message) }, false)
        return 1
    }

    private fun fail(ctx: CommandContext<CommandSourceStack>, message: String): Int {
        ctx.source.sendFailure(Component.literal(message))
        return 0
    }
}