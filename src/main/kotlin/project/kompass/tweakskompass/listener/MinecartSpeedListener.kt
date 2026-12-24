package project.kompass.tweakskompass.listener

import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.entity.Minecart
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.vehicle.VehicleCreateEvent
import org.bukkit.event.vehicle.VehicleDestroyEvent
import org.bukkit.event.world.ChunkLoadEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.scheduler.BukkitTask
import org.bukkit.util.Vector
import project.kompass.tweakskompass.TweaksKompass
import java.util.EnumSet
import java.util.UUID
import kotlin.math.sqrt

class MinecartSpeedListener(private val plugin: TweaksKompass) : Listener {

    companion object {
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

    // Maps front cart UUID -> trailing cart UUID; single self-canceling task runs only when non-empty
    private val linkedCarts = HashMap<UUID, UUID>()
    private val pendingLinks = HashMap<UUID, UUID>()
    private var linkTask: BukkitTask? = null

    private var isEnabled = true
    private var maxSpeed = 2.5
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
        chainLinkingEnabled = cfg.getBoolean("minecart-settings.chain-linking.enabled", true)
        linkDistance = cfg.getDouble("minecart-settings.chain-linking.link-distance", 3.5).coerceIn(1.5, 8.0)
        linkDistanceSq = linkDistance * linkDistance
        maxBreakDistanceSq = (linkDistance * 3.0) * (linkDistance * 3.0)
        pullStrength = cfg.getDouble("minecart-settings.chain-linking.pull-strength", 0.15).coerceIn(0.05, 0.5)

        if (!isEnabled || !chainLinkingEnabled) {
            cleanup()
        }
        applyAllLoadedMinecarts()
    }

    fun cleanup() {
        linkTask?.cancel()
        linkTask = null
        linkedCarts.clear()
        pendingLinks.clear()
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

    // Link two minecarts with a Chain, or Sneak + Right-Click with empty hand to unlink
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    fun onInteractMinecart(event: PlayerInteractEntityEvent) {
        if (!isEnabled || !chainLinkingEnabled) return
        if (event.hand != EquipmentSlot.HAND) return
        val clickedCart = event.rightClicked as? Minecart ?: return

        val player = event.player
        val hand = player.inventory.itemInMainHand
        val clickedId = clickedCart.uniqueId

        // Sneak + empty hand unlinks any chain attached to this minecart
        if (player.isSneaking && hand.type.isAir) {
            val removed = unlinkCart(clickedId)
            if (removed) {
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
                // Prevent circular 2-cart self-loop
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
        if (event.vehicle is Minecart && linkedCarts.isNotEmpty()) {
            unlinkCart(event.vehicle.uniqueId)
        }
    }

    @EventHandler
    fun onEntityRemove(event: EntityRemoveFromWorldEvent) {
        if (event.entity is Minecart && linkedCarts.isNotEmpty()) {
            unlinkCart(event.entity.uniqueId)
        }
    }

    @EventHandler
    fun onPlayerQuit(event: PlayerQuitEvent) {
        pendingLinks.remove(event.player.uniqueId)
    }
}