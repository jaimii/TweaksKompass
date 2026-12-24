package project.kompass.tweakskompass.listener

import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.Trident
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDeathEvent
import project.kompass.tweakskompass.TweaksKompass
import project.kompass.tweakskompass.util.TridentUtil

class RangedLootingListener(private val plugin: TweaksKompass) : Listener {

    private var isEnabled = true

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        isEnabled = plugin.config.getBoolean("trident-settings.enabled", true)
    }

    @EventHandler(priority = EventPriority.NORMAL)
    fun onEntityDeath(event: EntityDeathEvent) {
        if (!isEnabled) return

        val mob = event.entity as? Mob ?: return
        val damageEvent = mob.lastDamageCause as? EntityDamageByEntityEvent ?: return
        val trident = damageEvent.damager as? Trident ?: return

        val level = trident.itemStack.getEnchantmentLevel(Enchantment.LOOTING)
        if (level <= 0) return

        val shooter = trident.shooter as? Player ?: return
        TridentUtil.applyProjectileLooting(event, mob, shooter, level)
    }
}