package project.kompass.tweakskompass.listener

import org.bukkit.Bukkit
import org.bukkit.Sound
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
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

class BoatListener(private val plugin: TweaksKompass) : Listener {

    private val launchTracker = LaunchTracker()
    private val waterSampler = WaterSurfaceSampler()
    private val lastBoatFreezeTick = ConcurrentHashMap<UUID, Int>()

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

        val to = event.to

        // 1. Bedrock-Style Jumping Boat Frost Walker (2-tick throttle, maxDepth = 3, guaranteed day/night melting)
        if (frostWalkerEnabled) {
            val currentTick = Bukkit.getCurrentTick()
            val lastTick = lastBoatFreezeTick[vehicle.uniqueId] ?: -10
            if (currentTick - lastTick >= 2) {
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
                    lastBoatFreezeTick[vehicle.uniqueId] = currentTick
                    val world = to.world
                    if (world != null) {
                        FrostWalkerUtil.freezeWaterAround(
                            plugin,
                            world,
                            to.blockX,
                            to.blockY,
                            to.blockZ,
                            highestLevel,
                            maxDepth = 3
                        )
                    }
                }
            }
        }

        // 2. Smooth Buoyancy & Upstream Rapids Controller
        if (!smoothEnabled) return
        if (vehicle.isOnGround || launchTracker.isActive(vehicle)) return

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
            lastBoatFreezeTick.remove(vehicle.uniqueId)
        }
    }
}