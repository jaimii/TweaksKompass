package project.kompass.tweakskompass.crafting

import org.bukkit.Bukkit
import org.bukkit.DyeColor
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.inventory.BlastingRecipe
import org.bukkit.inventory.FurnaceRecipe
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.RecipeChoice
import org.bukkit.inventory.ShapedRecipe
import org.bukkit.inventory.ShapelessRecipe
import project.kompass.tweakskompass.TweaksKompass

object RecipeManager {

    fun registerRecipes(plugin: TweaksKompass) {
        registerSmeltingRecipes(plugin)
        registerRedyeingRecipes(plugin)
        registerConversionRecipes(plugin)
    }

    private fun registerSmeltingRecipes(plugin: TweaksKompass) {
        val cfg = plugin.config

        if (cfg.getBoolean("crafting-tweaks.smeltable-raw-ore-blocks", true)) {
            val orePairs = listOf(
                Triple(Material.RAW_IRON_BLOCK, Material.IRON_BLOCK, "iron"),
                Triple(Material.RAW_COPPER_BLOCK, Material.COPPER_BLOCK, "copper"),
                Triple(Material.RAW_GOLD_BLOCK, Material.GOLD_BLOCK, "gold")
            )

            for ((raw, block, name) in orePairs) {
                val furnaceKey = NamespacedKey(plugin, "smelt_raw_${name}_block")
                if (Bukkit.getRecipe(furnaceKey) == null) {
                    Bukkit.addRecipe(FurnaceRecipe(furnaceKey, ItemStack(block), raw, 6.3f, 200))
                }

                val blastKey = NamespacedKey(plugin, "blast_raw_${name}_block")
                if (Bukkit.getRecipe(blastKey) == null) {
                    Bukkit.addRecipe(BlastingRecipe(blastKey, ItemStack(block), raw, 6.3f, 100))
                }
            }
        }

        if (cfg.getBoolean("crafting-tweaks.blast-sand-to-glass", true)) {
            val sandTypes = listOf(
                Pair(Material.SAND, "sand"),
                Pair(Material.RED_SAND, "red_sand")
            )
            for ((sand, name) in sandTypes) {
                val key = NamespacedKey(plugin, "blast_${name}_to_glass")
                if (Bukkit.getRecipe(key) == null) {
                    Bukkit.addRecipe(BlastingRecipe(key, ItemStack(Material.GLASS), sand, 0.1f, 100))
                }
            }
        }
    }

    private fun registerRedyeingRecipes(plugin: TweaksKompass) {
        if (!plugin.config.getBoolean("crafting-tweaks.redyeable-blocks", true)) return

        val allConcrete = Material.entries.filter { it.name.endsWith("_CONCRETE") && !it.name.contains("POWDER") }
        val allPowder = Material.entries.filter { it.name.endsWith("_CONCRETE_POWDER") }
        val allTerracotta = Material.entries.filter { it.name.endsWith("_TERRACOTTA") && it != Material.TERRACOTTA }

        val concreteChoice = RecipeChoice.exactChoice(allConcrete.map { ItemStack(it) })
        val powderChoice = RecipeChoice.exactChoice(allPowder.map { ItemStack(it) })
        val terracottaChoice = RecipeChoice.exactChoice(allTerracotta.map { ItemStack(it) })

        for (color in DyeColor.entries) {
            val dye = Material.getMaterial("${color.name}_DYE") ?: continue
            val colorLower = color.name.lowercase()

            Material.getMaterial("${color.name}_CONCRETE")?.let { targetConcrete ->
                val key = NamespacedKey(plugin, "redye_concrete_$colorLower")
                if (Bukkit.getRecipe(key) == null) {
                    val recipe = ShapedRecipe(key, ItemStack(targetConcrete, 8))
                    recipe.shape("###", "#D#", "###")
                    recipe.setIngredient('#', concreteChoice)
                    recipe.setIngredient('D', dye)
                    Bukkit.addRecipe(recipe)
                }
            }

            Material.getMaterial("${color.name}_CONCRETE_POWDER")?.let { targetPowder ->
                val key = NamespacedKey(plugin, "redye_powder_$colorLower")
                if (Bukkit.getRecipe(key) == null) {
                    val recipe = ShapedRecipe(key, ItemStack(targetPowder, 8))
                    recipe.shape("###", "#D#", "###")
                    recipe.setIngredient('#', powderChoice)
                    recipe.setIngredient('D', dye)
                    Bukkit.addRecipe(recipe)
                }
            }

            Material.getMaterial("${color.name}_TERRACOTTA")?.let { targetTerracotta ->
                val key = NamespacedKey(plugin, "redye_terracotta_$colorLower")
                if (Bukkit.getRecipe(key) == null) {
                    val recipe = ShapedRecipe(key, ItemStack(targetTerracotta, 8))
                    recipe.shape("###", "#D#", "###")
                    recipe.setIngredient('#', terracottaChoice)
                    recipe.setIngredient('D', dye)
                    Bukkit.addRecipe(recipe)
                }
            }
        }
    }

    private fun registerConversionRecipes(plugin: TweaksKompass) {
        if (!plugin.config.getBoolean("crafting-tweaks.cobble-to-gravel-to-sand", true)) return

        val gravelKey = NamespacedKey(plugin, "cobblestone_to_gravel")
        if (Bukkit.getRecipe(gravelKey) == null) {
            val recipe = ShapelessRecipe(gravelKey, ItemStack(Material.GRAVEL))
            recipe.addIngredient(Material.COBBLESTONE)
            Bukkit.addRecipe(recipe)
        }

        val sandKey = NamespacedKey(plugin, "gravel_to_sand")
        if (Bukkit.getRecipe(sandKey) == null) {
            val recipe = ShapelessRecipe(sandKey, ItemStack(Material.SAND))
            recipe.addIngredient(Material.GRAVEL)
            Bukkit.addRecipe(recipe)
        }
    }
}