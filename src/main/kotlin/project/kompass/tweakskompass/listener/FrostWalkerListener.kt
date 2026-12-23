package project.kompass.tweakskompass.listener

import com.destroystokyo.paper.event.player.PlayerArmorChangeEvent
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import project.kompass.tweakskompass.TweaksKompass
import project.kompass.tweakskompass.util.FrostWalkerUtil

class FrostWalkerListener(private val plugin: TweaksKompass) : Listener {

    private var isEnabled = true
    private var bedrockAirborneEnabled = true
    private var maxFallDistance = 2.0f

    init {
        reloadConfig()
        for (player in Bukkit.getOnlinePlayers()) {
            refreshPlayerBoots(player)
        }
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("frost-walker.enabled", true)
        bedrockAirborneEnabled = cfg.getBoolean("frost-walker.bedrock-airborne-freeze", true)
        maxFallDistance = cfg.getDouble("frost-walker.max-fall-distance", 2.0).toFloat().coerceAtLeast(0.5f)
    }

    private fun refreshPlayerBoots(player: Player) {
        val boots = player.inventory.boots
        val level = if (boots.type.isAir) 0 else boots.getEnchantmentLevel(Enchantment.FROST_WALKER)
        if (level > 0) {
            FrostWalkerUtil.playerFrostLevels[player.uniqueId] = level
        } else {
            FrostWalkerUtil.playerFrostLevels.remove(player.uniqueId)
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onArmorChange(event: PlayerArmorChangeEvent) {
        if (event.slotType != PlayerArmorChangeEvent.SlotType.FEET) return
        val newItem = event.newItem
        val level = if (newItem.type.isAir) 0 else newItem.getEnchantmentLevel(Enchantment.FROST_WALKER)
        if (level > 0) {
            FrostWalkerUtil.playerFrostLevels[event.player.uniqueId] = level
        } else {
            FrostWalkerUtil.playerFrostLevels.remove(event.player.uniqueId)
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerJoin(event: PlayerJoinEvent) {
        refreshPlayerBoots(event.player)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerRespawn(event: PlayerRespawnEvent) {
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (event.player.isOnline) {
                refreshPlayerBoots(event.player)
            }
        })
    }

    @EventHandler
    fun onPlayerQuit(event: PlayerQuitEvent) {
        FrostWalkerUtil.playerFrostLevels.remove(event.player.uniqueId)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlayerMove(event: PlayerMoveEvent) {
        if (!isEnabled || !bedrockAirborneEnabled) return
        if (FrostWalkerUtil.playerFrostLevels.isEmpty()) return
        if (!event.hasChangedPosition()) return

        val player = event.player
        val level = FrostWalkerUtil.getCachedLevel(player.uniqueId)
        if (level <= 0) return

        if (player.gameMode == GameMode.SPECTATOR ||
            player.isFlying ||
            player.isGliding ||
            player.isInsideVehicle ||
            player.isInWater
        ) {
            return
        }

        // Preserve deep MLG water landings
        if (player.fallDistance >= maxFallDistance) return

        val from = event.from
        val to = event.to

        val toX = to.blockX
        val toY = to.blockY
        val toZ = to.blockZ

        // Only evaluate when crossing a block boundary
        if (from.blockX == toX && from.blockY == toY && from.blockZ == toZ) return

        val world = to.world ?: return
        val isAirborne = !(player as Entity).isOnGround

        // Detect half-standing on a block edge over water (player hitbox half-width is 0.3)
        val fracX = to.x - toX
        val fracZ = to.z - toZ
        val isHalfOnEdge = fracX < 0.3 || fracX > 0.7 || fracZ < 0.3 || fracZ > 0.7

        val maxDepth = if (isAirborne || isHalfOnEdge || world.getType(toX, toY - 1, toZ).isAir) 2 else 1

        FrostWalkerUtil.freezeWaterAround(world, toX, toY, toZ, level, maxDepth)
    }
}