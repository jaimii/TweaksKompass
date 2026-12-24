package project.kompass.tweakskompass.listener

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FrostedIceBlock
import org.bukkit.Bukkit
import org.bukkit.Sound
import org.bukkit.craftbukkit.CraftWorld
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Boat
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerInputEvent
import org.bukkit.event.vehicle.VehicleDestroyEvent
import org.bukkit.event.vehicle.VehicleEnterEvent
import org.bukkit.event.vehicle.VehicleEntityCollisionEvent
import org.bukkit.event.vehicle.VehicleExitEvent
import org.bukkit.event.vehicle.VehicleMoveEvent
import org.bukkit.util.Vector
import project.kompass.tweakskompass.TweaksKompass
import project.kompass.tweakskompass.boat.BuoyancyController
import project.kompass.tweakskompass.boat.LaunchTracker
import project.kompass.tweakskompass.boat.WaterSurfaceSampler
import project.kompass.tweakskompass.util.FrostWalkerUtil
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

class BoatListener(private val plugin: TweaksKompass) : Listener {

    private class MotionSample(var dx: Double = 0.0, var dz: Double = 0.0)

    private val launchTracker = LaunchTracker()
    private val waterSampler = WaterSurfaceSampler()
    private val probePos = BlockPos.MutableBlockPos()
    private val lastMotion = ConcurrentHashMap<UUID, MotionSample>()

    private var jumpEnabled = true
    private var jumpForce = 0.35
    private var jumpSoundVolume = 1.0f
    private var jumpSoundPitch = 0.8f
    private var frostWalkerEnabled = true
    private var ignoreEntityCollisions = true
    private var dismountHopEnabled = true
    private var waterCruiseAssistEnabled = true
    private var smoothEnabled = true
    private var sampleRadius = 0.8
    private var flatTolerance = 0.05
    private var targetOffset = 0.1
    private var strength = 0.4
    private var damping = 0.1
    private var maxVerticalSpeed = 0.5
    private var minChange = 0.01

