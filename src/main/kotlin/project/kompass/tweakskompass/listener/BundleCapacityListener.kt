package project.kompass.tweakskompass.listener

import org.bukkit.Sound
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.BundleMeta
import project.kompass.tweakskompass.TweaksKompass
import project.kompass.tweakskompass.util.isBundle

class BundleCapacityListener(private val plugin: TweaksKompass) : Listener {

    private var isEnabled = true
    private var maxCapacity = 128

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("food-and-storage.bundle-capacity.enabled", true)
        val capacityStacks = cfg.getInt(
            "food-and-storage.bundle-capacity.stacks",
            cfg.getInt("bundle-capacity-stacks", 2)
        ).coerceAtLeast(1)
        maxCapacity = capacityStacks * 64
    }

    private fun getBundleWeight(meta: BundleMeta): Int {
        var weight = 0
        for (item in meta.items) {
            val maxStack = item.maxStackSize.coerceAtLeast(1)
            weight += item.amount * (64 / maxStack)
        }
        return weight
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onBundleClick(event: InventoryClickEvent) {
        if (!isEnabled || event.click != ClickType.RIGHT) return

        val player = event.whoClicked as? Player ?: return
        val cursor = event.cursor
        val current = event.currentItem ?: return
        if (cursor.type.isAir || current.type.isAir) return

        val currentIsBundle = current.isBundle()
        val cursorIsBundle = cursor.isBundle()
        if (currentIsBundle == cursorIsBundle) return

        event.isCancelled = true

        if (currentIsBundle) {
            val emptied = addItemToBundle(current, cursor, player)
            player.setItemOnCursor(if (emptied) null else cursor)
            event.setCurrentItem(current)
        } else {
            val emptied = addItemToBundle(cursor, current, player)
            player.setItemOnCursor(cursor)
            event.setCurrentItem(if (emptied) null else current)
        }
    }

    /**
     * Inserts as many items as fit into [bundle]. Returns true if [item] was completely emptied.
     */
    private fun addItemToBundle(bundle: ItemStack, item: ItemStack, player: Player): Boolean {
        val meta = bundle.itemMeta as? BundleMeta ?: return false
        val remainingWeight = maxCapacity - getBundleWeight(meta)
        if (remainingWeight <= 0) return false

        val maxStack = item.maxStackSize.coerceAtLeast(1)
        val itemWeightMultiplier = (64 / maxStack).coerceAtLeast(1)
        val maxItemsCanFit = remainingWeight / itemWeightMultiplier
        if (maxItemsCanFit <= 0) return false

        val amountToAdd = minOf(item.amount, maxItemsCanFit)
        if (amountToAdd <= 0) return false

        val addStack = item.clone()
        addStack.amount = amountToAdd
        meta.addItem(addStack)
        bundle.itemMeta = meta

        player.playSound(player.location, Sound.ITEM_BUNDLE_INSERT, 1.0f, 1.0f)

        val remaining = item.amount - amountToAdd
        if (remaining <= 0) {
            item.amount = 0
            return true
        }
        item.amount = remaining
        return false
    }
}