package project.kompass.tweakskompass.listener

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundMoveVehiclePacket
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FrostedIceBlock
import org.bukkit.Bukkit
import org.bukkit.Sound
import org.bukkit.craftbukkit.CraftWorld
import org.bukkit.craftbukkit.entity.CraftEntity
import org.bukkit.craftbukkit.entity.CraftPlayer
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

    private class BoatMotionState(
        var lastDx: Double = 0.0,
        var lastDz: Double = 0.0,
        var lastYaw: Float = 0.0f,
        var lastLiftTick: Int = -10
    )

    private val launchTracker = LaunchTracker()
    private val waterSampler = WaterSurfaceSampler()
    private val probePos = BlockPos.MutableBlockPos()
    private val boatStates = ConcurrentHashMap<UUID, BoatMotionState>()

    private var jumpEnabled = true
    private var jumpForce = 0.35
    private var jumpSoundVolume = 1.0f
    private var jumpSoundPitch = 0.8f
    private var frostWalkerEnabled = true
    private var smoothEnabled = true
    private var sampleRadius = 0.8
    private var flatTolerance = 0.05
    private var targetOffset = 0.1
    private var strength = 0.4
    private var damping = 0.1
    private var maxVerticalSpeed = 0.5
    private var minChange = 0.01

    companion object {
        // Boat hull half-width is 0.6875; 0.65 covers the full solid contact footprint
        private const val HULL_HALF_WIDTH = 0.65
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

    // Immediately freeze & lift onto frosted ice when a Frost Walker player boards a floating boat
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onVehicleEnter(event: VehicleEnterEvent) {
        if (!frostWalkerEnabled) return
        val boat = event.vehicle as? Boat ?: return
        val player = event.entered as? Player ?: return

        val level = getFrostWalkerLevel(player)
        if (level <= 0) return

        // Run on next tick once the player is mounted on the client so ClientboundMoveVehiclePacket applies cleanly
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (!boat.isValid || boat.isDead || !player.isOnline || player.vehicle != boat) return@Runnable

            val world = boat.world
            val nmsLevel = (world as CraftWorld).handle
            val bx = floor(boat.x).toInt()
            val by = floor(boat.y).toInt()
            val bz = floor(boat.z).toInt()

            val inWater = getBlockAt(nmsLevel, bx, by, bz) === Blocks.WATER
            val freezeStartY = if (inWater || isHullInsideFrostedIce(nmsLevel, boat.x, by, boat.z)) by else by - 1

            FrostWalkerUtil.freezeWaterAround(plugin, world, bx, freezeStartY, bz, level, maxDepth = 2)

            if (boat.y < by + 0.999 && isHullInsideFrostedIce(nmsLevel, boat.x, by, boat.z)) {
                val state = boatStates.computeIfAbsent(boat.uniqueId) { BoatMotionState() }
                state.lastLiftTick = Bukkit.getCurrentTick()
                liftBoatOntoIce(boat, player, boat.x, by + 1.0, boat.z)
            }
        })
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    fun onPlayerInput(event: PlayerInputEvent) {
        if (!jumpEnabled || !event.input.isJump) return

        val player = event.player
        val boat = getDrivenBoat(player) ?: return

        val justJumped = !player.currentInput.isJump
        if (justJumped && (boat.isOnGround || boat.isInWater)) {
            handleBoatJump(boat)
        }
    }

    private fun handleBoatJump(boat: Boat) {
        // Preserve tracked client horizontal speed instead of server's stale (0, 0, 0) velocity
        val state = boatStates[boat.uniqueId]
        val vx = state?.lastDx ?: boat.velocity.x
        val vz = state?.lastDz ?: boat.velocity.z
        boat.velocity = Vector(vx, jumpForce, vz)

        launchTracker.mark(boat, 15L)
        boat.world.playSound(boat.location, Sound.ENTITY_BOAT_PADDLE_LAND, jumpSoundVolume, jumpSoundPitch)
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

        val state = boatStates.computeIfAbsent(vehicle.uniqueId) { BoatMotionState() }
        val yawChanged = abs(to.yaw - state.lastYaw) > 8.0f
        state.lastDx = dx
        state.lastDz = dz
        state.lastYaw = to.yaw

        val toX = to.blockX
        val toY = to.blockY
        val toZ = to.blockZ

        val blockAt = getBlockAt(nmsLevel, toX, toY, toZ)
        val blockBelow = getBlockAt(nmsLevel, toX, toY - 1, toZ)
        val crossedBlock = from.blockX != toX || from.blockY != toY || from.blockZ != toZ

        // 1. Keep cracked FROSTED_ICE (AGE > 0) directly beneath the boat fresh
        val crackedBelow = isCrackedFrostedIce(nmsLevel, toX, toY - 1, toZ)
        if (crackedBelow) {
            FrostWalkerUtil.refreshFrostedIceBlock(plugin, nmsLevel, world.uid, toX, toY - 1, toZ)
        }

        // 2. Predictive Frost Walker Boat Gliding
        var highestLevel = 0
        var driver: Player? = null
        if (frostWalkerEnabled) {
            for (passenger in passengers) {
                if (passenger is Player) {
                    if (driver == null) driver = passenger
                    val lvl = getFrostWalkerLevel(passenger)
                    if (lvl > highestLevel) highestLevel = lvl
                }
            }

            if (highestLevel > 0) {
                val waterNearby = blockAt === Blocks.WATER || blockBelow === Blocks.WATER
                val hullInsideIceBefore = to.y < toY + 0.999 && isHullInsideFrostedIce(nmsLevel, to.x, toY, to.z)

                // Freeze specifically at the water surface plane beneath the hull when gliding atop ice
                // so a water block at toY never freezes into a solid wall in front of the bow.
                val freezeStartY = if (blockAt === Blocks.WATER || hullInsideIceBefore) toY else toY - 1

                if (crossedBlock || waterNearby || crackedBelow || yawChanged) {
                    val radius = (2 + highestLevel).coerceIn(3, 16)

                    // Always refresh the disk directly beneath the boat (protects stops & sharp turns)
                    FrostWalkerUtil.freezeWaterAround(plugin, world, toX, freezeStartY, toZ, highestLevel, maxDepth = 1)

                    // Project a ping-compensated corridor ahead so the 40 m/s client never outruns the ice
                    val bowAngle = Math.toRadians(to.yaw.toDouble())
                    val bowX = -sin(bowAngle)
                    val bowZ = cos(bowAngle)

                    if (horizSpeedSq > 0.0025) {
                        val speed = sqrt(horizSpeedSq)
                        val dirX = dx / speed
                        val dirZ = dz / speed

                        val pingTicks = ((driver?.ping ?: 50) / 50.0 + 3.0).coerceIn(3.0, 9.0)
                        val leadDist = (speed * pingTicks + radius).coerceIn(radius.toDouble(), 18.0)
                        val step = maxOf(2.5, radius * 1.25)

                        var dist = step
                        while (dist < leadDist) {
                            val cx = floor(to.x + dirX * dist).toInt()
                            val cz = floor(to.z + dirZ * dist).toInt()
                            FrostWalkerUtil.freezeWaterAround(plugin, world, cx, freezeStartY, cz, highestLevel, maxDepth = 1)
                            dist += step
                        }
                        val tipX = floor(to.x + dirX * leadDist).toInt()
                        val tipZ = floor(to.z + dirZ * leadDist).toInt()
                        FrostWalkerUtil.freezeWaterAround(plugin, world, tipX, freezeStartY, tipZ, highestLevel, maxDepth = 1)

                        // When drifting/turning, also freeze along the bow heading so corners stay iced
                        val alignment = dirX * bowX + dirZ * bowZ
                        if (alignment < 0.85) {
                            val turnX = floor(to.x + bowX * radius).toInt()
                            val turnZ = floor(to.z + bowZ * radius).toInt()
                            FrostWalkerUtil.freezeWaterAround(plugin, world, turnX, freezeStartY, turnZ, highestLevel, maxDepth = 1)
                        }
                    } else {
                        val aheadX = floor(to.x + bowX * 2.0).toInt()
                        val aheadZ = floor(to.z + bowZ * 2.0).toInt()
                        FrostWalkerUtil.freezeWaterAround(plugin, world, aheadX, freezeStartY, aheadZ, highestLevel, maxDepth = 1)
                    }
                }

                // Emergency surface lift if hull clipped into newly frozen FROSTED_ICE.
                // Uses ClientboundMoveVehiclePacket (never resets client velocity to 0!).
                if (to.y < toY + 0.999 && isHullInsideFrostedIce(nmsLevel, to.x, toY, to.z)) {
                    val currentTick = Bukkit.getCurrentTick()
                    if (currentTick - state.lastLiftTick >= 3) {
                        state.lastLiftTick = currentTick
                        liftBoatOntoIce(vehicle, driver, to.x, toY + 1.0, to.z)
                    }
                }

                // Never run water buoyancy on a Frost Walker boat
                return
            }
        }

        // 3. Smooth Buoyancy for normal water boats (never on/over ice, preserves client horizontal speed)
        if (!smoothEnabled) return
        if (vehicle.isOnGround || launchTracker.isActive(vehicle)) return
        if (isHullOverIce(nmsLevel, to.x, toY, to.z)) return

        val motionVec = Vector(dx, to.y - from.y, dz)
        val sample = waterSampler.sample(to, sampleRadius, motionVec) ?: return
        if (!sample.requiresCorrection(flatTolerance)) return

        val currentVy = to.y - from.y
        val nextY = BuoyancyController.verticalVelocity(
            to.y,
            sample.targetSurface() + targetOffset,
            currentVy,
            strength,
            damping,
            maxVerticalSpeed
        )

        if (abs(nextY - currentVy) >= minChange) {
            vehicle.velocity = Vector(dx, nextY, dz)
        }
    }

    @EventHandler
    fun onVehicleExit(event: VehicleExitEvent) {
        if (event.vehicle is Boat && event.vehicle.passengers.size <= 1) {
            boatStates.remove(event.vehicle.uniqueId)
        }
    }

    @EventHandler
    fun onVehicleDestroy(event: VehicleDestroyEvent) {
        val vehicle = event.vehicle
        if (vehicle is Boat) {
            launchTracker.clear(vehicle)
            boatStates.remove(vehicle.uniqueId)
        }
    }

    @EventHandler
    fun onEntityRemove(event: EntityRemoveFromWorldEvent) {
        if (event.entity is Boat) {
            boatStates.remove(event.entity.uniqueId)
        }
    }

    private fun liftBoatOntoIce(boat: Boat, driver: Player?, x: Double, liftY: Double, z: Double) {
        val nmsBoat = (boat as CraftEntity).handle
        nmsBoat.absSnapTo(x, liftY, z, nmsBoat.yRot, nmsBoat.xRot)
        for (passenger in nmsBoat.passengers) {
            val seatPos = nmsBoat.getPassengerRidingPosition(passenger)
            passenger.setPos(seatPos.x, seatPos.y, seatPos.z)
        }
        if (driver != null && driver.isOnline) {
            (driver as CraftPlayer).handle.connection.send(ClientboundMoveVehiclePacket.fromEntity(nmsBoat))
        }
    }

    private fun getFrostWalkerLevel(player: Player): Int {
        val boots = player.inventory.boots
        if (boots.type.isAir) return 0
        return boots.getEnchantmentLevel(Enchantment.FROST_WALKER)
    }

    private fun isHullInsideFrostedIce(nmsLevel: ServerLevel, x: Double, y: Int, z: Double): Boolean {
        val cx = floor(x).toInt()
        val cz = floor(z).toInt()
        if (getBlockAt(nmsLevel, cx, y, cz) === Blocks.FROSTED_ICE) return true

        val minX = floor(x - HULL_HALF_WIDTH).toInt()
        val maxX = floor(x + HULL_HALF_WIDTH).toInt()
        val minZ = floor(z - HULL_HALF_WIDTH).toInt()
        val maxZ = floor(z + HULL_HALF_WIDTH).toInt()

        return getBlockAt(nmsLevel, minX, y, minZ) === Blocks.FROSTED_ICE ||
                getBlockAt(nmsLevel, maxX, y, minZ) === Blocks.FROSTED_ICE ||
                getBlockAt(nmsLevel, minX, y, maxZ) === Blocks.FROSTED_ICE ||
                getBlockAt(nmsLevel, maxX, y, maxZ) === Blocks.FROSTED_ICE
    }

    private fun isHullOverIce(nmsLevel: ServerLevel, x: Double, y: Int, z: Double): Boolean {
        val cx = floor(x).toInt()
        val cz = floor(z).toInt()
        if (isIceBlock(getBlockAt(nmsLevel, cx, y, cz)) || isIceBlock(getBlockAt(nmsLevel, cx, y - 1, cz))) {
            return true
        }

        val minX = floor(x - HULL_HALF_WIDTH).toInt()
        val maxX = floor(x + HULL_HALF_WIDTH).toInt()
        val minZ = floor(z - HULL_HALF_WIDTH).toInt()
        val maxZ = floor(z + HULL_HALF_WIDTH).toInt()

        return isIceBlock(getBlockAt(nmsLevel, minX, y - 1, minZ)) ||
                isIceBlock(getBlockAt(nmsLevel, maxX, y - 1, minZ)) ||
                isIceBlock(getBlockAt(nmsLevel, minX, y - 1, maxZ)) ||
                isIceBlock(getBlockAt(nmsLevel, maxX, y - 1, maxZ))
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