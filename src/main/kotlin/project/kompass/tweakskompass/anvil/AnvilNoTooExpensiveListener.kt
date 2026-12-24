package project.kompass.tweakskompass.anvil

import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryType
import org.bukkit.event.inventory.PrepareAnvilEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.meta.Damageable
import project.kompass.tweakskompass.TweaksKompass
import project.kompass.tweakskompass.util.AnvilEnchantmentRules

class AnvilNoTooExpensiveListener(private val plugin: TweaksKompass) : Listener {

    private var removeLimitEnabled = true
    private var allowBowLooting = true
    private var allowCrossbowLooting = true

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        removeLimitEnabled = cfg.getBoolean("anvil-settings.remove-too-expensive-limit", true)
        val bowLootingActive = cfg.getBoolean("arrow-settings.enabled", true) &&
                cfg.getBoolean("arrow-settings.bow-looting.enabled", true) &&
                cfg.getBoolean("arrow-settings.bow-looting.allow-anvil-enchanting", true)
        allowBowLooting = bowLootingActive
        allowCrossbowLooting = bowLootingActive &&
                cfg.getBoolean("arrow-settings.bow-looting.include-crossbows", true)
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onAnvilPrepare(event: PrepareAnvilEvent) {
        if (!removeLimitEnabled) return

        val player = event.view.player as? Player ?: return
        val view = event.view

        view.maximumRepairCost = Int.MAX_VALUE - 10

        if (view.repairCost in 0..39) {
            onRemove(player)
            return
        }

        val input = event.inventory.getItem(0) ?: return
        if (input.type.isAir) return
        val combineWith = event.inventory.getItem(1)

        val rename = view.renameText
        val hasRename = !rename.isNullOrEmpty()

        val result = input.clone()
        var cost = 40.0f
        var applied = 0

        if (combineWith != null && !combineWith.type.isAir) {
            val incomingEnchants = AnvilEnchantmentRules.extractIncomingEnchants(combineWith)

            for ((enchant, level) in incomingEnchants) {
                if (!AnvilEnchantmentRules.canApplyEnchantment(result, enchant, allowBowLooting, allowCrossbowLooting)) {
                    continue
                }

                val curLvl = AnvilEnchantmentRules.getEnchantLevel(result, enchant)
                val nextLvl = minOf(
                    if (curLvl == level) curLvl + 1 else maxOf(curLvl, level),
                    enchant.maxLevel
                )

                if (nextLvl > curLvl) {
                    AnvilEnchantmentRules.addEnchant(result, enchant, nextLvl)
                    applied++
                    cost += nextLvl * 1.5f
                }
            }

            if (applied == 0 && combineWith.type == input.type) {
                val damageMeta = result.itemMeta as? Damageable
                if (damageMeta != null && damageMeta.damage > 0) {
                    damageMeta.damage = maxOf(0, damageMeta.damage - (input.type.maxDurability / 4))
                    result.itemMeta = damageMeta
                    applied++
                    cost += 2.0f
                }
            }
        }

        if (hasRename) {
            val resultMeta = result.itemMeta
            if (resultMeta != null) {
                resultMeta.displayName(Component.text(rename))
                result.itemMeta = resultMeta
                cost += 1.0f
                applied++
            }
        }

        if (applied == 0) return

        val finalCost = cost.toInt()
        event.result = result
        view.repairCost = finalCost

        AnvilPacketListener.preparing[player.uniqueId] = finalCost
        AnvilPacketListener.sendSpoofedCreativeAbilities(player)
    }

    @EventHandler
    fun onClose(event: InventoryCloseEvent) {
        val player = event.player as? Player ?: return
        if (event.view.topInventory.type == InventoryType.ANVIL) {
            onRemove(player)
        }
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        onRemove(event.player)
    }

    private fun onRemove(player: Player) {
        if (AnvilPacketListener.preparing.remove(player.uniqueId) != null) {
            AnvilPacketListener.restoreAbilities(player)
        }
    }
}