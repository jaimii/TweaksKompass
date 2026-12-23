package project.kompass.tweakskompass.util

import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import org.bukkit.World
import org.bukkit.craftbukkit.CraftWorld
import java.util.concurrent.ThreadLocalRandom

object FrostWalkerUtil {

    // Main-thread reusable BlockPos instances (0 heap allocation during non-water scanning)
    private val checkPos = BlockPos.MutableBlockPos()
    private val abovePos = BlockPos.MutableBlockPos()

    // Pre-computed flat [dx0, dz0, dx1, dz1, ...] circle offsets per radius (radius 1..16)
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

    /**
     * Zero-allocation NMS water-to-Frosted-Ice freezing disk with vanilla melt tick scheduling.
     */
    fun freezeWaterAround(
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
                    // Stop column scan on solid occluding blocks (protects water beneath solid bridges/floors)
                    if (state.canOcclude()) break
                    continue
                }

                // Only freeze full water source blocks (level == 0)
                if (!state.fluidState.isSource) break

                // Water surface must have open air above
                abovePos.set(targetX, y + 1, targetZ)
                if (!nmsLevel.getBlockState(abovePos).isAir) break

                val immutablePos = checkPos.immutable()
                nmsLevel.setBlockAndUpdate(immutablePos, frostedIceState)
                nmsLevel.scheduleTick(immutablePos, Blocks.FROSTED_ICE, rng.nextInt(60, 121))
                break
            }
        }
    }
}