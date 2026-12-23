package project.kompass.tweakskompass.util

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FrostedIceBlock
import org.bukkit.Bukkit
import org.bukkit.World
import org.bukkit.craftbukkit.CraftWorld
import org.bukkit.plugin.Plugin
import org.bukkit.scheduler.BukkitTask
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

object FrostWalkerUtil {

    private class MeltingIce(
        val worldUid: UUID,
        val packedPos: Long,
        var nextCrackTick: Int
    )

    // Main-thread reusable BlockPos instances (0 heap allocation during scanning)
    private val checkPos = BlockPos.MutableBlockPos()
    private val abovePos = BlockPos.MutableBlockPos()

    // Active melting queue + O(1) in-place refresh map (primitive bit-packed Longs; no Block/World refs)
    private val meltingEntries = ArrayDeque<MeltingIce>()
    private val trackedPositions = HashMap<UUID, HashMap<Long, MeltingIce>>()
    private var meltTask: BukkitTask? = null

    private val CIRCLE_OFFSETS: Array<IntArray> = Array(17) { radius ->
        if (radius <= 0) {
            IntArray(0)
        } else {
            val rSq = radius * radius
            val coords = ArrayList<Int>((radius * 2 + 1) * (radius * 2 + 1) * 2)
            for (dx in -radius..radius) {
                for (dz in -radius..radius) {
                    if (dx * dx + dz * dz <= rSq) {
                        coords.add(dx)
                        coords.add(dz)
                    }
                }
            }
            coords.toIntArray()
        }
    }

    private fun packCoords(x: Int, y: Int, z: Int): Long {
        return ((x.toLong() and 0x3FFFFFFL) shl 38) or
                ((z.toLong() and 0x3FFFFFFL) shl 12) or
                (y.toLong() and 0xFFFL)
    }

    private fun unpackX(packed: Long): Int = (packed shr 38).toInt()
    private fun unpackZ(packed: Long): Int = ((packed shl 26) shr 38).toInt()
    private fun unpackY(packed: Long): Int = ((packed shl 52) shr 52).toInt()

    fun hasPendingIce(): Boolean = meltingEntries.isNotEmpty()

    /**
     * Zero-allocation NMS freezing disk with O(1) in-place refresh for cracked frosted ice
     * and guaranteed day/night cracking & melting once players/boats move away.
     */
    fun freezeWaterAround(
        plugin: Plugin,
        world: World,
        centerX: Int,
        startY: Int,
        centerZ: Int,
        frostLevel: Int,
        maxDepth: Int
    ) {
        val radius = (2 + frostLevel).coerceIn(1, 16)
        val offsets = CIRCLE_OFFSETS[radius]
        val minY = (startY - maxDepth).coerceAtLeast(world.minHeight)
        val nmsLevel = (world as CraftWorld).handle
        val frostedIceState = Blocks.FROSTED_ICE.defaultBlockState()
        val rng = ThreadLocalRandom.current()
        val currentTick = Bukkit.getCurrentTick()
        val worldUid = world.uid
        val worldMap = trackedPositions.computeIfAbsent(worldUid) { HashMap() }

        var needsWorker = false
        var i = 0
        while (i < offsets.size) {
            val targetX = centerX + offsets[i]
            val targetZ = centerZ + offsets[i + 1]
            i += 2

            if (!world.isChunkLoaded(targetX shr 4, targetZ shr 4)) continue

            for (y in startY downTo minY) {
                checkPos.set(targetX, y, targetZ)
                val state = nmsLevel.getBlockState(checkPos)
                val block = state.block

                if (block === Blocks.FROSTED_ICE) {
                    // Reset cracked ice (AGE > 0) back to smooth AGE = 0 without neighbor physics updates
                    if (state.getValue(FrostedIceBlock.AGE) > 0) {
                        nmsLevel.setBlock(checkPos.immutable(), frostedIceState, Block.UPDATE_CLIENTS)
                    }
                    // Postpone melting in place (O(1), zero duplicate queue entries)
                    val packed = packCoords(targetX, y, targetZ)
                    val delay = rng.nextInt(30, 61)
                    val existing = worldMap[packed]
                    if (existing != null) {
                        existing.nextCrackTick = currentTick + delay
                    } else {
                        val entry = MeltingIce(worldUid, packed, currentTick + delay)
                        worldMap[packed] = entry
                        meltingEntries.addLast(entry)
                        needsWorker = true
                    }
                    break
                }

                if (block !== Blocks.WATER) {
                    if (state.canOcclude()) break
                    continue
                }

                if (!state.fluidState.isSource) break

                abovePos.set(targetX, y + 1, targetZ)
                if (!nmsLevel.getBlockState(abovePos).isAir) break

                val immutablePos = checkPos.immutable()
                nmsLevel.setBlockAndUpdate(immutablePos, frostedIceState)

                val packed = packCoords(targetX, y, targetZ)
                val delay = rng.nextInt(30, 61)
                val existing = worldMap[packed]
                if (existing != null) {
                    existing.nextCrackTick = currentTick + delay
                } else {
                    val entry = MeltingIce(worldUid, packed, currentTick + delay)
                    worldMap[packed] = entry
                    meltingEntries.addLast(entry)
                    needsWorker = true
                }
                break
            }
        }

        if (needsWorker) {
            ensureMeltWorkerRunning(plugin)
        }
    }

