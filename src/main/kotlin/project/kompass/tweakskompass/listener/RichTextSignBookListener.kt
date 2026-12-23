package project.kompass.tweakskompass.listener

import io.papermc.paper.dialog.Dialog
import io.papermc.paper.event.player.PlayerOpenSignEvent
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
import org.bukkit.NamespacedKey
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
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.persistence.PersistentDataType
import project.kompass.tweakskompass.TweaksKompass
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class RichTextSignBookListener(private val plugin: TweaksKompass) : Listener {

    private class SignEditSnapshot(
        val worldUid: UUID,
        val packedPos: Long,
        val side: Side,
        val originalComponents: Array<Component>,
        val originalPlainText: Array<String>,
        val createdAtMs: Long = System.currentTimeMillis()
    )

    private val miniMessage = MiniMessage.miniMessage()
    private val plain = PlainTextComponentSerializer.plainText()

    // Stores exact user-typed markup (e.g. <gradient:...> or &a) on the Sign tile entity for clean re-editing
    private val frontRawKeys = Array(4) { i -> NamespacedKey(plugin, "sign_raw_front_$i") }
    private val backRawKeys = Array(4) { i -> NamespacedKey(plugin, "sign_raw_back_$i") }

    // Memory fallback snapshot used only when replace-vanilla-editor is set to false
    private val activeSignSnapshots = ConcurrentHashMap<UUID, SignEditSnapshot>()

    private var isEnabled = true
    private var signsEnabled = true
    private var replaceVanillaEditor = true
    private var openDialogOnPlace = true
    private var maxLineLength = 512
    private var booksEnabled = true

    companion object {
        private val LEGACY_HEX_REGEX = Regex("&#([0-9a-fA-F]{6})")
        private const val SNAPSHOT_EXPIRY_MS = 300_000L

        private fun packCoords(x: Int, y: Int, z: Int): Long {
            return ((x.toLong() and 0x3FFFFFF) shl 38) or
                    ((z.toLong() and 0x3FFFFFF) shl 12) or
                    (y.toLong() and 0xFFF)
        }
    }

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("rich-text-formatting.enabled", true)
        signsEnabled = cfg.getBoolean("rich-text-formatting.signs.enabled", true)
        replaceVanillaEditor = cfg.getBoolean("rich-text-formatting.signs.replace-vanilla-editor", true)
        openDialogOnPlace = cfg.getBoolean("rich-text-formatting.signs.open-dialog-on-place", true)
        maxLineLength = cfg.getInt("rich-text-formatting.signs.max-line-length", 512).coerceIn(64, 1024)
        booksEnabled = cfg.getBoolean("rich-text-formatting.books.enabled", true)
    }

    // 1. Intercept Sign Editor Opens (Goes straight to Paper 26.3 Dialog GUI, or snapshots for vanilla fallback)
    // Runs at HIGHEST with ignoreCancelled = true so SilkTouchSignListener (LOW) suppresses PLACE on preserved signs first
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onSignOpen(event: PlayerOpenSignEvent) {
        if (!isEnabled || !signsEnabled) return

        val sign = event.sign
        if (sign.isWaxed) return

        val cause = event.cause
        val shouldOpenCustomDialog = when (cause) {
            PlayerOpenSignEvent.Cause.INTERACT -> replaceVanillaEditor
            PlayerOpenSignEvent.Cause.PLACE -> replaceVanillaEditor && openDialogOnPlace
            else -> false
        }

        // Mode A: Go straight to the native Paper 26.3 Dialog GUI (zero vanilla truncation, Cancel/ESC never breaks format)
        if (shouldOpenCustomDialog) {
            event.isCancelled = true
            val player = event.player
            val block = sign.block
            val targetSide = event.side

            Bukkit.getScheduler().runTask(plugin, Runnable {
                if (!player.isOnline) return@Runnable
                val liveSign = block.state as? Sign ?: return@Runnable
                if (liveSign.isWaxed) return@Runnable
                openSignDialog(player, block, liveSign, targetSide)
            })
            return
        }

        // Mode B (Fallback when replace-vanilla-editor = false): Snapshot formatted lines in memory
        if (cause == PlayerOpenSignEvent.Cause.INTERACT) {
            snapshotForVanillaEditor(event.player, sign, event.side)
        }
    }

    private fun snapshotForVanillaEditor(player: Player, sign: Sign, side: Side) {
        val lines = sign.getSide(side).lines()

        var hasAnyFormatting = false
        for (i in 0 until minOf(4, lines.size)) {
            val comp = lines[i]
            if (comp.hasStyling() || comp.children().isNotEmpty()) {
                hasAnyFormatting = true
                break
            }
        }
        if (!hasAnyFormatting) {
            activeSignSnapshots.remove(player.uniqueId)
            return
        }

        val components = Array(4) { i -> if (i < lines.size) lines[i] else Component.empty() }
        val plainTexts = Array(4) { i -> plain.serialize(components[i]) }

        val block = sign.block
        activeSignSnapshots[player.uniqueId] = SignEditSnapshot(
            worldUid = block.world.uid,
            packedPos = packCoords(block.x, block.y, block.z),
            side = side,
            originalComponents = components,
            originalPlainText = plainTexts
        )
    }

    // 2. Fallback Sneak + Right-Click Trigger (used when replace-vanilla-editor is false)
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onSignSneakEdit(event: PlayerInteractEvent) {
        if (!isEnabled || !signsEnabled || replaceVanillaEditor) return
        if (event.action != Action.RIGHT_CLICK_BLOCK || event.hand != EquipmentSlot.HAND) return

        val player = event.player
        if (!player.isSneaking) return

        val block = event.clickedBlock ?: return
        if (!Tag.ALL_SIGNS.isTagged(block.type)) return

        val heldType = player.inventory.itemInMainHand.type
        if (!heldType.isAir && heldType != Material.FEATHER) return

        val sign = block.state as? Sign ?: return
        if (sign.isWaxed) return

        event.isCancelled = true
        val targetSide = sign.getInteractableSideFor(player)
        openSignDialog(player, block, sign, targetSide)
    }

    // 3. Vanilla Sign GUI Save Handler (Restores untouched/truncated formatted lines & parses newly typed lines)
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onSignChange(event: SignChangeEvent) {
        if (!isEnabled || !signsEnabled) return

        val block = event.block
        val snapshot = activeSignSnapshots.remove(event.player.uniqueId)?.takeIf { snap ->
            snap.worldUid == block.world.uid &&
                    snap.packedPos == packCoords(block.x, block.y, block.z) &&
                    snap.side == event.side &&
                    System.currentTimeMillis() - snap.createdAtMs <= SNAPSHOT_EXPIRY_MS
        }

        val rawKeys = if (event.side == Side.FRONT) frontRawKeys else backRawKeys
        val signState = block.state as? Sign
        val pdc = signState?.persistentDataContainer
        var pdcChanged = false

        for (i in 0 until 4) {
            val lineComponent = event.line(i) ?: Component.empty()
            val raw = plain.serialize(lineComponent)

            if (snapshot != null) {
                val origPlain = snapshot.originalPlainText[i]
                // Matches exact untouched text OR vanilla 90-pixel truncation of an untouched long gradient line
                val untouched = (raw == origPlain) ||
                        (raw.isNotEmpty() && origPlain.length > raw.length && origPlain.startsWith(raw))
                if (untouched) {
                    event.line(i, snapshot.originalComponents[i])
                    continue
                }
            }

            if (raw.isEmpty()) {
                if (pdc != null && pdc.has(rawKeys[i], PersistentDataType.STRING)) {
                    pdc.remove(rawKeys[i])
                    pdcChanged = true
                }
                continue
            }

            event.line(i, parseRichText(raw))
            if (pdc != null) {
                pdc.set(rawKeys[i], PersistentDataType.STRING, raw)
                pdcChanged = true
            }
        }

        if (pdcChanged && signState != null) {
            Bukkit.getScheduler().runTask(plugin, Runnable {
                val liveSign = block.state as? Sign ?: return@Runnable
                val livePdc = liveSign.persistentDataContainer
                for (i in 0 until 4) {
                    val v = pdc?.get(rawKeys[i], PersistentDataType.STRING)
                    if (v != null) livePdc.set(rawKeys[i], PersistentDataType.STRING, v) else livePdc.remove(rawKeys[i])
                }
                liveSign.update(true, false)
            })
        }
    }

    private fun openSignDialog(player: Player, block: Block, sign: Sign, targetSide: Side) {
        val side = sign.getSide(targetSide)
        val pdc = sign.persistentDataContainer
        val rawKeys = if (targetSide == Side.FRONT) frontRawKeys else backRawKeys

        // Prefer saved raw user markup (preserves clean <gradient:...> tags), else serialize the Component
        val initialLines = Array(4) { i ->
            val savedRaw = pdc.get(rawKeys[i], PersistentDataType.STRING)
            val lineText = savedRaw ?: miniMessage.serialize(side.line(i))
            if (lineText.length > maxLineLength) lineText.substring(0, maxLineLength) else lineText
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
                                        val livePdc = liveSign.persistentDataContainer
                                        for (i in 0 until 4) {
                                            val rawLine = submitted[i]
                                            liveSide.line(i, parseRichText(rawLine))
                                            if (rawLine.isNotEmpty()) {
                                                livePdc.set(rawKeys[i], PersistentDataType.STRING, rawLine)
                                            } else {
                                                livePdc.remove(rawKeys[i])
                                            }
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

    // 4. Book & Quill Formatting (MiniMessage & Bukkit '&' Codes on Signing)
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onBookEdit(event: PlayerEditBookEvent) {
        if (!isEnabled || !booksEnabled) return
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

    @EventHandler
    fun onPlayerQuit(event: PlayerQuitEvent) {
        activeSignSnapshots.remove(event.player.uniqueId)
    }

    private fun parseRichText(input: String): Component {
        if (input.isEmpty()) return Component.empty()
        val normalized = convertLegacyAmpersandToMiniMessage(input)
        return miniMessage.deserialize(normalized)
    }

    private fun convertLegacyAmpersandToMiniMessage(input: String): String {
        if (!input.contains('&')) return input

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