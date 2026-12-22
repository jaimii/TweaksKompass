package project.kompass.tweakskompass.listener

import io.papermc.paper.event.player.PlayerOpenSignEvent
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.DyeColor
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.Tag
import org.bukkit.block.Sign
import org.bukkit.block.sign.Side
import org.bukkit.block.sign.SignSide
import org.bukkit.enchantments.Enchantment
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.persistence.PersistentDataType
import project.kompass.tweakskompass.TweaksKompass
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class SilkTouchSignListener(private val plugin: TweaksKompass) : Listener {

    private val gson = GsonComponentSerializer.gson()
    private val plain = PlainTextComponentSerializer.plainText()

    private val hasDataKey = NamespacedKey(plugin, "sign_preserved")
    private val waxedKey = NamespacedKey(plugin, "sign_waxed")
    private val frontColorKey = NamespacedKey(plugin, "sign_front_color")
    private val backColorKey = NamespacedKey(plugin, "sign_back_color")
    private val frontGlowKey = NamespacedKey(plugin, "sign_front_glow")
    private val backGlowKey = NamespacedKey(plugin, "sign_back_glow")
    private val frontLineKeys = Array(4) { i -> NamespacedKey(plugin, "sign_front_$i") }
    private val backLineKeys = Array(4) { i -> NamespacedKey(plugin, "sign_back_$i") }

    // Tracks players who just placed a preserved sign so the blank edit screen does not pop up
    private val recentlyPlacedSign = ConcurrentHashMap<UUID, Int>()

    private var isEnabled = true

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("tool-block-tweaks.enabled", true) &&
                cfg.getBoolean("tool-block-tweaks.silk-touch-signs", true)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onSignBreak(event: BlockBreakEvent) {
        if (!isEnabled) return
        val block = event.block
        if (!Tag.ALL_SIGNS.isTagged(block.type)) return

        val player = event.player
        if (player.gameMode == GameMode.CREATIVE) return

        val tool = player.inventory.itemInMainHand
        if (!tool.containsEnchantment(Enchantment.SILK_TOUCH)) return

        val sign = block.state as? Sign ?: return
        val front = sign.getSide(Side.FRONT)
        val back = sign.getSide(Side.BACK)

        // Blank signs drop normally so they remain stackable
        if (!hasText(front) && !hasText(back)) return

        // Convert wall sign / wall hanging sign block material to its droppable item material
        val itemMaterialName = block.type.name.replace("_WALL_", "_")
        val itemMaterial = Material.getMaterial(itemMaterialName) ?: return
        if (!itemMaterial.isItem) return

        val dropItem = ItemStack(itemMaterial, 1)
        val meta = dropItem.itemMeta ?: return
        val pdc = meta.persistentDataContainer

        pdc.set(hasDataKey, PersistentDataType.BYTE, 1.toByte())
        pdc.set(waxedKey, PersistentDataType.BYTE, if (sign.isWaxed) 1.toByte() else 0.toByte())

        saveSide(pdc, front, frontLineKeys, frontColorKey, frontGlowKey)
        saveSide(pdc, back, backLineKeys, backColorKey, backGlowKey)

        // Lore preview of the sign's front text
        val lore = mutableListOf<Component>()
        lore.add(Component.text("Preserved Sign Text:", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false))
        for (line in front.lines()) {
            val raw = plain.serialize(line)
            if (raw.isNotBlank()) {
                lore.add(
                    Component.text("  ", NamedTextColor.DARK_GRAY)
                        .append(line.colorIfAbsent(NamedTextColor.WHITE))
                        .decoration(TextDecoration.ITALIC, false)
                )
            }
        }
        if (sign.isWaxed) {
            lore.add(Component.text("✦ Waxed", NamedTextColor.GOLD).decoration(TextDecoration.ITALIC, false))
        }
        meta.lore(lore)
        dropItem.itemMeta = meta

        event.isDropItems = false
        block.world.dropItemNaturally(block.location.add(0.5, 0.5, 0.5), dropItem)
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onSignPlace(event: BlockPlaceEvent) {
        if (!isEnabled) return
        val block = event.blockPlaced
        if (!Tag.ALL_SIGNS.isTagged(block.type)) return

        val item = event.itemInHand
        if (!item.hasItemMeta()) return
        val pdc = item.itemMeta.persistentDataContainer
        if (!pdc.has(hasDataKey, PersistentDataType.BYTE)) return

        val sign = block.state as? Sign ?: return
        restoreSide(pdc, sign.getSide(Side.FRONT), frontLineKeys, frontColorKey, frontGlowKey)
        restoreSide(pdc, sign.getSide(Side.BACK), backLineKeys, backColorKey, backGlowKey)
        sign.isWaxed = pdc.getOrDefault(waxedKey, PersistentDataType.BYTE, 0.toByte()) == 1.toByte()
        sign.update(true, false)

        recentlyPlacedSign[event.player.uniqueId] = Bukkit.getCurrentTick()
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onSignOpen(event: PlayerOpenSignEvent) {
        if (recentlyPlacedSign.isEmpty() || event.cause != PlayerOpenSignEvent.Cause.PLACE) return
        val lastPlacedTick = recentlyPlacedSign[event.player.uniqueId] ?: return
        if (Bukkit.getCurrentTick() - lastPlacedTick <= 2) {
            event.isCancelled = true
            recentlyPlacedSign.remove(event.player.uniqueId)
        }
    }

    @EventHandler
    fun onPlayerQuit(event: PlayerQuitEvent) {
        recentlyPlacedSign.remove(event.player.uniqueId)
    }

    private fun hasText(side: SignSide): Boolean {
        for (line in side.lines()) {
            if (plain.serialize(line).isNotBlank()) return true
        }
        return false
    }

    private fun saveSide(
        pdc: PersistentDataContainer,
        side: SignSide,
        lineKeys: Array<NamespacedKey>,
        colorKey: NamespacedKey,
        glowKey: NamespacedKey
    ) {
        val lines = side.lines()
        for (i in 0 until minOf(4, lines.size)) {
            pdc.set(lineKeys[i], PersistentDataType.STRING, gson.serialize(lines[i]))
        }
        side.color?.let { pdc.set(colorKey, PersistentDataType.STRING, it.name) }
        pdc.set(glowKey, PersistentDataType.BYTE, if (side.isGlowingText) 1.toByte() else 0.toByte())
    }

    private fun restoreSide(
        pdc: PersistentDataContainer,
        side: SignSide,
        lineKeys: Array<NamespacedKey>,
        colorKey: NamespacedKey,
        glowKey: NamespacedKey
    ) {
        for (i in 0 until 4) {
            val json = pdc.get(lineKeys[i], PersistentDataType.STRING) ?: continue
            side.line(i, gson.deserialize(json))
        }
        val colorName = pdc.get(colorKey, PersistentDataType.STRING)
        if (colorName != null) {
            runCatching { DyeColor.valueOf(colorName) }.getOrNull()?.let { side.color = it }
        }
        side.isGlowingText = pdc.getOrDefault(glowKey, PersistentDataType.BYTE, 0.toByte()) == 1.toByte()
    }
}