    /**
     * Lightweight single-block refresh for a cracked frosted ice tile directly beneath a boat.
     */
    fun refreshFrostedIceBlock(plugin: Plugin, nmsLevel: ServerLevel, worldUid: UUID, x: Int, y: Int, z: Int) {
        checkPos.set(x, y, z)
        val state = nmsLevel.getBlockState(checkPos)
        if (state.block !== Blocks.FROSTED_ICE || state.getValue(FrostedIceBlock.AGE) == 0) return

        nmsLevel.setBlock(checkPos.immutable(), Blocks.FROSTED_ICE.defaultBlockState(), Block.UPDATE_CLIENTS)

        val currentTick = Bukkit.getCurrentTick()
        val delay = ThreadLocalRandom.current().nextInt(30, 61)
        val worldMap = trackedPositions.computeIfAbsent(worldUid) { HashMap() }
        val packed = packCoords(x, y, z)
        val existing = worldMap[packed]
        if (existing != null) {
            existing.nextCrackTick = currentTick + delay
        } else {
            val entry = MeltingIce(worldUid, packed, currentTick + delay)
            worldMap[packed] = entry
            meltingEntries.addLast(entry)
            ensureMeltWorkerRunning(plugin)
        }
    }

    private fun ensureMeltWorkerRunning(plugin: Plugin) {
        if (meltTask != null) return

        meltTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            if (meltingEntries.isEmpty()) {
                meltTask?.cancel()
                meltTask = null
                trackedPositions.clear()
                return@Runnable
            }

            val currentTick = Bukkit.getCurrentTick()
            val rng = ThreadLocalRandom.current()
            val waterState = Blocks.WATER.defaultBlockState()
            val count = meltingEntries.size

            repeat(count) {
                val entry = meltingEntries.removeFirst()
                val worldMap = trackedPositions[entry.worldUid]

                // Drop entry if already flushed or unloaded
                if (worldMap == null || worldMap[entry.packedPos] !== entry) {
                    return@repeat
                }

                // Timer was refreshed by an active player or boat; keep waiting cleanly
                if (currentTick < entry.nextCrackTick) {
                    meltingEntries.addLast(entry)
                    return@repeat
                }

                val world = Bukkit.getWorld(entry.worldUid)
                if (world == null) {
                    worldMap.remove(entry.packedPos)
                    return@repeat
                }

                val x = unpackX(entry.packedPos)
                val y = unpackY(entry.packedPos)
                val z = unpackZ(entry.packedPos)

                if (!world.isChunkLoaded(x shr 4, z shr 4)) {
                    worldMap.remove(entry.packedPos)
                    return@repeat
                }

                val nmsLevel = (world as CraftWorld).handle
                checkPos.set(x, y, z)
                val state = nmsLevel.getBlockState(checkPos)

                if (state.block !== Blocks.FROSTED_ICE) {
                    worldMap.remove(entry.packedPos)
                    return@repeat
                }

                val age = state.getValue(FrostedIceBlock.AGE)
                val immutablePos = checkPos.immutable()

                if (age < 3) {
                    // Visual-only update (UPDATE_CLIENTS) prevents neighbor physics churn under boats
                    nmsLevel.setBlock(immutablePos, state.setValue(FrostedIceBlock.AGE, age + 1), Block.UPDATE_CLIENTS)
                    entry.nextCrackTick = currentTick + rng.nextInt(20, 41)
                    meltingEntries.addLast(entry)
                } else {
                    nmsLevel.setBlockAndUpdate(immutablePos, waterState)
                    worldMap.remove(entry.packedPos)
                }
            }

            trackedPositions.values.removeIf { it.isEmpty() }
        }, 10L, 10L)
    }

    fun flushChunk(world: World, chunkX: Int, chunkZ: Int) {
        val worldMap = trackedPositions[world.uid] ?: return
        if (worldMap.isEmpty()) return

        val nmsLevel = (world as CraftWorld).handle
        val waterState = Blocks.WATER.defaultBlockState()
        val iterator = meltingEntries.iterator()

        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.worldUid != world.uid) continue

            val x = unpackX(entry.packedPos)
            val z = unpackZ(entry.packedPos)
            if ((x shr 4) == chunkX && (z shr 4) == chunkZ) {
                val y = unpackY(entry.packedPos)
                checkPos.set(x, y, z)
                if (nmsLevel.getBlockState(checkPos).block === Blocks.FROSTED_ICE) {
                    nmsLevel.setBlockAndUpdate(checkPos.immutable(), waterState)
                }
                worldMap.remove(entry.packedPos)
                iterator.remove()
            }
        }

        if (worldMap.isEmpty()) {
            trackedPositions.remove(world.uid)
        }
    }

    fun cleanup() {
        meltTask?.cancel()
        meltTask = null

        val waterState = Blocks.WATER.defaultBlockState()
        while (meltingEntries.isNotEmpty()) {
            val entry = meltingEntries.removeFirst()
            val world = Bukkit.getWorld(entry.worldUid) ?: continue
            val x = unpackX(entry.packedPos)
            val y = unpackY(entry.packedPos)
            val z = unpackZ(entry.packedPos)
            if (!world.isChunkLoaded(x shr 4, z shr 4)) continue

            val nmsLevel = (world as CraftWorld).handle
            checkPos.set(x, y, z)
            if (nmsLevel.getBlockState(checkPos).block === Blocks.FROSTED_ICE) {
                nmsLevel.setBlockAndUpdate(checkPos.immutable(), waterState)
            }
        }
        trackedPositions.clear()
    }
}