    companion object {
        private const val WATER_CRUISE_ACCEL = 0.005
        private const val WATER_CRUISE_MIN_SPEED_SQ = 0.04 * 0.04
        private const val WATER_CRUISE_MAX_SPEED_SQ = 0.48 * 0.48
        private const val DISMOUNT_HOP_VELOCITY = 0.25
    }

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        jumpEnabled = cfg.getBoolean("better-boats.jump.enabled", true)
        jumpForce = cfg.getDouble("better-boats.jump.force", 0.35)
        jumpSoundVolume = cfg.getDouble("better-boats.jump.sound-volume", 1.0).toFloat()
        jumpSoundPitch = cfg.getDouble("better-boats.jump.sound-pitch", 0.8).toFloat()
        frostWalkerEnabled = cfg.getBoolean("better-boats.frost-walker.enabled", true)
        ignoreEntityCollisions = cfg.getBoolean("better-boats.ignore-entity-collisions", true)
        dismountHopEnabled = cfg.getBoolean("better-boats.dismount-hop", true)
        waterCruiseAssistEnabled = cfg.getBoolean("better-boats.water-cruise-assist", true)
        smoothEnabled = cfg.getBoolean("better-boats.smooth.enabled", true)
        sampleRadius = cfg.getDouble("better-boats.smooth.sample-radius", 0.8)
        flatTolerance = cfg.getDouble("better-boats.smooth.flat-tolerance", 0.05)
        targetOffset = cfg.getDouble("better-boats.smooth.target-offset", 0.1)
        strength = cfg.getDouble("better-boats.smooth.strength", 0.4)
        damping = cfg.getDouble("better-boats.smooth.damping", 0.1)
        maxVerticalSpeed = cfg.getDouble("better-boats.smooth.max-vertical-speed", 0.5)
        minChange = cfg.getDouble("better-boats.smooth.minimum-change", 0.01)
    }

    fun isBoat(entity: Entity?): Boolean = entity is Boat

    fun getDrivenBoat(player: Player): Boat? = player.vehicle as? Boat

    // Freeze & pop a floating boat onto frosted ice cleanly when a Frost Walker player boards
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onVehicleEnter(event: VehicleEnterEvent) {
        if (!frostWalkerEnabled) return
        val boat = event.vehicle as? Boat ?: return
        val player = event.entered as? Player ?: return

        val level = getFrostWalkerLevel(player)
        if (level <= 0) return

        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (!boat.isValid || boat.isDead || !player.isOnline || player.vehicle != boat) return@Runnable

            val world = boat.world
            val nmsLevel = (world as CraftWorld).handle
            val bx = floor(boat.x).toInt()
            val by = floor(boat.y).toInt()
            val bz = floor(boat.z).toInt()

            val inWater = getBlockAt(nmsLevel, bx, by, bz) === Blocks.WATER
            val freezeStartY = if (inWater || getBlockAt(nmsLevel, bx, by, bz) === Blocks.FROSTED_ICE) by else by - 1

            FrostWalkerUtil.freezeWaterAround(
                plugin, world, bx, freezeStartY, bz, level, maxDepth = 2, freezeFlowing = true
            )

            if (boat.y < by + 0.95 && getBlockAt(nmsLevel, bx, by, bz) === Blocks.FROSTED_ICE) {
                val liftLoc = boat.location
                liftLoc.y = by + 1.0
                boat.teleport(liftLoc)
            }
        })
    }

    // Prevent mobs from bumping player-driven boats off course
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBoatCollision(event: VehicleEntityCollisionEvent) {
        if (!ignoreEntityCollisions) return
        val boat = event.vehicle as? Boat ?: return
        if (boat.passengers.any { it is Player }) {
            event.isCancelled = true
        }
    }

    // Gentle upward hop when dismounting a boat so players land cleanly on shore/ice
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onVehicleExit(event: VehicleExitEvent) {
        val boat = event.vehicle as? Boat ?: return
        if (boat.passengers.size <= 1) {
            lastMotion.remove(boat.uniqueId)
        }

        if (!dismountHopEnabled) return
        val player = event.exited as? Player ?: return
        Bukkit.getScheduler().runTaskLater(plugin, Runnable {
            if (player.isOnline && !player.isInsideVehicle) {
                val vel = player.velocity
                if (vel.y < DISMOUNT_HOP_VELOCITY) {
                    vel.y = DISMOUNT_HOP_VELOCITY
                    player.velocity = vel
                }
            }
        }, 1L)
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    fun onPlayerInput(event: PlayerInputEvent) {
        if (!jumpEnabled || !event.input.isJump) return

        val player = event.player
        val boat = getDrivenBoat(player) ?: return

        if (!player.currentInput.isJump && (boat.isOnGround || boat.isInWater)) {
            val sample = lastMotion[boat.uniqueId]
            val vx = sample?.dx ?: boat.velocity.x
            val vz = sample?.dz ?: boat.velocity.z
            boat.velocity = Vector(vx, jumpForce, vz)

            launchTracker.mark(boat, 15L)
            boat.world.playSound(boat.location, Sound.ENTITY_BOAT_PADDLE_LAND, jumpSoundVolume, jumpSoundPitch)
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onVehicleMove(event: VehicleMoveEvent) {
        val vehicle = event.vehicle as? Boat ?: return
        val passengers = vehicle.passengers
        if (passengers.isEmpty()) return

        val from = event.from
        val to = event.to
        val world = to.world ?: return
        val nmsLevel = (world as CraftWorld).handle

        val dx = to.x - from.x
        val dz = to.z - from.z
        val horizSpeedSq = dx * dx + dz * dz

        val motion = lastMotion.computeIfAbsent(vehicle.uniqueId) { MotionSample() }
        motion.dx = dx
        motion.dz = dz

        val toX = to.blockX
        val toY = to.blockY
        val toZ = to.blockZ

        val blockAt = getBlockAt(nmsLevel, toX, toY, toZ)
        val blockBelow = getBlockAt(nmsLevel, toX, toY - 1, toZ)
        val crossedBlock = from.blockX != toX || from.blockY != toY || from.blockZ != toZ

        // 1. Keep cracked FROSTED_ICE directly beneath the boat smooth
        val crackedBelow = isCrackedFrostedIce(nmsLevel, toX, toY - 1, toZ)
        if (crackedBelow) {
            FrostWalkerUtil.refreshFrostedIceBlock(plugin, nmsLevel, world.uid, toX, toY - 1, toZ)
        }

        // 2. Frost Walker Boat Gliding (center + velocity/bow lead disk)
        if (frostWalkerEnabled) {
            var highestLevel = 0
            for (passenger in passengers) {
                if (passenger is Player) {
                    val lvl = getFrostWalkerLevel(passenger)
                    if (lvl > highestLevel) highestLevel = lvl
                }
            }

            if (highestLevel > 0) {
                val waterNearby = blockAt === Blocks.WATER || blockBelow === Blocks.WATER
                if (crossedBlock || waterNearby || crackedBelow) {
                    val freezeStartY = if (blockAt === Blocks.WATER) toY else toY - 1
                    val radius = (2 + highestLevel).coerceIn(3, 16)

                    FrostWalkerUtil.freezeWaterAround(
                        plugin, world, toX, freezeStartY, toZ, highestLevel, maxDepth = 2, freezeFlowing = true
                    )

                    val aheadX: Int
                    val aheadZ: Int
                    if (horizSpeedSq > 0.0025) {
                        val speed = sqrt(horizSpeedSq)
                        val lead = (speed * 4.0 + radius * 0.5).coerceIn(2.0, 10.0)
                        aheadX = floor(to.x + (dx / speed) * lead).toInt()
                        aheadZ = floor(to.z + (dz / speed) * lead).toInt()
                    } else {
                        val bowAngle = Math.toRadians(to.yaw.toDouble())
                        aheadX = floor(to.x - sin(bowAngle) * 2.0).toInt()
                        aheadZ = floor(to.z + cos(bowAngle) * 2.0).toInt()
                    }

                    if (aheadX != toX || aheadZ != toZ) {
                        FrostWalkerUtil.freezeWaterAround(
                            plugin, world, aheadX, freezeStartY, aheadZ, highestLevel, maxDepth = 2, freezeFlowing = true
                        )
                    }
                }
                return
            }
        }

        // Skip water mechanics whenever riding on or over any ice block
        if (isIceBlock(blockAt) || isIceBlock(blockBelow)) return

        val currentVy = to.y - from.y
        var targetVx = dx
        var targetVy = currentVy
        var targetVz = dz
        var applyVelocity = false

        // 3. Water Cruise Assist (straight-line water cruising only; never runs on ice/land or during turns)
        val inWater = blockAt === Blocks.WATER || blockBelow === Blocks.WATER
        if (waterCruiseAssistEnabled && inWater && abs(to.yaw - from.yaw) < 1.5f &&
            horizSpeedSq in WATER_CRUISE_MIN_SPEED_SQ..WATER_CRUISE_MAX_SPEED_SQ
        ) {
            val invSpeed = 1.0 / sqrt(horizSpeedSq)
            targetVx += dx * invSpeed * WATER_CRUISE_ACCEL
            targetVz += dz * invSpeed * WATER_CRUISE_ACCEL
            applyVelocity = true
        }

        // 4. Smooth Buoyancy for normal water boats
        if (smoothEnabled && !vehicle.isOnGround && !launchTracker.isActive(vehicle)) {
            val sample = waterSampler.sample(to, sampleRadius, Vector(dx, currentVy, dz))
            if (sample != null && sample.requiresCorrection(flatTolerance)) {
                val nextY = BuoyancyController.verticalVelocity(
                    to.y,
                    sample.targetSurface() + targetOffset,
                    currentVy,
                    strength,
                    damping,
                    maxVerticalSpeed
                )
                if (abs(nextY - currentVy) >= minChange) {
                    targetVy = nextY
                    applyVelocity = true
                }
            }
        }

        if (applyVelocity) {
            vehicle.velocity = Vector(targetVx, targetVy, targetVz)
        }
    }

    @EventHandler
    fun onVehicleDestroy(event: VehicleDestroyEvent) {
        val vehicle = event.vehicle
        if (vehicle is Boat) {
            launchTracker.clear(vehicle)
            lastMotion.remove(vehicle.uniqueId)
        }
    }

    @EventHandler
    fun onEntityRemove(event: EntityRemoveFromWorldEvent) {
        if (event.entity is Boat) {
            lastMotion.remove(event.entity.uniqueId)
        }
    }

    private fun getFrostWalkerLevel(player: Player): Int {
        val boots = player.inventory.boots
        if (boots.type.isAir) return 0
        return boots.getEnchantmentLevel(Enchantment.FROST_WALKER)
    }

    private fun getBlockAt(nmsLevel: ServerLevel, x: Int, y: Int, z: Int): Block {
        probePos.set(x, y, z)
        return nmsLevel.getBlockState(probePos).block
    }

    private fun isCrackedFrostedIce(nmsLevel: ServerLevel, x: Int, y: Int, z: Int): Boolean {
        probePos.set(x, y, z)
        val state = nmsLevel.getBlockState(probePos)
        return state.block === Blocks.FROSTED_ICE && state.getValue(FrostedIceBlock.AGE) > 0
    }

    private fun isIceBlock(block: Block): Boolean {
        return block === Blocks.FROSTED_ICE ||
                block === Blocks.ICE ||
                block === Blocks.PACKED_ICE ||
                block === Blocks.BLUE_ICE
    }
}