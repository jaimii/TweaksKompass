package project.kompass.tweakskompass

import com.github.retrooper.packetevents.PacketEvents
import io.github.retrooper.packetevents.factory.spigot.SpigotPacketEventsBuilder
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.util.Vector
import project.kompass.tweakskompass.anvil.AnvilNoTooExpensiveListener
import project.kompass.tweakskompass.anvil.AnvilPacketListener
import project.kompass.tweakskompass.arrow.*
import project.kompass.tweakskompass.crafting.RecipeManager
import project.kompass.tweakskompass.dragon.SurfaceSpawnListener
import project.kompass.tweakskompass.dragon.SurfaceSpawnManager
import project.kompass.tweakskompass.entity.*
import project.kompass.tweakskompass.food.CustomFoodListener
import project.kompass.tweakskompass.food.CustomFoodManager
import project.kompass.tweakskompass.invisibility.InvisibilityListener
import project.kompass.tweakskompass.invisibility.InvisibilityManager
import project.kompass.tweakskompass.invisibility.InvisibilityPacketListener
import project.kompass.tweakskompass.leash.*
import project.kompass.tweakskompass.listener.*
import project.kompass.tweakskompass.util.FrostWalkerUtil
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class TweaksKompass : JavaPlugin() {

    // Reloadable Listeners & Handlers
    private var customFoodListener: CustomFoodListener? = null
    private var speedLimiter: ElytraSpeedLimiterListener? = null
    private var speedometer: ElytraSpeedometerListener? = null
    private var boostJumpHandler: ElytraBoostJumpListener? = null
    private var bombingHandler: ElytraBombingListener? = null
    private var bowLootingListener: BowLootingListener? = null
    private var anvilNoTooExpensiveListener: AnvilNoTooExpensiveListener? = null
    private var tridentAttributeListener: TridentAttributeListener? = null
    private var tridentChannelingListener: TridentChannelingListener? = null
    private var tridentHandlingListener: TridentHandlingListener? = null
    private var rangedLootingListener: RangedLootingListener? = null
    private var tridentAnvilListener: TridentAnvilListener? = null
    private var armorDurabilityListener: ArmorDurabilityListener? = null
    private var bundleCapacityListener: BundleCapacityListener? = null
    private var alwaysEatListener: AlwaysEatListener? = null
    private var ladderListener: LadderListener? = null
    private var boatListener: BoatListener? = null
    private var frostWalkerListener: FrostWalkerListener? = null
    private var fallingSnowListener: FallingSnowListener? = null
    private var villagerRestockListener: VillagerRestockListener? = null
    private var entityTweaksListener: EntityTweaksListener? = null
    private var trimListener: ArmorTrimListener? = null
    private var sieveListener: ChainmailSieveListener? = null
    private var petTweaksListener: PetTweaksListener? = null
    private var copperArmorListener: CopperArmorListener? = null
    private var leafDecayListener: FastLeafDecayListener? = null
    private var voidTeleportListener: VoidTeleportListener? = null
    private var paintingTweaksListener: PaintingTweaksListener? = null
    private var lootingShearsListener: LootingShearsListener? = null
    private var toolBlockTweaksListener: ToolBlockTweaksListener? = null
    private var silkTouchSignListener: SilkTouchSignListener? = null
    private var surfaceSpawnListener: SurfaceSpawnListener? = null
    private var minecartSpeedListener: MinecartSpeedListener? = null
    private var upwardKnockbackListener: UpwardKnockbackListener? = null
    private var threatTableListener: ThreatTableListener? = null
    private var shulkerRespawnListener: ShulkerRespawnListener? = null
    private var endPhantomManager: EndPhantomManager? = null
    private var richTextSignBookListener: RichTextSignBookListener? = null

    // Managers
    lateinit var surfaceSpawnManager: SurfaceSpawnManager
        private set
    lateinit var invisibilityManager: InvisibilityManager
        private set
    lateinit var customFoodManager: CustomFoodManager
        private set
    lateinit var arrowTrackingManager: ArrowTrackingManager
        private set
    lateinit var leashRegistry: LeashRegistry
        private set
    lateinit var leashManager: LeashManager
        private set

    val customArrowVelocities = ConcurrentHashMap<UUID, Vector>()
    val customArrowVelocitiesByEntityId = ConcurrentHashMap<Int, Vector>()
    val cachedArrowMultipliers = HashMap<String, Double>()

    var globalArrowMultiplier: Double = 1.0
        private set
    var isSkeletonPassthroughEnabled: Boolean = true
        private set
    var isIllagerPassthroughEnabled: Boolean = true
        private set

    override fun onLoad() {
        PacketEvents.setAPI(SpigotPacketEventsBuilder.build(this))
        PacketEvents.getAPI().settings.reEncodeByDefault(false)
        PacketEvents.getAPI().load()
    }

    override fun onEnable() {
        saveDefaultConfig()
        loadCachedArrowMultipliers()

        PacketEvents.getAPI().init()

        // Register Tab Completion for /twk and /surfacespawn
        getCommand("twk")?.setTabCompleter(this)
        getCommand("surfacespawn")?.setTabCompleter(this)

        val pm = server.pluginManager

        // 1. Shield Combat
        if (config.getBoolean("shield-settings.enabled", true)) {
            ShieldListener.patchPaperGlobal(this)
            pm.registerEvents(ShieldListener(this), this)
        }

        // 2. Custom Food System
        if (config.getBoolean("custom-foods.enabled", true)) {
            customFoodManager = CustomFoodManager(this)
            customFoodListener = CustomFoodListener(this, customFoodManager).also { pm.registerEvents(it, this) }
        }

        // 3. Elytra Mechanics
        if (config.getBoolean("better-elytras.enabled", true)) {
            speedLimiter = ElytraSpeedLimiterListener(this).also { pm.registerEvents(it, this) }
            speedometer = ElytraSpeedometerListener(this).also { pm.registerEvents(it, this) }
            boostJumpHandler = ElytraBoostJumpListener(this).also { pm.registerEvents(it, this) }
            bombingHandler = ElytraBombingListener(this).also { pm.registerEvents(it, this) }
        }

        // 4. Arrow System & Bow Looting
        if (config.getBoolean("arrow-settings.enabled", true)) {
            arrowTrackingManager = ArrowTrackingManager(this).apply { start() }
            ArrowPacketListener.register(this)
            pm.registerEvents(ArrowSpeedListener(this), this)
            bowLootingListener = BowLootingListener(this).also { pm.registerEvents(it, this) }
        }

        // 5. Anvil Overhaul
        if (config.getBoolean("anvil-settings.enabled", true)) {
            AnvilPacketListener.register()
            anvilNoTooExpensiveListener = AnvilNoTooExpensiveListener(this).also { pm.registerEvents(it, this) }
        }

        // 6. Lead Any Mob
        if (config.getBoolean("lead-any-mob.enabled", true)) {
            leashRegistry = LeashRegistry()
            leashManager = LeashManager(this)
            pm.registerEvents(LeashInteractListener(this, leashRegistry), this)
            pm.registerEvents(LeashSnapListener(this), this)
            pm.registerEvents(LeashTeleportListener(this), this)
            pm.registerEvents(LeashPortalListener(this), this)
            pm.registerEvents(LeashElytraBoostListener(this), this)
        }

        // 7. Trident Combat & Utility
        if (config.getBoolean("trident-settings.enabled", true)) {
            tridentAttributeListener = TridentAttributeListener(this).also { pm.registerEvents(it, this) }
            pm.registerEvents(TridentRiptideListener(this), this)
            tridentChannelingListener = TridentChannelingListener(this).also { pm.registerEvents(it, this) }
            pm.registerEvents(TridentDamageListener(this), this)
            tridentHandlingListener = TridentHandlingListener(this).also { pm.registerEvents(it, this) }
            rangedLootingListener = RangedLootingListener(this).also { pm.registerEvents(it, this) }
            tridentAnvilListener = TridentAnvilListener(this).also { pm.registerEvents(it, this) }
        }

        // 8. Spear Combat
        if (config.getBoolean("spear-settings.enabled", true)) {
            pm.registerEvents(SpearListener(), this)
        }

        // 9. Armor Durability
        if (config.getBoolean("custom-armor-durability.enabled", true)) {
            armorDurabilityListener = ArmorDurabilityListener(this).also { pm.registerEvents(it, this) }
        }

        // 10. Storage, Stacks & Always-Eat
        if (config.getBoolean("food-and-storage.custom-stacks.enabled", true)) {
            pm.registerEvents(PotionSoupStackListener(this), this)
        }
        if (config.getBoolean("food-and-storage.bundle-capacity.enabled", true)) {
            bundleCapacityListener = BundleCapacityListener(this).also { pm.registerEvents(it, this) }
        }
        if (config.getBoolean("food-and-storage.always-eat.enabled", true)) {
            alwaysEatListener = AlwaysEatListener(this).apply { registerPacketListener() }.also { pm.registerEvents(it, this) }
        }

        // 11. Gameplay Enhancements
        if (config.getBoolean("wind-charge.enabled", true)) {
            pm.registerEvents(WindChargeListener(this), this)
        }
        if (config.getBoolean("turtle-brushing.enabled", true)) {
            pm.registerEvents(TurtleScuteBrushListener(this), this)
        }
        if (config.getBoolean("inventory-totem.enabled", true)) {
            pm.registerEvents(InventoryTotemListener(this), this)
        }
        if (config.getBoolean("better-ladders.enabled", true)) {
            ladderListener = LadderListener(this).also { pm.registerEvents(it, this) }
        }
        if (config.getBoolean("better-boats.enabled", true)) {
            boatListener = BoatListener(this).also { pm.registerEvents(it, this) }
        }
        if (config.getBoolean("frost-walker.enabled", true)) {
            frostWalkerListener = FrostWalkerListener(this).also { pm.registerEvents(it, this) }
            logger.info("[FrostWalker] Bedrock airborne Frost Walker active.")
        }
        if (config.getBoolean("snow-physics.enabled", true)) {
            fallingSnowListener = FallingSnowListener(this).also { pm.registerEvents(it, this) }
        }
        if (config.getBoolean("villager-restock.enabled", true)) {
            villagerRestockListener = VillagerRestockListener(this).also { pm.registerEvents(it, this) }
        }
        if (config.getBoolean("copper-oxidation.enabled", true)) {
            pm.registerEvents(CopperOxidationListener(this), this)
        }

        // 12. Entity Tweaks & AI
        if (config.getBoolean("entity-tweaks.enabled", true)) {
            entityTweaksListener = EntityTweaksListener(this).also { pm.registerEvents(it, this) }
            if (config.getBoolean("entity-tweaks.custom-mob-ai", true)) {
                pm.registerEvents(MobSpawnNMSListener(this), this)
            }
            if (config.getBoolean("entity-tweaks.witch-heal-against-undead", true)) {
                pm.registerEvents(WitchAttackListener(this), this)
            }
            pm.registerEvents(SnowmanCreeperListener(this), this)

            if (config.getBoolean("entity-tweaks.golem-attack-system", true)) {
                GolemAttackTask(this).runTaskTimer(this, 20L, 10L)
            }
        }

        // 13. Armor Trims
        if (config.getBoolean("armor-trims.enabled", true)) {
            trimListener = ArmorTrimListener(this).apply { startTask() }
            pm.registerEvents(trimListener!!, this)
        }

        // 14. Chainmail Sieve
        if (config.getBoolean("chainmail-sieve.enabled", true)) {
            sieveListener = ChainmailSieveListener(this).apply { startTask() }
            pm.registerEvents(sieveListener!!, this)
        }

        // 15. Consolidated Pet Tweaks
        if (config.getBoolean("pet-tweaks.enabled", true)) {
            petTweaksListener = PetTweaksListener(this).apply { startTasks() }
            pm.registerEvents(petTweaksListener!!, this)
        }

        // 16. Copper Armor Hazards
        if (config.getBoolean("copper-armor.enabled", true)) {
            copperArmorListener = CopperArmorListener(this).also {
                pm.registerEvents(it, this)
                it.startTasks()
            }
        }

        // 17. Magical Campfire
        if (config.getBoolean("magical-campfire.enabled", true)) {
            val campfireListener = MagicalCampfireListener(this)
            pm.registerEvents(campfireListener, this)
            campfireListener.startCampfireTask()
        }

        // 18. Fast Leaf Decay
        if (config.getBoolean("fast-leaf-decay.enabled", true)) {
            leafDecayListener = FastLeafDecayListener(this).also { pm.registerEvents(it, this) }
        }

        // 19. Shulker Dyeing
        if (config.getBoolean("shulker-colors.enabled", true)) {
            pm.registerEvents(ShulkerColorListener(this), this)
        }

        // 20. End Void Teleport
        if (config.getBoolean("void-teleport.enabled", true)) {
            voidTeleportListener = VoidTeleportListener(this).also { pm.registerEvents(it, this) }
        }

        // 21. Better Invisibility
        if (config.getBoolean("better-invisibility.enabled", true)) {
            invisibilityManager = InvisibilityManager(this)
            InvisibilityPacketListener(invisibilityManager).register()
            pm.registerEvents(InvisibilityListener(this, invisibilityManager), this)
        }

        // 22. Crafting, Smelting & Redyeing Recipes
        if (config.getBoolean("crafting-tweaks.enabled", true)) {
            RecipeManager.registerRecipes(this)
        }

        // 23. Painting Tweaks
        if (config.getBoolean("painting-tweaks.enabled", true)) {
            paintingTweaksListener = PaintingTweaksListener(this).also { pm.registerEvents(it, this) }
        }

        // 24. Shears Looting
        if (config.getBoolean("shears-looting.enabled", true)) {
            lootingShearsListener = LootingShearsListener(this).also { pm.registerEvents(it, this) }
        }

        // 25. Tool, Mining & Silk Touch Sign Tweaks
        if (config.getBoolean("tool-block-tweaks.enabled", true)) {
            toolBlockTweaksListener = ToolBlockTweaksListener(this).also { pm.registerEvents(it, this) }
            silkTouchSignListener = SilkTouchSignListener(this).also { pm.registerEvents(it, this) }
        }

        // 26. Dragon Surface Spawn Suppression
        surfaceSpawnManager = SurfaceSpawnManager(this)
        surfaceSpawnListener = SurfaceSpawnListener(this, surfaceSpawnManager).also { pm.registerEvents(it, this) }

        // 27. Minecart Speed & Chain Linking
        if (config.getBoolean("minecart-settings.enabled", true)) {
            minecartSpeedListener = MinecartSpeedListener(this).also {
                pm.registerEvents(it, this)
                it.applyAllLoadedMinecarts()
            }
        }

        // 28. Upward Knockback
        if (config.getBoolean("upward-knockback.enabled", true)) {
            upwardKnockbackListener = UpwardKnockbackListener(this).also { pm.registerEvents(it, this) }
        }

        // 29. MythicMobs-Style Threat Tables
        if (config.getBoolean("threat-tables.enabled", true)) {
            threatTableListener = ThreatTableListener(this).also { pm.registerEvents(it, this) }
        }

        // 30. End City Shulker Respawning
        if (config.getBoolean("shulker-respawner.enabled", true)) {
            shulkerRespawnListener = ShulkerRespawnListener(this).also { pm.registerEvents(it, this) }
        }

        // 31. Hostile End Phantoms & Overworld Suppression
        if (config.getBoolean("end-phantoms.enabled", true)) {
            endPhantomManager = EndPhantomManager(this).also {
                pm.registerEvents(it, this)
                it.startTasks()
            }
        }

        // 32. Rich Signs (Paper 26.3 Native Dialog Editor) & Book & Quill Formatting
        if (config.getBoolean("rich-text-formatting.enabled", true)) {
            richTextSignBookListener = RichTextSignBookListener(this).also { pm.registerEvents(it, this) }
        }

        logger.info("TweaksKompass v1.6 loaded for Paper 26.3.")
    }

    override fun onDisable() {
        FrostWalkerUtil.cleanup()
        tridentAttributeListener?.cleanupAllPlayers()
        copperArmorListener?.stopTasks()
        minecartSpeedListener?.cleanup()
        if (::arrowTrackingManager.isInitialized) {
            arrowTrackingManager.stop()
        }
        if (::invisibilityManager.isInitialized) {
            invisibilityManager.clear()
        }
        endPhantomManager?.stopTasks()
        leafDecayListener?.cleanup()
        customArrowVelocities.clear()
        customArrowVelocitiesByEntityId.clear()
        AnvilPacketListener.preparing.clear()
        PacketEvents.getAPI().terminate()
        logger.info("TweaksKompass disabled.")
    }

    fun loadCachedArrowMultipliers() {
        cachedArrowMultipliers.clear()
        isSkeletonPassthroughEnabled = config.getBoolean("arrow-settings.skeleton-passthrough", true)
        isIllagerPassthroughEnabled = config.getBoolean("arrow-settings.illager-passthrough", true)

        val section = config.getConfigurationSection("arrow-settings.multipliers")
        if (section != null) {
            for (key in section.getKeys(false)) {
                if (key.equals("GLOBAL", ignoreCase = true) || key.equals("DEFAULT", ignoreCase = true)) {
                    globalArrowMultiplier = section.getDouble(key, 1.0)
                } else {
                    cachedArrowMultipliers[key.uppercase()] = section.getDouble(key, 1.0)
                }
            }
        } else {
            globalArrowMultiplier = 1.0
        }
    }

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        val cmdName = command.name.lowercase()

        // 1. Standalone /surfacespawn [toggle|on|off]
        if (cmdName == "surfacespawn") {
            return handleSurfaceSpawnCommand(sender, args.firstOrNull())
        }

        // 2. Shortened Central Command /twk (alias: /tweakskompass)
        if (cmdName == "twk") {
            if (args.isEmpty()) {
                sender.sendRichMessage("<gold>TweaksKompass v1.6</gold> <gray>by JustJaimii</gray>")
                if (sender.isOp || sender.hasPermission("tweakskompass.admin")) {
                    sender.sendRichMessage("<yellow>/twk reload</yellow> <gray>- Reload configuration</gray>")
                }
                if (sender is Player) {
                    sender.sendRichMessage("<yellow>/surfacespawn [toggle|on|off]</yellow> <gray>- Toggle surface mob spawning</gray>")
                }
                return true
            }

            if (args[0].equals("reload", ignoreCase = true)) {
                if (!sender.isOp && !sender.hasPermission("tweakskompass.admin")) {
                    sender.sendRichMessage("<red>You must be a server operator to execute this command.</red>")
                    return true
                }
                reloadConfig()
                if (::customFoodManager.isInitialized) customFoodManager.reload()
                customFoodListener?.reloadConfig()
                loadCachedArrowMultipliers()
                speedLimiter?.updateValues()
                speedometer?.updateValues()
                boostJumpHandler?.updateValues()
                bombingHandler?.updateValues()
                bowLootingListener?.reloadConfig()
                anvilNoTooExpensiveListener?.reloadConfig()
                tridentAttributeListener?.reloadConfig()
                tridentChannelingListener?.reloadConfig()
                tridentHandlingListener?.reloadConfig()
                rangedLootingListener?.reloadConfig()
                tridentAnvilListener?.reloadConfig()
                armorDurabilityListener?.reloadConfig()
                bundleCapacityListener?.reloadConfig()
                alwaysEatListener?.reloadConfig()
                ladderListener?.reloadConfig()
                boatListener?.reloadConfig()
                frostWalkerListener?.reloadConfig()
                fallingSnowListener?.reloadConfig()
                villagerRestockListener?.reloadConfig()
                entityTweaksListener?.reloadConfig()
                trimListener?.reloadConfig()
                sieveListener?.reloadConfig()
                petTweaksListener?.reloadConfig()
                copperArmorListener?.reloadConfig()
                leafDecayListener?.reloadConfig()
                voidTeleportListener?.reloadConfig()
                paintingTweaksListener?.reloadConfig()
                lootingShearsListener?.reloadConfig()
                toolBlockTweaksListener?.reloadConfig()
                silkTouchSignListener?.reloadConfig()
                surfaceSpawnListener?.reloadConfig()
                minecartSpeedListener?.reloadConfig()
                upwardKnockbackListener?.reloadConfig()
                threatTableListener?.reloadConfig()
                shulkerRespawnListener?.reloadConfig()
                richTextSignBookListener?.reloadConfig()
                endPhantomManager?.let {
                    it.reloadConfig()
                    it.startTasks()
                }
                sender.sendRichMessage("<green>[TweaksKompass] Configuration reloaded successfully.</green>")
                return true
            }

            if (args[0].equals("surfacespawn", ignoreCase = true)) {
                return handleSurfaceSpawnCommand(sender, args.getOrNull(1))
            }
        }

        return false
    }

    private fun handleSurfaceSpawnCommand(sender: CommandSender, modeArg: String?): Boolean {
        val player = sender as? Player ?: run {
            sender.sendMessage("This command can only be used by players.")
            return true
        }

        if (!surfaceSpawnManager.hasDefeatedDragon(player)) {
            player.sendRichMessage("<red>You must defeat the Ender Dragon to unlock surface spawn suppression!</red>")
            return true
        }

        val current = surfaceSpawnManager.isSuppressed(player.uniqueId)
        val newState = when (modeArg?.lowercase()) {
            "on", "enable", "suppress" -> true
            "off", "disable", "unsuppress" -> false
            else -> !current
        }

        surfaceSpawnManager.setSuppression(player, newState)

        if (newState) {
            player.sendRichMessage("<green>Surface hostile mob spawns are now <bold>SUPPRESSED</bold> around you.</green>")
        } else {
            player.sendRichMessage("<yellow>Surface hostile mob spawns are now <bold>ALLOWED</bold> around you.</yellow>")
        }
        return true
    }

    override fun onTabComplete(
        sender: CommandSender,
        command: Command,
        alias: String,
        args: Array<out String>
    ): List<String> {
        val cmdName = command.name.lowercase()
        val surfaceOptions = listOf("toggle", "on", "off")

        if (cmdName == "surfacespawn") {
            if (args.size == 1) {
                return surfaceOptions.filter { it.startsWith(args[0], ignoreCase = true) }
            }
            return emptyList()
        }

        if (cmdName == "twk") {
            if (args.size == 1) {
                val subs = mutableListOf("surfacespawn")
                if (sender.isOp || sender.hasPermission("tweakskompass.admin")) {
                    subs.add("reload")
                }
                return subs.filter { it.startsWith(args[0], ignoreCase = true) }
            }
            if (args.size == 2 && args[0].equals("surfacespawn", ignoreCase = true)) {
                return surfaceOptions.filter { it.startsWith(args[1], ignoreCase = true) }
            }
        }

        return emptyList()
    }
}