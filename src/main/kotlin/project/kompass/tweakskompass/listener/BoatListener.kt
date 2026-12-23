package project.kompass.tweakskompass.listener

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.FrostedIceBlock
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
import org.bukkit.event.vehicle.VehicleMoveEvent
import project.kompass.tweakskompass.TweaksKompass
import project.kompass.tweakskompass.boat.BuoyancyController
import project.kompass.tweakskompass.boat.LaunchTracker
import project.kompass.tweakskompass.boat.WaterSurfaceSampler
import project.kompass.tweakskompass.util.FrostWalkerUtil
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

class BoatListener(private val plugin: TweaksKompass) : Listener {

    private val launchTracker = LaunchTracker()
    private val waterSampler = WaterSurfaceSampler()
    private val probePos = BlockPos.MutableBlockPos()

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

    fun isBoat(entity: Entity?): Boolean {
        if (entity == null) return false
        return entity is Boat || entity.type.name.contains("BOAT") || entity.type.name.contains("RAFT")
    }

    fun getDrivenBoat(player: Player): Boat? {
        val vehicle = player.vehicle
        return if (isBoat(vehicle)) vehicle as? Boat else null
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    fun onPlayerInput(event: PlayerInputEvent) {
        if (!jumpEnabled || !event.input.isJump) return

        val player = event.player
        val boat = getDrivenBoat(player) ?: return

        val previous = player.currentInput
        val justJumped = previous == null || !previous.isJump

        if (justJumped && (boat.isOnGround || boat.isInWater)) {
            handleBoatJump(boat)
        }
    }

    private fun handleBoatJump(boat: Boat) {
        val velocity = boat.velocity
        velocity.y = jumpForce
        boat.velocity = velocity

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

        val toX = to.blockX
        val toY = to.blockY
        val toZ = to.blockZ

        val blockAt = getBlockAt(nmsLevel, toX, toY, toZ)
        val blockBelow = getBlockAt(nmsLevel, toX, toY - 1, toZ)
        val crossedBlock = from.blockX != toX || from.blockY != toY || from.blockZ != toZ

        // 1. Keep cracked FROSTED_ICE (AGE > 0) directly beneath the boat smooth so it never drops to water speed
        val crackedBelow = isCrackedFrostedIce(nmsLevel, toX, toY - 1, toZ)
        if (crackedBelow) {
            FrostWalkerUtil.refreshFrostedIceBlock(plugin, nmsLevel, world.uid, toX, toY - 1, toZ)
        }

        // 2. Bedrock-Style Boat Frost Walker (Forward velocity prediction + toY/toY-1 water guard + surface lift)
        if (frostWalkerEnabled) {
            var highestLevel = 0
            for (passenger in passengers) {
                if (passenger is Player) {
                    val boots = passenger.inventory.boots
                    if (!boots.type.isAir) {
                        val lvl = boots.getEnchantmentLevel(Enchantment.FROST_WALKER)
                        if (lvl > highestLevel) highestLevel = lvl
                    }
                }
            }

            if (highestLevel > 0) {
                val waterNearby = blockAt === Blocks.WATER || blockBelow === Blocks.WATER

                if (crossedBlock || waterNearby || crackedBelow) {
                    val dx = to.x - from.x
                    val dz = to.z - from.z
                    val horizSpeedSq = dx * dx + dz * dz

                    val radius = (2 + highestLevel).coerceIn(1, 16)
                    val centerX: Int
                    val centerZ: Int
                    if (horizSpeedSq > 0.0025) {
                        val invSpeed = 1.0 / sqrt(horizSpeedSq)
                        val lookAhead = (radius - 1.0).coerceIn(1.0, 3.0)
                        centerX = floor(to.x + dx * invSpeed * lookAhead).toInt()
                        centerZ = floor(to.z + dz * invSpeed * lookAhead).toInt()
                    } else {
                        centerX = toX
                        centerZ = toZ
                    }

                    FrostWalkerUtil.freezeWaterAround(
                        plugin,
                        world,
                        centerX,
                        toY,
                        centerZ,
                        highestLevel,
                        maxDepth = 3
                    )
                }

                // If water directly beneath the boat just froze around its hull, lift cleanly onto the top face
                if (to.y < toY + 0.98 && getBlockAt(nmsLevel, toX, toY, toZ) === Blocks.FROSTED_ICE) {
                    val savedVel = vehicle.velocity
                    if (savedVel.y < 0.0) savedVel.y = 0.0
                    val liftLoc = to.clone()
                    liftLoc.y = toY + 1.0
                    vehicle.teleport(liftLoc)
                    vehicle.velocity = savedVel
                    return
                }
            }
        }

        // 3. Skip Smooth Buoyancy whenever the boat is riding on or over ANY ice block
        if (!smoothEnabled) return
        if (vehicle.isOnGround || launchTracker.isActive(vehicle)) return
        if (isIceBlock(blockAt) || isIceBlock(blockBelow)) return

        val vel = vehicle.velocity
        val sample = waterSampler.sample(to, sampleRadius, vel) ?: return
        if (!sample.requiresCorrection(flatTolerance)) return

        val nextY = BuoyancyController.verticalVelocity(
            to.y,
            sample.targetSurface() + targetOffset,
            vel.y,
            strength,
            damping,
            maxVerticalSpeed
        )

        if (abs(nextY - vel.y) >= minChange) {
            vel.y = nextY
            vehicle.velocity = vel
        }
    }

    @EventHandler
    fun onVehicleDestroy(event: VehicleDestroyEvent) {
        val vehicle = event.vehicle
        if (vehicle is Boat) {
            launchTracker.clear(vehicle)
        }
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