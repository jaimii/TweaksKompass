package project.kompass.tweakskompass.util

import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.loot.LootContext
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom

object TridentUtil {

    val THROWN_HAND_KEY = NamespacedKey("better_tridents", "thrown_hand")
    val RANGE_KEY = NamespacedKey("better_tridents", "reach_distance")
    val BLOCK_RANGE_KEY = NamespacedKey("better_tridents", "block_reach")
    val SPEED_KEY = NamespacedKey("better_tridents", "attack_speed")
    val CHANNELING_LIGHTNING_KEY = NamespacedKey("better_tridents", "channeling_lightning")
    val LOOTING_KEY = NamespacedKey("better_tridents", "looting_level")

    internal val DAMAGE_TOOLS: EnumSet<Material> = EnumSet.noneOf(Material::class.java)
    internal val SPEARS: EnumSet<Material> = EnumSet.noneOf(Material::class.java)
    internal val BUNDLE_MATERIALS: EnumSet<Material> = EnumSet.noneOf(Material::class.java)

    private val DUMMY_LOOTING_ITEMS = ConcurrentHashMap<Int, ItemStack>()

    init {
        for (material in Material.entries) {
            val name = material.name
            if (name.startsWith("LEGACY_")) continue

            if (name.contains("SWORD") || name.contains("AXE") || name.contains("SPEAR") || name.contains("TRIDENT") || name.contains("MACE")) {
                DAMAGE_TOOLS.add(material)
            }
            if (name.contains("SPEAR")) {
                SPEARS.add(material)
            }
            if (name == "BUNDLE" || name.endsWith("_BUNDLE")) {
                BUNDLE_MATERIALS.add(material)
            }
        }
    }

    fun isVictimWet(victim: LivingEntity): Boolean {
        return victim.isInWater || victim.isInRain
    }

    fun isPlayerWet(player: Player): Boolean {
        return player.isInWater || player.isInRain
    }

    /**
     * Applies true Paper 26.3 Looting for projectile kills (Bows, Crossbows, Tridents).
     * Skips work when the player's main hand already met or exceeded the projectile's Looting level
     * (vanilla already rolled exact Looting), and preserves dropped mob equipment when re-rolling.
     */
    fun applyProjectileLooting(
        event: EntityDeathEvent,
        mob: Mob,
        shooter: Player,
        lootingLevel: Int
    ) {
        if (lootingLevel <= 0) return

        val inv = shooter.inventory
        val mainHandLooting = inv.itemInMainHand.getEnchantmentLevel(Enchantment.LOOTING)
        if (mainHandLooting >= lootingLevel) return

        val lootTable = mob.lootTable ?: return

        // Preserve any dropped mob equipment (armor/weapons) before re-rolling the mob's loot table
        val preservedEquipment = extractEquipmentDrops(mob, event.drops)

        val heldSlot = inv.heldItemSlot
        val originalMainHand = inv.getItem(heldSlot)
        val rerolledDrops: Collection<ItemStack>

        try {
            inv.setItem(heldSlot, getDummyLootingItem(lootingLevel))
            val context = LootContext.Builder(mob.location)
                .lootedEntity(mob)
                .killer(shooter)
                .build()
            rerolledDrops = lootTable.populateLoot(ThreadLocalRandom.current(), context)
        } finally {
            inv.setItem(heldSlot, originalMainHand)
        }

        event.drops.clear()
        event.drops.addAll(rerolledDrops)
        if (preservedEquipment.isNotEmpty()) {
            event.drops.addAll(preservedEquipment)
        }
    }

    private fun getDummyLootingItem(level: Int): ItemStack {
        return DUMMY_LOOTING_ITEMS.computeIfAbsent(level) { lvl ->
            ItemStack(Material.STICK).apply {
                addUnsafeEnchantment(Enchantment.LOOTING, lvl)
            }
        }
    }

    private fun extractEquipmentDrops(mob: Mob, drops: List<ItemStack>): List<ItemStack> {
        if (drops.isEmpty()) return emptyList()
        val equipment = mob.equipment ?: return emptyList()

        val equippedPool = ArrayList<ItemStack>(6)
        for (piece in equipment.armorContents) {
            if (piece != null && !piece.type.isAir) {
                equippedPool.add(piece)
            }
        }
        val main = equipment.itemInMainHand
        if (!main.type.isAir) equippedPool.add(main)
        val off = equipment.itemInOffHand
        if (!off.type.isAir) equippedPool.add(off)

        if (equippedPool.isEmpty()) return emptyList()

        val preserved = ArrayList<ItemStack>(2)
        for (drop in drops) {
            val matchIdx = equippedPool.indexOfFirst { eq ->
                eq.type == drop.type && eq.enchantments == drop.enchantments
            }
            if (matchIdx >= 0) {
                preserved.add(drop)
                equippedPool.removeAt(matchIdx)
            }
        }
        return preserved
    }
}