package project.kompass.tweakskompass.listener

import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.inventory.PrepareAnvilEvent
import project.kompass.tweakskompass.TweaksKompass
import project.kompass.tweakskompass.util.AnvilEnchantmentRules

class TridentAnvilListener(private val plugin: TweaksKompass) : Listener {

    companion object {
        private const val ANVIL_REPAIR_COST = 5
    }

    private var allowBowLooting = true
    private var allowCrossbowLooting = true

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        val bowLootingActive = cfg.getBoolean("arrow-settings.enabled", true) &&
                cfg.getBoolean("arrow-settings.bow-looting.enabled", true) &&
                cfg.getBoolean("arrow-settings.bow-looting.allow-anvil-enchanting", true)
        allowBowLooting = bowLootingActive
        allowCrossbowLooting = bowLootingActive &&
                cfg.getBoolean("arrow-settings.bow-looting.include-crossbows", true)
    }

    @EventHandler
    fun onAnvilUse(event: PrepareAnvilEvent) {
        val first = event.inventory.getItem(0) ?: return
        val second = event.inventory.getItem(1) ?: return
        if (first.type.isAir || second.type.isAir) return

        // Delegate Pet Armor and Shears to their dedicated listeners
        if (AnvilEnchantmentRules.isPetArmor(first) || first.type == Material.SHEARS) return

        val incoming = AnvilEnchantmentRules.extractIncomingEnchants(second)
        if (incoming.isEmpty()) return

        val existingResult = event.result
        val result = (existingResult ?: first).clone()
        var added = 0

        for ((enchant, incomingLvl) in incoming) {
            if (!AnvilEnchantmentRules.canApplyEnchantment(result, enchant, allowBowLooting, allowCrossbowLooting)) {
                continue
            }

            val cur = AnvilEnchantmentRules.getEnchantLevel(result, enchant)
            val next = minOf(
                if (cur == incomingLvl) cur + 1 else maxOf(cur, incomingLvl),
                enchant.maxLevel
            )

            if (next > cur) {
                AnvilEnchantmentRules.addEnchant(result, enchant, next)
                added++
            }
        }

        if (added > 0) {
            val renameText = event.view.renameText
            if (!renameText.isNullOrEmpty()) {
                val meta = result.itemMeta
                if (meta != null) {
                    meta.displayName(Component.text(renameText))
                    result.itemMeta = meta
                }
            }

            event.result = result
            if (existingResult == null || event.view.repairCost <= 0) {
                event.view.repairCost = minOf(added, ANVIL_REPAIR_COST)
            }
        }
    }
}