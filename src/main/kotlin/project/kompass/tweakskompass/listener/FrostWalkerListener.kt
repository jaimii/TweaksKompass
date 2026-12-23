package project.kompass.tweakskompass.listener

import org.bukkit.GameMode
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Entity
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerMoveEvent
import project.kompass.tweakskompass.TweaksKompass
import project.kompass.tweakskompass.util.FrostWalkerUtil
import kotlin.math.floor
import kotlin.math.sqrt

class FrostWalkerListener(private val plugin: TweaksKompass) : Listener {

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

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlayerMove(event: PlayerMoveEvent) {
        if (!isEnabled || !bedrockAirborneEnabled) return
        if (!event.hasChangedPosition()) return

        val player = event.player

        // 1. O(1) Boot Check (works with /enchant, creative, and survival)
        val boots = player.inventory.boots
        if (boots.type.isAir) return

        val level = boots.getEnchantmentLevel(Enchantment.FROST_WALKER)
        if (level <= 0) return

        // Only skip when head is submerged (isUnderWater), NOT when toes briefly graze water surface!
        if (player.gameMode == GameMode.SPECTATOR ||
            player.isFlying ||
            player.isGliding ||
            player.isInsideVehicle ||
            player.isUnderWater
        ) {
            return
        }

        // Preserve deep cliff MLG water landings
        if (player.fallDistance >= maxFallDistance) return

        val from = event.from
        val to = event.to
        val world = to.world ?: return

        val dx = to.x - from.x
        val dz = to.z - from.z
        val horizSpeedSq = dx * dx + dz * dz

        val isAirborne = !(player as Entity).isOnGround

        // 2. Forward Velocity Prediction:
        // Projects the freeze disk 2.0 blocks ahead while sprint-jumping so Frosted Ice arrives
        // on the client BEFORE your feet reach the landing block (eliminates network ping dips!)
        val centerX: Int
        val centerZ: Int
        if (horizSpeedSq > 0.0025) {
            val invSpeed = 1.0 / sqrt(horizSpeedSq)
            val lookAhead = if (isAirborne || player.isSprinting) 2.0 else 1.0
            centerX = floor(to.x + dx * invSpeed * lookAhead).toInt()
            centerZ = floor(to.z + dz * invSpeed * lookAhead).toInt()
        } else {
            centerX = to.blockX
            centerZ = to.blockZ
        }

        val toY = to.blockY
        val maxDepth = if (isAirborne) 3 else 2

        FrostWalkerUtil.freezeWaterAround(world, centerX, toY, centerZ, level, maxDepth)
    }
}