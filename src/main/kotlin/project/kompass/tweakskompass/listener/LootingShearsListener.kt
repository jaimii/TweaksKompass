package project.kompass.tweakskompass.listener

import net.kyori.adventure.text.Component
import org.bukkit.DyeColor
import org.bukkit.Material
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.MushroomCow
import org.bukkit.entity.Sheep
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.PrepareAnvilEvent
import org.bukkit.event.player.PlayerShearEntityEvent
import org.bukkit.inventory.ItemStack
import project.kompass.tweakskompass.TweaksKompass
import project.kompass.tweakskompass.util.AnvilEnchantmentRules
import java.util.EnumMap
import java.util.concurrent.ThreadLocalRandom

class LootingShearsListener(private val plugin: TweaksKompass) : Listener {

    companion object {
        private val WOOL_BY_COLOR: Map<DyeColor, Material> = EnumMap<DyeColor, Material>(DyeColor::class.java).apply {
            for (color in DyeColor.entries) {
                Material.getMaterial("${color.name}_WOOL")?.let { put(color, it) }
            }
        }
    }

    private var isEnabled = true
    private var allowAnvilEnchanting = true

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("shears-looting.enabled", true)
        allowAnvilEnchanting = cfg.getBoolean("shears-looting.allow-anvil-enchanting", true)
    }

    // 1. Allow Looting I-III onto Shears in an Anvil
    @EventHandler
    fun onAnvilPrepare(event: PrepareAnvilEvent) {
        if (!isEnabled || !allowAnvilEnchanting) return

        val first = event.inventory.getItem(0) ?: return
        val second = event.inventory.getItem(1) ?: return
        if (first.type != Material.SHEARS || second.type.isAir) return

        val incomingLevel = AnvilEnchantmentRules.getEnchantLevel(second, Enchantment.LOOTING)
        if (incomingLevel <= 0) return

        val result = (event.result ?: first).clone()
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
        event.view.repairCost = nextLevel * 2
    }

    // 2. Extra wool/mushroom drops when shearing with Looting Shears
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    fun onPlayerShear(event: PlayerShearEntityEvent) {
        if (!isEnabled) return

        val looting = event.item.getEnchantmentLevel(Enchantment.LOOTING)
        if (looting <= 0) return

        val bonus = ThreadLocalRandom.current().nextInt(looting + 1)
        if (bonus <= 0) return

        when (val entity = event.entity) {
            is Sheep -> {
                val woolMat = WOOL_BY_COLOR[entity.color ?: DyeColor.WHITE] ?: Material.WHITE_WOOL
                entity.world.dropItemNaturally(entity.location, ItemStack(woolMat, bonus))
            }
            is MushroomCow -> {
                val shroom = if (entity.variant == MushroomCow.Variant.BROWN) {
                    Material.BROWN_MUSHROOM
                } else {
                    Material.RED_MUSHROOM
                }
                entity.world.dropItemNaturally(entity.location, ItemStack(shroom, bonus))
            }
        }
    }
}