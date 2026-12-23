package project.kompass.tweakskompass.listener

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.BaseRailBlock
import net.minecraft.world.level.block.state.properties.RailShape
import org.bukkit.Bukkit
import org.bukkit.craftbukkit.CraftWorld
import org.bukkit.entity.Minecart
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.vehicle.VehicleCreateEvent
import org.bukkit.event.vehicle.VehicleMoveEvent
import org.bukkit.event.world.ChunkLoadEvent
import project.kompass.tweakskompass.TweaksKompass
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sign

class MinecartSpeedListener(private val plugin: TweaksKompass) : Listener {

    // Main-thread reusable position avoids allocating BlockPos or CraftBlockData on VehicleMoveEvent
    private val probePos = BlockPos.MutableBlockPos()

    private var isEnabled = true
    private var maxSpeed = 2.5
    private var cornerFixEnabled = true
    private var cornerSpeed = 0.4
    private var lookAheadSteps = 4

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("minecart-settings.enabled", true)
        maxSpeed = cfg.getDouble("minecart-settings.max-speed", 2.5).coerceAtLeast(0.4)
        cornerFixEnabled = cfg.getBoolean("minecart-settings.corner-fix.enabled", true)
        cornerSpeed = cfg.getDouble("minecart-settings.corner-fix.corner-speed", 0.4).coerceIn(0.1, maxSpeed)
        // Extra +1 block buffer guarantees high speeds (e.g. 2.5 bpt) brake before hitting slopes or corners
        lookAheadSteps = (ceil(maxSpeed).toInt() + 1).coerceIn(2, 5)

        applyAllLoadedMinecarts()
    }

    fun applyAllLoadedMinecarts() {
        if (!isEnabled) return
        for (world in Bukkit.getWorlds()) {
            for (minecart in world.getEntitiesByClass(Minecart::class.java)) {
                minecart.maxSpeed = maxSpeed
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onVehicleCreate(event: VehicleCreateEvent) {
        if (!isEnabled) return
        val minecart = event.vehicle as? Minecart ?: return
        minecart.maxSpeed = maxSpeed
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onChunkLoad(event: ChunkLoadEvent) {
        if (!isEnabled) return
        for (entity in event.chunk.entities) {
            if (entity is Minecart) {
                entity.maxSpeed = maxSpeed
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onVehicleMove(event: VehicleMoveEvent) {
        if (!isEnabled) return
        val minecart = event.vehicle as? Minecart ?: return

        val from = event.from
        val to = event.to

        val toX = to.blockX
        val toY = to.blockY
        val toZ = to.blockZ

        // Block-Boundary Fast-Exit: Vanilla enforces maxSpeed within the same block
        if (from.blockX == toX && from.blockY == toY && from.blockZ == toZ) {
            return
        }

        val deltaX = to.x - from.x
        val deltaZ = to.z - from.z
        if (abs(deltaX) < 0.001 && abs(deltaZ) < 0.001) return

        val bukkitWorld = to.world ?: return
        val nmsLevel = (bukkitWorld as CraftWorld).handle

        if (cornerFixEnabled && requiresSlowdown(bukkitWorld, nmsLevel, toX, toY, toZ, deltaX, deltaZ)) {
            if (minecart.maxSpeed != cornerSpeed) {
                minecart.maxSpeed = cornerSpeed
            }

            if (abs(deltaX) > cornerSpeed || abs(deltaZ) > cornerSpeed) {
                val vel = minecart.velocity
                vel.x = vel.x.coerceIn(-cornerSpeed, cornerSpeed)
                vel.z = vel.z.coerceIn(-cornerSpeed, cornerSpeed)
                minecart.velocity = vel
            }
        } else {
            if (minecart.maxSpeed != maxSpeed) {
                minecart.maxSpeed = maxSpeed
            }
        }
    }

    private fun requiresSlowdown(
        bukkitWorld: org.bukkit.World,
        nmsLevel: ServerLevel,
        x: Int,
        y: Int,
        z: Int,
        deltaX: Double,
        deltaZ: Double
    ): Boolean {
        val currentShape = getRailShapeAt(nmsLevel, x, y, z) ?: return false
        if (isCurveOrSlope(currentShape)) return true

        val dx = if (abs(deltaX) > 0.01) sign(deltaX).toInt() else 0
        val dz = if (abs(deltaZ) > 0.01) sign(deltaZ).toInt() else 0
        if (dx == 0 && dz == 0) return false

        for (step in 1..lookAheadSteps) {
            val nextX = x + dx * step
            val nextZ = z + dz * step

            if (!bukkitWorld.isChunkLoaded(nextX shr 4, nextZ shr 4)) {
                return true
            }

            val nextShape = getRailShapeAt(nmsLevel, nextX, y, nextZ)
            if (nextShape == null || isCurveOrSlope(nextShape)) {
                return true
            }
        }

        return false
    }

    private fun isCurveOrSlope(shape: RailShape): Boolean {
        return shape != RailShape.NORTH_SOUTH && shape != RailShape.EAST_WEST
    }

    // Zero-allocation NMS rail shape lookup (avoids CraftBlockData wrapper creation)
    private fun getRailShapeAt(nmsLevel: ServerLevel, x: Int, y: Int, z: Int): RailShape? {
        readRailShape(nmsLevel, x, y, z)?.let { return it }
        readRailShape(nmsLevel, x, y - 1, z)?.let { return it }
        readRailShape(nmsLevel, x, y + 1, z)?.let { return it }
        return null
    }

    private fun readRailShape(nmsLevel: ServerLevel, x: Int, y: Int, z: Int): RailShape? {
        probePos.set(x, y, z)
        val state = nmsLevel.getBlockState(probePos)
        val block = state.block
        if (block is BaseRailBlock) {
            return state.getValue(block.shapeProperty)
        }
        return null
    }
}