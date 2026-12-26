package project.kompass.tweakskompass.listener

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.BaseRailBlock
import net.minecraft.world.level.block.PoweredRailBlock
import net.minecraft.world.level.block.state.properties.RailShape
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.World
import org.bukkit.craftbukkit.CraftWorld
import org.bukkit.entity.Minecart
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.vehicle.VehicleCreateEvent
import org.bukkit.event.vehicle.VehicleDestroyEvent
import org.bukkit.event.vehicle.VehicleMoveEvent
import org.bukkit.event.world.ChunkLoadEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Vector
import project.kompass.tweakskompass.TweaksKompass
import java.util.EnumSet
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sign
import kotlin.math.sqrt

class MinecartSpeedListener(private val plugin: TweaksKompass) : Listener {

    private class CartCruiseState(
        var cruiseSpeed: Double = 0.0,
        var isSlowed: Boolean = false
    )

    companion object {
        private const val STOP_SPEED_SQ = 0.05 * 0.05

        // Matches IRON_CHAIN, COPPER_CHAIN variants, and legacy CHAIN cleanly
        private val CHAIN_MATERIALS: Set<Material> = EnumSet.noneOf(Material::class.java).apply {
            for (mat in Material.entries) {
                val name = mat.name
                if (name.startsWith("LEGACY_")) continue
                if (name == "CHAIN" || name.endsWith("_CHAIN")) {
                    add(mat)
                }
            }
        }
    }

    private val probePos = BlockPos.MutableBlockPos()
    private val cartStates = HashMap<UUID, CartCruiseState>()
    private val linkedCarts = HashMap<UUID, UUID>()
    private val pendingLinks = HashMap<UUID, UUID>()
    private var linkTask: BukkitTask? = null

    private var isEnabled = true
    private var maxSpeed = 2.5
    private var maintainVelocity = true
    private var safeTurnSlopeSpeed = 0.4
    private var safeTurnSlopeSpeedSq = 0.16
    private var lookAheadSteps = 5

    private var chainLinkingEnabled = true
    private var linkDistance = 3.5
    private var linkDistanceSq = 3.5 * 3.5
    private var maxBreakDistanceSq = (3.5 * 3.0) * (3.5 * 3.0)
    private var pullStrength = 0.15

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("minecart-settings.enabled", true)
        maxSpeed = cfg.getDouble("minecart-settings.max-speed", 2.5).coerceAtLeast(0.4)
        maintainVelocity = cfg.getBoolean("minecart-settings.maintain-velocity", true)
        safeTurnSlopeSpeed = cfg.getDouble(
            "minecart-settings.safe-turn-slope-speed",
            cfg.getDouble("minecart-settings.corner-fix.corner-speed", 0.4)
        ).coerceIn(0.1, minOf(0.4, maxSpeed))
        safeTurnSlopeSpeedSq = safeTurnSlopeSpeed * safeTurnSlopeSpeed
        lookAheadSteps = (ceil(maxSpeed).toInt() + 2).coerceIn(3, 6)

        chainLinkingEnabled = cfg.getBoolean("minecart-settings.chain-linking.enabled", true)
        linkDistance = cfg.getDouble("minecart-settings.chain-linking.link-distance", 3.5).coerceIn(1.5, 8.0)
        linkDistanceSq = linkDistance * linkDistance
        maxBreakDistanceSq = (linkDistance * 3.0) * (linkDistance * 3.0)
        pullStrength = cfg.getDouble("minecart-settings.chain-linking.pull-strength", 0.15).coerceIn(0.05, 0.5)

