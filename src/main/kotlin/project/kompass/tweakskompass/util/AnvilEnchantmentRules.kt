package project.kompass.tweakskompass.util

import org.bukkit.Material
import org.bukkit.enchantments.Enchantment
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.EnchantmentStorageMeta
import java.util.EnumSet

object AnvilEnchantmentRules {

    private val MELEE_WEAPON_ENCHANTS: Set<Enchantment> = setOf(
        // Sword
        Enchantment.SHARPNESS,
        Enchantment.SMITE,
        Enchantment.BANE_OF_ARTHROPODS,
        Enchantment.KNOCKBACK,
        Enchantment.FIRE_ASPECT,
        Enchantment.LOOTING,
        Enchantment.SWEEPING_EDGE,
        // Mace
        Enchantment.DENSITY,
        Enchantment.BREACH,
        Enchantment.WIND_BURST,
        // Trident
        Enchantment.IMPALING,
        Enchantment.CHANNELING,
        Enchantment.LOYALTY,
        Enchantment.RIPTIDE,
        // Spear
        Enchantment.LUNGE
    )

    private val RANGED_WEAPON_ENCHANTS: Set<Enchantment> = setOf(
        // Bow
        Enchantment.POWER,
        Enchantment.PUNCH,
        Enchantment.FLAME,
        Enchantment.INFINITY,
        // Crossbow
        Enchantment.MULTISHOT,
        Enchantment.PIERCING,
        Enchantment.QUICK_CHARGE
    )

    private val UNIVERSAL_ENCHANTS: Set<Enchantment> = setOf(
        Enchantment.UNBREAKING,
        Enchantment.MENDING,
        Enchantment.VANISHING_CURSE
    )

    internal val PROTECTION_ENCHANTS: Set<Enchantment> = setOf(
        Enchantment.PROTECTION,
        Enchantment.FIRE_PROTECTION,
        Enchantment.BLAST_PROTECTION,
        Enchantment.PROJECTILE_PROTECTION
    )

    private val PET_ARMOR_MATERIALS: Set<Material> = EnumSet.noneOf(Material::class.java).apply {
        for (material in Material.entries) {
            val name = material.name
            if (name.startsWith("LEGACY_")) continue
            if (name == "WOLF_ARMOR" || name.endsWith("_HORSE_ARMOR") || name.endsWith("_NAUTILUS_ARMOR")) {
                add(material)
            }
        }
    }

    fun isPetArmor(item: ItemStack?): Boolean {
        return item != null && PET_ARMOR_MATERIALS.contains(item.type)
    }

    fun canApplyEnchantment(
        target: ItemStack,
        enchant: Enchantment,
        allowBowLooting: Boolean = true,
        allowCrossbowLooting: Boolean = true
    ): Boolean {
        val type = target.type
        if (type.isAir) return false
        if (type == Material.ENCHANTED_BOOK) return true

        // Pet armor is owned exclusively by PetTweaksListener
        if (PET_ARMOR_MATERIALS.contains(type)) return false

        // Shears Looting is owned exclusively by LootingShearsListener
        if (type == Material.SHEARS) return enchant.canEnchantItem(target)

        // Melee weapons (Swords, Axes, Tridents, Maces, Spears):
        // Cross-compatible across all melee weapon enchantments, plus native tool enchants on Axes
        // and universal enchants. Armor and Bow/Crossbow enchantments are rejected.
        if (target.isDamageDealingTool()) {
            return enchant in MELEE_WEAPON_ENCHANTS ||
                    enchant in UNIVERSAL_ENCHANTS ||
                    enchant.canEnchantItem(target)
        }

        // Bows & Crossbows:
        // Ranged weapon enchantments + optional Looting + universal enchants.
        // Armor and Melee-only enchantments are rejected.
        if (type == Material.BOW) {
            return enchant in RANGED_WEAPON_ENCHANTS ||
                    enchant in UNIVERSAL_ENCHANTS ||
                    (allowBowLooting && enchant == Enchantment.LOOTING)
        }
        if (type == Material.CROSSBOW) {
            return enchant in RANGED_WEAPON_ENCHANTS ||
                    enchant in UNIVERSAL_ENCHANTS ||
                    (allowCrossbowLooting && enchant == Enchantment.LOOTING)
        }

        // Armor & other gear (Tools, Shield, Elytra, Fishing Rod, Brush, etc.):
        // Respects vanilla slot/item legality while permitting conflicting combos (e.g. cross-protection)
        return enchant.canEnchantItem(target)
    }

    fun extractIncomingEnchants(item: ItemStack): Map<Enchantment, Int> {
        return if (item.type == Material.ENCHANTED_BOOK) {
            (item.itemMeta as? EnchantmentStorageMeta)?.storedEnchants ?: emptyMap()
        } else {
            item.enchantments
        }
    }

    fun getEnchantLevel(item: ItemStack, enchant: Enchantment): Int {
        return if (item.type == Material.ENCHANTED_BOOK) {
            (item.itemMeta as? EnchantmentStorageMeta)?.getStoredEnchantLevel(enchant) ?: 0
        } else {
            item.getEnchantmentLevel(enchant)
        }
    }

    fun addEnchant(item: ItemStack, enchant: Enchantment, level: Int) {
        if (item.type == Material.ENCHANTED_BOOK) {
            val meta = item.itemMeta as? EnchantmentStorageMeta ?: return
            meta.addStoredEnchant(enchant, level, true)
            item.itemMeta = meta
        } else {
            item.addUnsafeEnchantment(enchant, level)
        }
    }
}