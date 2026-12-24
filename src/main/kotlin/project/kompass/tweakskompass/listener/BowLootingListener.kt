package project.kompass.tweakskompass.listener

import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.entity.Trident
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.EntityShootBowEvent
import org.bukkit.event.inventory.PrepareAnvilEvent
import org.bukkit.persistence.PersistentDataType
import project.kompass.tweakskompass.TweaksKompass
import project.kompass.tweakskompass.util.AnvilEnchantmentRules
import project.kompass.tweakskompass.util.TridentUtil

class BowLootingListener(private val plugin: TweaksKompass) : Listener {

    private var isEnabled = true
    private var allowAnvilEnchanting = true
    private var includeCrossbows = true

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("arrow-settings.enabled", true) &&
                cfg.getBoolean("arrow-settings.bow-looting.enabled", true)
        allowAnvilEnchanting = cfg.getBoolean("arrow-settings.bow-looting.allow-anvil-enchanting", true)
        includeCrossbows = cfg.getBoolean("arrow-settings.bow-looting.include-crossbows", true)
    }

    private fun isSupportedBow(type: Material): Boolean {
        return type == Material.BOW || (includeCrossbows && type == Material.CROSSBOW)
    }

    // 1. Standalone Anvil Looting support for Bows (& optional Crossbows)
    // Runs at LOW so TridentAnvilListener (NORMAL) can merge any additional enchantments cleanly
    @EventHandler(priority = EventPriority.LOW)
    fun onAnvilPrepare(event: PrepareAnvilEvent) {
        if (!isEnabled || !allowAnvilEnchanting) return

        val first = event.inventory.getItem(0) ?: return
        val second = event.inventory.getItem(1) ?: return
        if (!isSupportedBow(first.type) || second.type.isAir) return

        val incomingLevel = AnvilEnchantmentRules.getEnchantLevel(second, Enchantment.LOOTING)
        if (incomingLevel <= 0) return

        val existingResult = event.result
        val result = (existingResult ?: first).clone()
        val curLevel = result.getEnchantmentLevel(Enchantment.LOOTING)
        val nextLevel = minOf(
            if (curLevel == incomingLevel) curLevel + 1 else maxOf(curLevel, incomingLevel),
            Enchantment.LOOTING.maxLevel
        )
        if (nextLevel <= curLevel) return

        result.addUnsafeEnchantment(Enchantment.LOOTING, nextLevel)

        val rename = event.view.renameText
        if (!rename.isNullOrEmpty()) {
            val meta = result.itemMeta
            if (meta != null) {
                meta.displayName(Component.text(rename))
                result.itemMeta = meta
            }
        }

        event.result = result
        if (existingResult == null || event.view.repairCost <= 0) {
            event.view.repairCost = nextLevel * 2
        }
    }

    // 2. Tag arrows & crossbow projectiles with the bow's Looting level
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onBowShoot(event: EntityShootBowEvent) {
        if (!isEnabled) return
        if (event.entity !is Player) return

        val bow = event.bow ?: return
        if (!isSupportedBow(bow.type)) return

        val level = bow.getEnchantmentLevel(Enchantment.LOOTING)
        if (level > 0) {
            event.projectile.persistentDataContainer.set(
                TridentUtil.LOOTING_KEY,
                PersistentDataType.INTEGER,
                level
            )
        }
    }

    // 3. Apply true 26.3 Looting for non-Trident projectile kills (runs before CustomFoodListener HIGHEST)
    @EventHandler(priority = EventPriority.NORMAL)
    fun onEntityDeath(event: EntityDeathEvent) {
        if (!isEnabled) return

        val mob = event.entity as? Mob ?: return
        val damageEvent = mob.lastDamageCause as? EntityDamageByEntityEvent ?: return
        val projectile = damageEvent.damager as? Projectile ?: return
        if (projectile is Trident) return

        val level = projectile.persistentDataContainer.getOrDefault(
            TridentUtil.LOOTING_KEY,
            PersistentDataType.INTEGER,
            0
        )
        if (level <= 0) return

        val shooter = projectile.shooter as? Player ?: return
        TridentUtil.applyProjectileLooting(event, mob, shooter, level)
    }
}