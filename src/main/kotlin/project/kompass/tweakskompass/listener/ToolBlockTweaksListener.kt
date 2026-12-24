package project.kompass.tweakskompass.listener

import org.bukkit.Material
import org.bukkit.enchantments.Enchantment
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockDamageEvent
import org.bukkit.inventory.ItemStack
import project.kompass.tweakskompass.TweaksKompass
import java.util.EnumSet

class ToolBlockTweaksListener(private val plugin: TweaksKompass) : Listener {

    companion object {
        private val PICKAXES: Set<Material> = EnumSet.noneOf(Material::class.java).apply {
            for (mat in Material.entries) {
                if (!mat.name.startsWith("LEGACY_") && mat.name.endsWith("_PICKAXE")) add(mat)
            }
        }

        private val HOES: Set<Material> = EnumSet.noneOf(Material::class.java).apply {
            for (mat in Material.entries) {
                if (!mat.name.startsWith("LEGACY_") && mat.name.endsWith("_HOE")) add(mat)
            }
        }

        private val AXES: Set<Material> = EnumSet.noneOf(Material::class.java).apply {
            for (mat in Material.entries) {
                if (!mat.name.startsWith("LEGACY_") && mat.name.endsWith("_AXE")) add(mat)
            }
        }

        private val GLASS_BLOCKS: Set<Material> = EnumSet.noneOf(Material::class.java).apply {
            for (mat in Material.entries) {
                val name = mat.name
                if (name.startsWith("LEGACY_")) continue
                if (mat == Material.GLASS || mat == Material.TINTED_GLASS || mat == Material.GLASS_PANE ||
                    name.endsWith("_GLASS") || name.endsWith("_GLASS_PANE")
                ) {
                    add(mat)
                }
            }
        }

        private val LIGHT_SOURCES: Set<Material> = EnumSet.of(
            Material.GLOWSTONE, Material.SEA_LANTERN, Material.REDSTONE_LAMP,
            Material.SHROOMLIGHT, Material.OCHRE_FROGLIGHT, Material.VERDANT_FROGLIGHT,
            Material.PEARLESCENT_FROGLIGHT, Material.LANTERN, Material.SOUL_LANTERN,
            Material.CAMPFIRE, Material.SOUL_CAMPFIRE
        )

        private val FROGLIGHTS: Set<Material> = EnumSet.of(
            Material.OCHRE_FROGLIGHT, Material.VERDANT_FROGLIGHT, Material.PEARLESCENT_FROGLIGHT
        )

        private val SKULLS: Set<Material> = EnumSet.of(
            Material.SKELETON_SKULL, Material.SKELETON_WALL_SKULL,
            Material.WITHER_SKELETON_SKULL, Material.WITHER_SKELETON_WALL_SKULL,
            Material.ZOMBIE_HEAD, Material.ZOMBIE_WALL_HEAD,
            Material.PLAYER_HEAD, Material.PLAYER_WALL_HEAD,
            Material.CREEPER_HEAD, Material.CREEPER_WALL_HEAD,
            Material.PIGLIN_HEAD, Material.PIGLIN_WALL_HEAD,
            Material.DRAGON_HEAD, Material.DRAGON_WALL_HEAD
        )
    }

    private var isEnabled = true
    private var buddingAmethystSilkTouch = true
    private var reinforcedDeepslateSilkTouch = true
    private var pickaxeEffectiveGlass = true
    private var pickaxeEffectiveLightSources = true
    private var hoeEffectiveCacti = true
    private var hoeEffectiveFroglights = true
    private var axeEffectiveSkulls = true

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("tool-block-tweaks.enabled", true)
        buddingAmethystSilkTouch = cfg.getBoolean("tool-block-tweaks.budding-amethyst-silk-touch", true)
        reinforcedDeepslateSilkTouch = cfg.getBoolean("tool-block-tweaks.reinforced-deepslate-silk-touch", true)
        pickaxeEffectiveGlass = cfg.getBoolean("tool-block-tweaks.pickaxe-effective-glass", true)
        pickaxeEffectiveLightSources = cfg.getBoolean("tool-block-tweaks.pickaxe-effective-light-sources", true)
        hoeEffectiveCacti = cfg.getBoolean("tool-block-tweaks.hoe-effective-cacti", true)
        hoeEffectiveFroglights = cfg.getBoolean("tool-block-tweaks.hoe-effective-froglights", true)
        axeEffectiveSkulls = cfg.getBoolean("tool-block-tweaks.axe-effective-skulls", true)
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    fun onBlockDamage(event: BlockDamageEvent) {
        if (!isEnabled) return

        val type = event.block.type
        val toolType = event.itemInHand.type

        if (PICKAXES.contains(toolType)) {
            val effective = (pickaxeEffectiveGlass && GLASS_BLOCKS.contains(type)) ||
                    (pickaxeEffectiveLightSources && LIGHT_SOURCES.contains(type)) ||
                    (hoeEffectiveCacti && type == Material.CACTUS)
            if (effective) {
                event.setInstaBreak(true)
            }
            return
        }

        if (HOES.contains(toolType)) {
            val effective = (hoeEffectiveCacti && type == Material.CACTUS) ||
                    (hoeEffectiveFroglights && FROGLIGHTS.contains(type))
            if (effective) {
                event.setInstaBreak(true)
            }
            return
        }

        if (axeEffectiveSkulls && AXES.contains(toolType) && SKULLS.contains(type)) {
            event.setInstaBreak(true)
        }
    }

    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    fun onSilkTouchMine(event: BlockBreakEvent) {
        if (!isEnabled) return

        val block = event.block
        val type = block.type
        if (type != Material.BUDDING_AMETHYST && type != Material.REINFORCED_DEEPSLATE) return

        val tool = event.player.inventory.itemInMainHand
        if (!tool.containsEnchantment(Enchantment.SILK_TOUCH)) return

        if (type == Material.BUDDING_AMETHYST && buddingAmethystSilkTouch && PICKAXES.contains(tool.type)) {
            event.isDropItems = false
            block.world.dropItemNaturally(block.location, ItemStack(Material.BUDDING_AMETHYST))
            return
        }

        if (type == Material.REINFORCED_DEEPSLATE && reinforcedDeepslateSilkTouch && tool.type == Material.NETHERITE_PICKAXE) {
            event.isDropItems = false
            block.world.dropItemNaturally(block.location, ItemStack(Material.REINFORCED_DEEPSLATE))
        }
    }
}