package project.kompass.tweakskompass.listener

import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Entity
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import project.kompass.tweakskompass.TweaksKompass
import project.kompass.tweakskompass.util.FrostWalkerUtil
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class FrostWalkerListener(private val plugin: TweaksKompass) : Listener {

    // 2-tick throttle per player allows smooth sub-block edge & mid-jump freezing without spamming every tick
    private val lastFreezeTick = ConcurrentHashMap<UUID, Int>()

    private var isEnabled = true
    private var bedrockAirborneEnabled = true
    private var maxFallDistance = 3.0f

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("frost-walker.enabled", true)
        bedrockAirborneEnabled = cfg.getBoolean("frost-walker.bedrock-airborne-freeze", true)
        maxFallDistance = cfg.getDouble("frost-walker.max-fall-distance", 3.0).toFloat().coerceAtLeast(1.0f)
    }

    @EventHandler
    fun onPlayerQuit(event: PlayerQuitEvent) {
        lastFreezeTick.remove(event.player.uniqueId)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlayerMove(event: PlayerMoveEvent) {
        if (!isEnabled || !bedrockAirborneEnabled) return
        if (!event.hasChangedPosition()) return

        val player = event.player

        // 1. Instant O(1) Boot Check (Works even with /enchant or custom equipment changes)
        val boots = player.inventory.boots
        if (boots.type.isAir) return

        val level = boots.getEnchantmentLevel(Enchantment.FROST_WALKER)
        if (level <= 0) return

        if (player.gameMode == GameMode.SPECTATOR ||
            player.isFlying ||
            player.isGliding ||
            player.isInsideVehicle ||
            player.isInWater
        ) {
            return
        }

        // Preserve deep MLG cliff falls into water
        if (player.fallDistance >= maxFallDistance) return

        // 2. Throttle to once every 2 ticks (~10 Hz) so sub-block edge walking and mid-jump arcs always trigger
        val currentTick = Bukkit.getCurrentTick()
        val lastTick = lastFreezeTick[player.uniqueId] ?: -10
        if (currentTick - lastTick < 2) return
        lastFreezeTick[player.uniqueId] = currentTick

        val to = event.to
        val world = to.world ?: return

        val toX = to.blockX
        val toY = to.blockY
        val toZ = to.blockZ

        val isAirborne = !(player as Entity).isOnGround

        // Depth 3 while airborne/jumping (covers Jump Boost & jumping off blocks above water)
        // Depth 2 while grounded (covers standing on full blocks or slabs 1 block above water)
        val maxDepth = if (isAirborne) 3 else 2

        FrostWalkerUtil.freezeWaterAround(world, toX, toY, toZ, level, maxDepth)
    }
}