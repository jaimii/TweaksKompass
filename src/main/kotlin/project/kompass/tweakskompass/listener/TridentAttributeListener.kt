package project.kompass.tweakskompass.listener

import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.attribute.Attribute
import org.bukkit.attribute.AttributeModifier
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.player.*
import org.bukkit.inventory.EquipmentSlotGroup
import org.bukkit.inventory.ItemStack
import project.kompass.tweakskompass.TweaksKompass
import project.kompass.tweakskompass.util.TridentUtil
import project.kompass.tweakskompass.util.isSpear
import project.kompass.tweakskompass.util.isTrident

class TridentAttributeListener(private val plugin: TweaksKompass) : Listener {

    companion object {
        // Vanilla Trident effective attack speed is 1.1 (Player base 4.0 + Trident -2.9)
        private const val VANILLA_TRIDENT_ATTACK_SPEED = 1.1
        private const val LUNGE_COOLDOWN_TICKS = 6.0
        private const val LUNGE_ATTACK_SPEED = 20.0 / LUNGE_COOLDOWN_TICKS
    }

    private var isTridentEnabled = true
    private var tridentReach = 4.5
    private var tridentAttackSpeed = 1.3
    private var isSpearLungeEnabled = true

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isTridentEnabled = cfg.getBoolean("trident-settings.enabled", true)
        tridentReach = cfg.getDouble("trident-settings.reach-distance", 4.5).coerceAtLeast(3.0)
        tridentAttackSpeed = cfg.getDouble("trident-settings.attack-speed", 1.3).coerceIn(0.1, 4.0)
        isSpearLungeEnabled = cfg.getBoolean("spear-settings.enabled", true) &&
                cfg.getBoolean("spear-settings.lunge-fast-cooldown", true)

        for (player in Bukkit.getOnlinePlayers()) {
            refreshHeldAttributes(player)
        }
    }

    fun cleanupAllPlayers() {
        for (player in Bukkit.getOnlinePlayers()) {
            resetAttributes(player)
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerJoin(event: PlayerJoinEvent) {
        // Immediately strips any previously leaked persistent modifiers from older versions
        refreshHeldAttributes(event.player)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerQuit(event: PlayerQuitEvent) {
        resetAttributes(event.player)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerRespawn(event: PlayerRespawnEvent) {
        scheduleRefresh(event.player)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerChangedWorld(event: PlayerChangedWorldEvent) {
        refreshHeldAttributes(event.player)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onItemHold(event: PlayerItemHeldEvent) {
        val player = event.player
        val newItem = player.inventory.getItem(event.newSlot)
        applyForItem(player, newItem)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onSwapHands(event: PlayerSwapHandItemsEvent) {
        // Off-hand item is becoming the new main-hand item
        applyForItem(event.player, event.mainHandItem)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPlayerDropItem(event: PlayerDropItemEvent) {
        scheduleRefresh(event.player)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onInventoryClick(event: InventoryClickEvent) {
        val player = event.whoClicked as? Player ?: return
        scheduleRefresh(player)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onInventoryClose(event: InventoryCloseEvent) {
        val player = event.player as? Player ?: return
        refreshHeldAttributes(player)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onItemPickup(event: EntityPickupItemEvent) {
        val player = event.entity as? Player ?: return
        val item = event.item.itemStack
        if (item.isTrident() || item.isSpear()) {
            scheduleRefresh(player)
        }
    }

    @Suppress("DEPRECATION")
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onTridentPickup(event: PlayerPickupArrowEvent) {
        if (event.arrow is org.bukkit.entity.Trident) {
            scheduleRefresh(event.player)
        }
    }

    private fun scheduleRefresh(player: Player) {
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (player.isOnline) {
                refreshHeldAttributes(player)
            }
        })
    }

    private fun refreshHeldAttributes(player: Player) {
        applyForItem(player, player.inventory.itemInMainHand)
    }

    private fun applyForItem(player: Player, held: ItemStack?) {
        resetAttributes(player)

        if (isTridentEnabled && held.isTrident()) {
            applyTridentAttributes(player)
        } else if (isSpearLungeEnabled && held.isSpear()) {
            applySpearAttributes(player, held)
        }
    }

    private fun applyTridentAttributes(player: Player) {
        applyRangeModifier(player, Attribute.ENTITY_INTERACTION_RANGE, tridentReach, TridentUtil.RANGE_KEY)
        applyRangeModifier(player, Attribute.BLOCK_INTERACTION_RANGE, tridentReach, TridentUtil.BLOCK_RANGE_KEY)

        val speedInstance = player.getAttribute(Attribute.ATTACK_SPEED) ?: return
        speedInstance.removeModifier(TridentUtil.SPEED_KEY)

        // Exact delta from vanilla Trident speed (1.1) to configured speed (default 1.3 -> +0.2)
        val delta = tridentAttackSpeed - VANILLA_TRIDENT_ATTACK_SPEED
        if (delta != 0.0) {
            speedInstance.addTransientModifier(
                AttributeModifier(
                    TridentUtil.SPEED_KEY,
                    delta,
                    AttributeModifier.Operation.ADD_NUMBER,
                    EquipmentSlotGroup.MAINHAND
                )
            )
        }
    }

    private fun applySpearAttributes(player: Player, spear: ItemStack?) {
        if (spear != null && spear.containsEnchantment(Enchantment.LUNGE)) {
            val speedInstance = player.getAttribute(Attribute.ATTACK_SPEED) ?: return
            speedInstance.removeModifier(TridentUtil.SPEED_KEY)

            val modifierAmount = LUNGE_ATTACK_SPEED - 1.2
            speedInstance.addTransientModifier(
                AttributeModifier(
                    TridentUtil.SPEED_KEY,
                    modifierAmount,
                    AttributeModifier.Operation.ADD_NUMBER,
                    EquipmentSlotGroup.MAINHAND
                )
            )
        }
    }

    private fun applyRangeModifier(player: Player, attribute: Attribute, targetValue: Double, key: NamespacedKey) {
        val instance = player.getAttribute(attribute) ?: return
        instance.removeModifier(key)
        val delta = targetValue - instance.baseValue
        if (delta != 0.0) {
            instance.addTransientModifier(
                AttributeModifier(
                    key,
                    delta,
                    AttributeModifier.Operation.ADD_NUMBER,
                    EquipmentSlotGroup.MAINHAND
                )
            )
        }
    }

    private fun resetAttributes(player: Player) {
        player.getAttribute(Attribute.ENTITY_INTERACTION_RANGE)?.removeModifier(TridentUtil.RANGE_KEY)
        player.getAttribute(Attribute.BLOCK_INTERACTION_RANGE)?.removeModifier(TridentUtil.BLOCK_RANGE_KEY)
        player.getAttribute(Attribute.ATTACK_SPEED)?.removeModifier(TridentUtil.SPEED_KEY)
    }
}