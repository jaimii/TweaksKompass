package project.kompass.tweakskompass.listener

import io.papermc.paper.event.player.PlayerTradeEvent
import org.bukkit.entity.AbstractVillager
import org.bukkit.entity.WanderingTrader
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.VillagerAcquireTradeEvent
import org.bukkit.event.inventory.InventoryOpenEvent
import org.bukkit.event.player.PlayerInteractEntityEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.MerchantInventory
import project.kompass.tweakskompass.TweaksKompass

class VillagerRestockListener(private val plugin: TweaksKompass) : Listener {

    companion object {
        private const val UNLIMITED_MAX_USES = 999_999
    }

    private var isEnabled = true
    private var midTradeRestock = true
    private var openGuiRestock = true
    private var includeWanderingTraders = true
    private var clearPriceInflation = false

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("villager-restock.enabled", true)
        midTradeRestock = cfg.getBoolean("villager-restock.mid-trade-restock", true)
        openGuiRestock = cfg.getBoolean("villager-restock.open-gui-restock", true)
        includeWanderingTraders = cfg.getBoolean("villager-restock.include-wandering-traders", true)
        clearPriceInflation = cfg.getBoolean("villager-restock.clear-price-inflation", false)
    }

    private fun shouldProcess(merchant: AbstractVillager): Boolean {
        return if (merchant is WanderingTrader) includeWanderingTraders else true
    }

    private fun restockRecipes(merchant: AbstractVillager) {
        val recipes = merchant.recipes
        var changed = false

        for (recipe in recipes) {
            if (recipe.uses > 0) {
                recipe.uses = 0
                changed = true
            }
            // Raising maxUses ensures bulk Shift-Click trading (especially on Wandering Traders) never locks out
            if (midTradeRestock && recipe.maxUses < UNLIMITED_MAX_USES) {
                recipe.maxUses = UNLIMITED_MAX_USES
                changed = true
            }
            if (clearPriceInflation && recipe.demand > 0) {
                recipe.demand = 0
                changed = true
            }
        }

        if (changed) {
            merchant.recipes = recipes
        }
    }

    // 1. Instant restock when right-clicking a Villager or Wandering Trader
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onVillagerInteract(event: PlayerInteractEntityEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (!isEnabled || !openGuiRestock) return

        val merchant = event.rightClicked as? AbstractVillager ?: return
        if (!shouldProcess(merchant)) return

        restockRecipes(merchant)
    }

    // 2. Catch any trade GUI opens (including Wandering Traders opened via off-hand or plugins)
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onMerchantInventoryOpen(event: InventoryOpenEvent) {
        if (!isEnabled || !openGuiRestock) return
        val merchantInv = event.inventory as? MerchantInventory ?: return
        val merchant = merchantInv.merchant as? AbstractVillager ?: return
        if (!shouldProcess(merchant)) return

        restockRecipes(merchant)
    }

    // 3. Prevent trade uses from ever incrementing during active trades (Villagers & Wandering Traders)
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onPlayerTrade(event: PlayerTradeEvent) {
        if (!isEnabled || !midTradeRestock) return

        val merchant = event.villager
        if (!shouldProcess(merchant)) return

        // Stops vanilla from incrementing uses after this event returns
        event.setIncreaseTradeUses(false)
        event.trade.uses = 0

        if (clearPriceInflation) {
            event.trade.demand = 0
        }
    }

    // 4. Newly unlocked trades start unlimited and at 0 uses
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onAcquireTrade(event: VillagerAcquireTradeEvent) {
        if (!isEnabled) return
        val merchant = event.entity
        if (!shouldProcess(merchant)) return

        val recipe = event.recipe
        recipe.uses = 0
        if (midTradeRestock) {
            recipe.maxUses = UNLIMITED_MAX_USES
        }
        event.recipe = recipe
    }
}