        if (!isEnabled) {
            cleanup()
        } else if (!chainLinkingEnabled) {
            linkTask?.cancel()
            linkTask = null
            linkedCarts.clear()
            pendingLinks.clear()
        }
        applyAllLoadedMinecarts()
    }

    fun cleanup() {
        linkTask?.cancel()
        linkTask = null
        linkedCarts.clear()
        pendingLinks.clear()
        cartStates.clear()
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
        val bukkitWorld = to.world ?: return
        val nmsLevel = (bukkitWorld as CraftWorld).handle

        val toX = to.blockX
        val toY = to.blockY
        val toZ = to.blockZ

        val vel = minecart.velocity
        val velSq = vel.x * vel.x + vel.z * vel.z
        val cartId = minecart.uniqueId

        // Stopped or collided with a wall: clear saved cruise speed so it stays stopped
        if (velSq < STOP_SPEED_SQ) {
            cartStates.remove(cartId)
            return
        }

        // Unpowered Powered Rail is an intentional brake: clear cruise speed immediately
        val currentRail = findRailAt(nmsLevel, toX, toY, toZ)
        if (currentRail == null || currentRail.isUnpoweredBrake) {
            cartStates.remove(cartId)
            if (minecart.maxSpeed != safeTurnSlopeSpeed) {
                minecart.maxSpeed = safeTurnSlopeSpeed
            }
            return
        }

        val state = cartStates.computeIfAbsent(cartId) { CartCruiseState() }
        val sameBlock = from.blockX == toX && from.blockY == toY && from.blockZ == toZ

        if (sameBlock) {
            if (state.isSlowed) {
                if (minecart.maxSpeed != safeTurnSlopeSpeed) {
                    minecart.maxSpeed = safeTurnSlopeSpeed
                }
                applyTargetHorizontalSpeed(minecart, vel, velSq, safeTurnSlopeSpeed, clampOnly = !maintainVelocity || state.cruiseSpeed < safeTurnSlopeSpeed)
            } else if (maintainVelocity) {
                syncFlatCruiseSpeed(minecart, state, vel, velSq)
            }
            return
        }

        val deltaX = to.x - from.x
        val deltaZ = to.z - from.z
        if (abs(deltaX) < 0.001 && abs(deltaZ) < 0.001) return

        val needsSlowdown = requiresSlowdown(bukkitWorld, nmsLevel, toX, toZ, currentRail, deltaX, deltaZ)

        if (needsSlowdown) {
            // Snapshot cruising speed right before entering the curve/slope
            if (!state.isSlowed) {
                val currentSpeed = sqrt(velSq).coerceAtMost(maxSpeed)
                if (currentSpeed > state.cruiseSpeed) {
                    state.cruiseSpeed = currentSpeed
                }
                state.isSlowed = true
            }

            if (minecart.maxSpeed != safeTurnSlopeSpeed) {
                minecart.maxSpeed = safeTurnSlopeSpeed
            }
            applyTargetHorizontalSpeed(
                minecart,
                vel,
                velSq,
                safeTurnSlopeSpeed,
                clampOnly = !maintainVelocity || state.cruiseSpeed < safeTurnSlopeSpeed
            )
        } else {
            val exitingSlowdown = state.isSlowed
            state.isSlowed = false

            if (minecart.maxSpeed != maxSpeed) {
                minecart.maxSpeed = maxSpeed
            }

            if (exitingSlowdown && state.cruiseSpeed > safeTurnSlopeSpeed) {
                // Immediately restore saved cruising speed along the new post-curve/post-slope heading
                applyTargetHorizontalSpeed(minecart, vel, velSq, state.cruiseSpeed.coerceAtMost(maxSpeed), clampOnly = false)
            } else if (maintainVelocity) {
                syncFlatCruiseSpeed(minecart, state, vel, velSq)
            }
        }
    }

    private fun syncFlatCruiseSpeed(minecart: Minecart, state: CartCruiseState, vel: Vector, velSq: Double) {
        val currentSpeed = sqrt(velSq).coerceAtMost(maxSpeed)
        if (currentSpeed >= state.cruiseSpeed) {
            state.cruiseSpeed = currentSpeed
        } else if (state.cruiseSpeed > 0.0) {
            val target = state.cruiseSpeed.coerceAtMost(maxSpeed)
            applyTargetHorizontalSpeed(minecart, vel, velSq, target, clampOnly = false)
        }
    }

    private fun applyTargetHorizontalSpeed(
        minecart: Minecart,
        vel: Vector,
        velSq: Double,
        targetSpeed: Double,
        clampOnly: Boolean
    ) {
        val targetSq = targetSpeed * targetSpeed
        if (clampOnly && velSq <= targetSq) return
        if (abs(velSq - targetSq) < 0.0004) return

        val scale = targetSpeed / sqrt(velSq)
        vel.x *= scale
        vel.z *= scale
        minecart.velocity = vel
    }

    private class RailHit(
        val shape: RailShape,
        val y: Int,
        val isUnpoweredBrake: Boolean
    )

    private fun requiresSlowdown(
        bukkitWorld: World,
        nmsLevel: ServerLevel,
        x: Int,
        z: Int,
        currentHit: RailHit,
        deltaX: Double,
        deltaZ: Double
    ): Boolean {
        if (isCurveOrSlope(currentHit.shape)) return true

        val dx: Int
        val dz: Int
        if (abs(deltaX) >= abs(deltaZ)) {
            dx = sign(deltaX).toInt()
            dz = 0
        } else {
            dx = 0
            dz = sign(deltaZ).toInt()
        }
        if (dx == 0 && dz == 0) return false

        var probeY = currentHit.y
        for (step in 1..lookAheadSteps) {
            val nextX = x + dx * step
            val nextZ = z + dz * step

            if (!bukkitWorld.isChunkLoaded(nextX shr 4, nextZ shr 4)) {
                return true
            }

            val nextHit = findRailAt(nmsLevel, nextX, probeY, nextZ) ?: return true
            if (isCurveOrSlope(nextHit.shape) || nextHit.isUnpoweredBrake) {
                return true
            }
            probeY = nextHit.y
        }

        return false
    }

    private fun isCurveOrSlope(shape: RailShape): Boolean {
        return shape != RailShape.NORTH_SOUTH && shape != RailShape.EAST_WEST
    }

    private fun findRailAt(nmsLevel: ServerLevel, x: Int, y: Int, z: Int): RailHit? {
        readRail(nmsLevel, x, y, z)?.let { return it }
        readRail(nmsLevel, x, y - 1, z)?.let { return it }
        readRail(nmsLevel, x, y + 1, z)?.let { return it }
        return null
    }

    private fun readRail(nmsLevel: ServerLevel, x: Int, y: Int, z: Int): RailHit? {
        probePos.set(x, y, z)
        val state = nmsLevel.getBlockState(probePos)
        val block = state.block
        if (block is BaseRailBlock) {
            val shape = state.getValue(block.shapeProperty)
            val isBrake = block is PoweredRailBlock && !state.getValue(PoweredRailBlock.POWERED)
            return RailHit(shape, y, isBrake)
        }
        return null
    }

    // Link two minecarts with a Chain, or Sneak + Right-Click with empty hand to unlink
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    fun onInteractMinecart(event: PlayerInteractEntityEvent) {
        if (!isEnabled || !chainLinkingEnabled) return
        if (event.hand != EquipmentSlot.HAND) return
        val clickedCart = event.rightClicked as? Minecart ?: return

        val player = event.player
        val hand = player.inventory.itemInMainHand
        val clickedId = clickedCart.uniqueId

        if (player.isSneaking && hand.type.isAir) {
            if (unlinkCart(clickedId)) {
                event.isCancelled = true
                clickedCart.world.playSound(clickedCart.location, Sound.BLOCK_CHAIN_BREAK, 1.0f, 1.0f)
                player.sendRichMessage("<yellow>Minecart unlinked.</yellow>")
            }
            return
        }

        if (!CHAIN_MATERIALS.contains(hand.type)) return
        event.isCancelled = true

        val pendingFirstId = pendingLinks.remove(player.uniqueId)
        if (pendingFirstId != null && pendingFirstId != clickedId) {
            val firstCart = Bukkit.getEntity(pendingFirstId) as? Minecart
            if (firstCart != null && firstCart.isValid && firstCart.world == clickedCart.world) {
                if (linkedCarts[clickedId] == pendingFirstId) {
                    linkedCarts.remove(clickedId)
                }
                linkedCarts[pendingFirstId] = clickedId
                ensureLinkWorkerRunning()

                clickedCart.world.playSound(clickedCart.location, Sound.BLOCK_CHAIN_PLACE, 1.0f, 1.1f)
                player.sendRichMessage("<green>Minecarts linked!</green>")

                if (player.gameMode != GameMode.CREATIVE) {
                    if (hand.amount <= 1) {
                        player.inventory.setItemInMainHand(null)
                    } else {
                        hand.amount -= 1
                    }
                }
                return
            }
        }

        pendingLinks[player.uniqueId] = clickedId
        clickedCart.world.playSound(clickedCart.location, Sound.BLOCK_CHAIN_STEP, 0.8f, 1.2f)
        player.sendRichMessage("<yellow>First minecart selected. Right-click another minecart with a chain to link.</yellow>")
    }

    private fun ensureLinkWorkerRunning() {
        if (linkTask != null) return

        linkTask = Bukkit.getScheduler().runTaskTimer(plugin, Runnable {
            if (linkedCarts.isEmpty()) {
                linkTask?.cancel()
                linkTask = null
                return@Runnable
            }

            val iterator = linkedCarts.entries.iterator()
            while (iterator.hasNext()) {
                val (frontId, backId) = iterator.next()
                val front = Bukkit.getEntity(frontId) as? Minecart
                val back = Bukkit.getEntity(backId) as? Minecart

                if (front == null || back == null || !front.isValid || !back.isValid || front.world != back.world) {
                    iterator.remove()
                    continue
                }

                val dx = front.x - back.x
                val dy = front.y - back.y
                val dz = front.z - back.z
                val distSq = dx * dx + dy * dy + dz * dz

                if (distSq > maxBreakDistanceSq) {
                    iterator.remove()
                    continue
                }

                if (distSq > linkDistanceSq) {
                    val invDist = 1.0 / sqrt(distSq)
                    val vel = back.velocity
                    back.velocity = Vector(
                        vel.x + dx * invDist * pullStrength,
                        vel.y + dy * invDist * pullStrength,
                        vel.z + dz * invDist * pullStrength
                    )
                } else if (distSq < 1.0 && distSq > 0.0001) {
                    val invDist = 1.0 / sqrt(distSq)
                    val vel = back.velocity
                    back.velocity = Vector(
                        vel.x - dx * invDist * 0.05,
                        vel.y,
                        vel.z - dz * invDist * 0.05
                    )
                }
            }
        }, 1L, 1L)
    }

    private fun unlinkCart(cartId: UUID): Boolean {
        var removed = linkedCarts.remove(cartId) != null
        val iterator = linkedCarts.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value == cartId) {
                iterator.remove()
                removed = true
            }
        }
        return removed
    }

    @EventHandler
    fun onVehicleDestroy(event: VehicleDestroyEvent) {
        if (event.vehicle is Minecart) {
            val id = event.vehicle.uniqueId
            cartStates.remove(id)
            if (linkedCarts.isNotEmpty()) unlinkCart(id)
        }
    }

    @EventHandler
    fun onEntityRemove(event: EntityRemoveFromWorldEvent) {
        if (event.entity is Minecart) {
            val id = event.entity.uniqueId
            cartStates.remove(id)
            if (linkedCarts.isNotEmpty()) unlinkCart(id)
        }
    }

    @EventHandler
    fun onPlayerQuit(event: PlayerQuitEvent) {
        pendingLinks.remove(event.player.uniqueId)
    }
}