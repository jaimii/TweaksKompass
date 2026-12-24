package project.kompass.tweakskompass.listener

import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.player.PlayerItemDamageEvent
import project.kompass.tweakskompass.TweaksKompass
import java.time.Duration
import java.util.EnumSet
import java.util.UUID

class ArmorDurabilityListener(private val plugin: TweaksKompass) : Listener {

    companion object {
        private val ARMOR_MATERIALS: Set<Material> = EnumSet.noneOf(Material::class.java).apply {
            for (material in Material.entries) {
                val name = material.name
                if (name.startsWith("LEGACY_")) continue
                if (name.contains("HELMET") || name.contains("CHESTPLATE") || name.contains("LEGGINGS") || name.contains("BOOTS")) {
                    add(material)
                }
            }
        }
    }

    private val thornsTriggeredTicks: Cache<UUID, Int> = CacheBuilder.newBuilder()
        .expireAfterWrite(Duration.ofSeconds(5))
        .build()

    private var isEnabled = true
    private var multiplier = 0.5
    private var flatModifier = 0

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("custom-armor-durability.enabled", true)
        multiplier = cfg.getDouble(
            "custom-armor-durability.multiplier",
            cfg.getDouble("armor-durability-multiplier", 0.5)
        )
        flatModifier = cfg.getInt(
            "custom-armor-durability.flat-modifier",
            cfg.getInt("armor-durability-flat-modifier", 0)
        )
    }

    @EventHandler
    fun onThornsDamage(event: EntityDamageByEntityEvent) {
        if (!isEnabled) return
        if (event.cause == EntityDamageEvent.DamageCause.THORNS) {
            val player = event.damager as? Player ?: return
            thornsTriggeredTicks.put(player.uniqueId, Bukkit.getCurrentTick())
        }
    }

    @EventHandler
    fun onPlayerItemDamage(event: PlayerItemDamageEvent) {
        if (!isEnabled) return

        val item = event.item
        if (!ARMOR_MATERIALS.contains(item.type)) return

        val player = event.player
        val lastThornsTick = thornsTriggeredTicks.getIfPresent(player.uniqueId)
        val isThornsDamage = lastThornsTick != null &&
                lastThornsTick == Bukkit.getCurrentTick() &&
                item.containsEnchantment(Enchantment.THORNS)

        val damage = event.damage
        event.damage = if (isThornsDamage) {
            (damage / 2).coerceAtLeast(1)
        } else {
            (damage * multiplier + flatModifier).toInt().coerceAtLeast(0)
        }
    }
}