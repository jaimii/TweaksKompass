package project.kompass.tweakskompass.listener

import io.papermc.paper.dialog.Dialog
import io.papermc.paper.registry.data.dialog.ActionButton
import io.papermc.paper.registry.data.dialog.DialogBase
import io.papermc.paper.registry.data.dialog.action.DialogAction
import io.papermc.paper.registry.data.dialog.input.DialogInput
import io.papermc.paper.registry.data.dialog.type.DialogType
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickCallback
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.Sound
import org.bukkit.Tag
import org.bukkit.block.Block
import org.bukkit.block.Sign
import org.bukkit.block.sign.Side
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.SignChangeEvent
import org.bukkit.event.player.PlayerEditBookEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot
import project.kompass.tweakskompass.TweaksKompass

class RichTextSignBookListener(private val plugin: TweaksKompass) : Listener {

    private val miniMessage = MiniMessage.miniMessage()
    private val plain = PlainTextComponentSerializer.plainText()

    private var isEnabled = true
    private var signsEnabled = true
    private var extendedDialogEnabled = true
    private var maxLineLength = 256
    private var booksEnabled = true

    companion object {
        private val LEGACY_HEX_REGEX = Regex("&#([0-9a-fA-F]{6})")
    }

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("rich-text-formatting.enabled", true)
        signsEnabled = cfg.getBoolean("rich-text-formatting.signs.enabled", true)
        extendedDialogEnabled = cfg.getBoolean("rich-text-formatting.signs.extended-dialog-editor", true)
        maxLineLength = cfg.getInt("rich-text-formatting.signs.max-line-length", 256).coerceIn(32, 1024)
        booksEnabled = cfg.getBoolean("rich-text-formatting.books.enabled", true)
    }

    // 1. Direct Vanilla Sign GUI Formatting (Short MiniMessage tags & Bukkit '&' codes)
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onSignChange(event: SignChangeEvent) {
        if (!isEnabled || !signsEnabled) return

        for (i in 0 until 4) {
            val lineComponent = event.line(i) ?: continue
            val raw = plain.serialize(lineComponent)
            if (raw.isEmpty()) continue

            event.line(i, parseRichText(raw))
        }
    }

    // 2. Paper 26.3 Native Dialog Sign Editor (Sneak + Right-Click with Empty Hand or Feather)
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onSignSneakEdit(event: PlayerInteractEvent) {
        if (!isEnabled || !signsEnabled || !extendedDialogEnabled) return
        if (event.action != Action.RIGHT_CLICK_BLOCK || event.hand != EquipmentSlot.HAND) return

        val player = event.player
        if (!player.isSneaking) return

        val block = event.clickedBlock ?: return
        if (!Tag.ALL_SIGNS.isTagged(block.type)) return

        // Only open when empty-handed or holding a Feather (avoids interfering with placing blocks, dye, or wax)
        val heldType = player.inventory.itemInMainHand.type
        if (!heldType.isAir && heldType != Material.FEATHER) return

        val sign = block.state as? Sign ?: return
        if (sign.isWaxed) return

        event.isCancelled = true
        val targetSide = sign.getInteractableSideFor(player)
        openSignDialog(player, block, sign, targetSide)
    }

    private fun openSignDialog(player: Player, block: Block, sign: Sign, targetSide: Side) {
        val side = sign.getSide(targetSide)
        val initialLines = Array(4) { i ->
            miniMessage.serialize(side.line(i))
        }

        val sideTitle = if (targetSide == Side.FRONT) "Front" else "Back"

        val dialog = Dialog.create { builder ->
            builder.empty()
                .base(
                    DialogBase.builder(Component.text("Sign Editor ($sideTitle)", NamedTextColor.GOLD))
                        .inputs(
                            listOf(
                                DialogInput.text("line0", Component.text("Line 1 (MiniMessage & '&' supported)"))
                                    .width(300)
                                    .initial(initialLines[0])
                                    .maxLength(maxLineLength)
                                    .build(),
                                DialogInput.text("line1", Component.text("Line 2"))
                                    .width(300)
                                    .initial(initialLines[1])
                                    .maxLength(maxLineLength)
                                    .build(),
                                DialogInput.text("line2", Component.text("Line 3"))
                                    .width(300)
                                    .initial(initialLines[2])
                                    .maxLength(maxLineLength)
                                    .build(),
                                DialogInput.text("line3", Component.text("Line 4"))
                                    .width(300)
                                    .initial(initialLines[3])
                                    .maxLength(maxLineLength)
                                    .build()
                            )
                        )
                        .build()
                )
                .type(
                    DialogType.confirmation(
                        ActionButton.create(
                            Component.text("Save", NamedTextColor.GREEN),
                            Component.text("Apply formatted text to sign"),
                            100,
                            DialogAction.customClick(
                                { view, _ ->
                                    val submitted = arrayOf(
                                        view.getText("line0") ?: "",
                                        view.getText("line1") ?: "",
                                        view.getText("line2") ?: "",
                                        view.getText("line3") ?: ""
                                    )

                                    Bukkit.getScheduler().runTask(plugin, Runnable {
                                        if (!player.isOnline) return@Runnable
                                        if (player.world != block.world) return@Runnable

                                        val dx = player.x - (block.x + 0.5)
                                        val dy = player.y - (block.y + 0.5)
                                        val dz = player.z - (block.z + 0.5)
                                        if (dx * dx + dy * dy + dz * dz > 100.0) return@Runnable

                                        val liveSign = block.state as? Sign ?: return@Runnable
                                        if (liveSign.isWaxed) return@Runnable

                                        val liveSide = liveSign.getSide(targetSide)
                                        for (i in 0 until 4) {
                                            liveSide.line(i, parseRichText(submitted[i]))
                                        }
                                        liveSign.update(true, false)
                                        player.playSound(block.location, Sound.UI_CARTOGRAPHY_TABLE_TAKE_RESULT, 0.8f, 1.1f)
                                    })
                                },
                                ClickCallback.Options.builder()
                                    .uses(1)
                                    .lifetime(ClickCallback.DEFAULT_LIFETIME)
                                    .build()
                            )
                        ),
                        ActionButton.create(
                            Component.text("Cancel", NamedTextColor.RED),
                            Component.text("Close without saving"),
                            100,
                            null
                        )
                    )
                )
        }

        player.showDialog(dialog)
    }

    // 3. Book & Quill Formatting (MiniMessage & Bukkit '&' Codes on Signing)
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBookEdit(event: PlayerEditBookEvent) {
        if (!isEnabled || !booksEnabled) return

        // Only signed (written) books support rich Adventure Components on pages in Minecraft 26.3
        if (!event.isSigning) return

        val meta = event.newBookMeta

        val rawPages = meta.pages()
        val formattedPages = ArrayList<Component>(rawPages.size)
        for (page in rawPages) {
            val rawText = plain.serialize(page)
            formattedPages.add(parseRichText(rawText))
        }
        meta.pages(formattedPages)

        val rawTitle = meta.title()?.let { plain.serialize(it) }
        if (!rawTitle.isNullOrEmpty()) {
            meta.title(parseRichText(rawTitle))
        }

        event.newBookMeta = meta
    }

    // Converts Bukkit '&' / '&#RRGGBB' codes into MiniMessage tags before parsing with MiniMessage
    private fun parseRichText(input: String): Component {
        if (input.isEmpty()) return Component.empty()
        val normalized = convertLegacyAmpersandToMiniMessage(input)
        return miniMessage.deserialize(normalized)
    }

    private fun convertLegacyAmpersandToMiniMessage(input: String): String {
        if (!input.contains('&')) return input

        // Skip regex execution completely when no &#RRGGBB hex codes are present
        val withHex = if (input.contains("&#")) {
            LEGACY_HEX_REGEX.replace(input) { "<#${it.groupValues[1]}>" }
        } else {
            input
        }

        val sb = StringBuilder(withHex.length + 16)
        var i = 0
        while (i < withHex.length) {
            val c = withHex[i]
            if (c == '&' && i + 1 < withHex.length) {
                val tag = legacyCharToTag(withHex[i + 1].lowercaseChar())
                if (tag != null) {
                    sb.append(tag)
                    i += 2
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    private fun legacyCharToTag(code: Char): String? = when (code) {
        '0' -> "<black>"
        '1' -> "<dark_blue>"
        '2' -> "<dark_green>"
        '3' -> "<dark_aqua>"
        '4' -> "<dark_red>"
        '5' -> "<dark_purple>"
        '6' -> "<gold>"
        '7' -> "<gray>"
        '8' -> "<dark_gray>"
        '9' -> "<blue>"
        'a' -> "<green>"
        'b' -> "<aqua>"
        'c' -> "<red>"
        'd' -> "<light_purple>"
        'e' -> "<yellow>"
        'f' -> "<white>"
        'k' -> "<obfuscated>"
        'l' -> "<bold>"
        'm' -> "<strikethrough>"
        'n' -> "<underlined>"
        'o' -> "<italic>"
        'r' -> "<reset>"
        else -> null
    }
}