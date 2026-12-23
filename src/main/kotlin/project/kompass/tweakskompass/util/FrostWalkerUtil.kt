package project.kompass.tweakskompass.util

import net.minecraft.core.BlockPos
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

    // Active melting queue + duplicate guard (primitive bit-packed Longs; holds no Block/World refs)
    private val meltingEntries = ArrayDeque<MeltingIce>()
    private val trackedPositions = HashMap<UUID, HashSet<Long>>()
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

    // Arithmetic right shifts preserve sign extension for negative X, Y, and Z coordinates
    private fun unpackX(packed: Long): Int = (packed shr 38).toInt()
    private fun unpackZ(packed: Long): Int = ((packed shl 26) shr 38).toInt()
    private fun unpackY(packed: Long): Int = ((packed shl 52) shr 52).toInt()

    fun hasPendingIce(): Boolean = meltingEntries.isNotEmpty()

    /**
     * Zero-allocation NMS water-to-Frosted-Ice freezing disk with guaranteed day/night cracking & melting.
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
        val worldSet = trackedPositions.computeIfAbsent(worldUid) { HashSet() }

        var frozeAny = false
        var i = 0
        while (i < offsets.size) {
            val targetX = centerX + offsets[i]
            val targetZ = centerZ + offsets[i + 1]
            i += 2

            if (!world.isChunkLoaded(targetX shr 4, targetZ shr 4)) continue

            for (y in startY downTo minY) {
                checkPos.set(targetX, y, targetZ)
                val state = nmsLevel.getBlockState(checkPos)

                if (state.block !== Blocks.WATER) {
                    if (state.canOcclude()) break
                    continue
                }

                if (!state.fluidState.isSource) break

                abovePos.set(targetX, y + 1, targetZ)
                if (!nmsLevel.getBlockState(abovePos).isAir) break

                val immutablePos = checkPos.immutable()
                nmsLevel.setBlockAndUpdate(immutablePos, frostedIceState)

                val packed = packCoords(targetX, y, targetZ)
                if (worldSet.add(packed)) {
                    // First crack stage occurs after 1.5s - 3.0s (30 - 60 ticks)
                    meltingEntries.addLast(MeltingIce(worldUid, packed, currentTick + rng.nextInt(30, 61)))
                    frozeAny = true
                }
                break
            }
        }

        if (frozeAny) {
            ensureMeltWorkerRunning(plugin)
        }
    }

    private fun ensureMeltWorkerRunning(plugin: Plugin) {
        if (meltTask != null) return

        // Runs every 10 ticks (0.5s) and auto-cancels when no ice remains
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

                if (currentTick < entry.nextCrackTick) {
                    meltingEntries.addLast(entry)
                    return@repeat
                }

                val world = Bukkit.getWorld(entry.worldUid)
                if (world == null) {
                    trackedPositions[entry.worldUid]?.remove(entry.packedPos)
                    return@repeat
                }

                val x = unpackX(entry.packedPos)
                val y = unpackY(entry.packedPos)
                val z = unpackZ(entry.packedPos)

                if (!world.isChunkLoaded(x shr 4, z shr 4)) {
                    trackedPositions[entry.worldUid]?.remove(entry.packedPos)
                    return@repeat
                }

                val nmsLevel = (world as CraftWorld).handle
                checkPos.set(x, y, z)
                val state = nmsLevel.getBlockState(checkPos)

                // If the block was already broken or replaced, stop tracking it
                if (state.block !== Blocks.FROSTED_ICE) {
                    trackedPositions[entry.worldUid]?.remove(entry.packedPos)
                    return@repeat
                }

                val age = state.getValue(FrostedIceBlock.AGE)
                val immutablePos = checkPos.immutable()

                if (age < 3) {
                    // Advance visual crack stage (0 -> 1 -> 2 -> 3)
                    nmsLevel.setBlockAndUpdate(immutablePos, state.setValue(FrostedIceBlock.AGE, age + 1))
                    entry.nextCrackTick = currentTick + rng.nextInt(20, 41)
                    meltingEntries.addLast(entry)
                } else {
                    // Final stage: melt cleanly back into source water
                    nmsLevel.setBlockAndUpdate(immutablePos, waterState)
                    trackedPositions[entry.worldUid]?.remove(entry.packedPos)
                }
            }

            trackedPositions.values.removeIf { it.isEmpty() }
        }, 10L, 10L)
    }

    /**
     * Immediately melts any tracked frosted ice inside a chunk that is about to unload.
     */
    fun flushChunk(world: World, chunkX: Int, chunkZ: Int) {
        val worldSet = trackedPositions[world.uid] ?: return
        if (worldSet.isEmpty()) return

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
                worldSet.remove(entry.packedPos)
                iterator.remove()
            }
        }
    }

    /**
     * Melts all remaining temporary frosted ice on plugin disable/shutdown.
     */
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