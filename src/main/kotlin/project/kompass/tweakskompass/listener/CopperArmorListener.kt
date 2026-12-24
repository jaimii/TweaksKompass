package project.kompass.tweakskompass.listener

import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.Particle
import org.bukkit.World
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.event.Listener
import org.bukkit.scheduler.BukkitRunnable
import org.bukkit.scheduler.BukkitTask
import project.kompass.tweakskompass.TweaksKompass
import java.util.EnumSet
import java.util.HashSet
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.floor

class CopperArmorListener(private val plugin: TweaksKompass) : Listener {

    companion object {
        private val COPPER_ARMOR_MATERIALS: Set<Material> = EnumSet.of(
            Material.COPPER_HELMET,
            Material.COPPER_CHESTPLATE,
            Material.COPPER_LEGGINGS,
            Material.COPPER_BOOTS
        )
    }

    private var armorCheckTask: BukkitTask? = null
    private var particleTask: BukkitTask? = null

    private var isEnabled = true
    private var checkIntervalTicks = 600L
    private var strikeChancePerPiece = 0.25
    private var ambientSparks = true

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("copper-armor.enabled", true)
        val newInterval = cfg.getLong("copper-armor.check-interval", 600L).coerceAtLeast(20L)
        strikeChancePerPiece = cfg.getDouble("copper-armor.strike-chance-per-piece", 0.25).coerceIn(0.0, 1.0)
        ambientSparks = cfg.getBoolean("copper-armor.ambient-sparks", true)

        val intervalChanged = newInterval != checkIntervalTicks
        checkIntervalTicks = newInterval
        if (armorCheckTask != null && intervalChanged) {
            startArmorCheckTask()
        }
    }

    fun startTasks() {
        startArmorCheckTask()
        startParticleTask()
    }

    fun stopTasks() {
        armorCheckTask?.cancel()
        armorCheckTask = null
        particleTask?.cancel()
        particleTask = null
    }

    private fun startArmorCheckTask() {
        armorCheckTask?.cancel()
        armorCheckTask = object : BukkitRunnable() {
            override fun run() {
                if (!isEnabled || strikeChancePerPiece <= 0.0) return

                val processed = HashSet<LivingEntity>()
                for (player in Bukkit.getOnlinePlayers()) {
                    val world = player.world
                    if (!world.hasStorm()) continue

                    if (processed.add(player) && isExposedToSky(world, player)) {
                        checkAndStrike(player, world)
                    }

                    for (nearby in player.getNearbyEntities(32.0, 32.0, 32.0)) {
                        if (nearby is Mob && processed.add(nearby) && isExposedToSky(world, nearby)) {
                            checkAndStrike(nearby, world)
                        }
                    }
                }
            }
        }.runTaskTimer(plugin, checkIntervalTicks, checkIntervalTicks)
    }

    private fun startParticleTask() {
        particleTask?.cancel()
        particleTask = object : BukkitRunnable() {
            override fun run() {
                if (!isEnabled || !ambientSparks) return

                val processed = HashSet<LivingEntity>()
                for (player in Bukkit.getOnlinePlayers()) {
                    val world = player.world
                    if (!world.hasStorm()) continue

                    if (processed.add(player) && isExposedToSky(world, player)) {
                        spawnCopperParticlesIfEligible(player, world)
                    }

                    for (nearby in player.getNearbyEntities(32.0, 32.0, 32.0)) {
                        if (nearby is Mob && processed.add(nearby) && isExposedToSky(world, nearby)) {
                            spawnCopperParticlesIfEligible(nearby, world)
                        }
                    }
                }
            }
        }.runTaskTimer(plugin, 10L, 10L)
    }

    private fun isExposedToSky(world: World, entity: LivingEntity): Boolean {
        val highestY = world.getHighestBlockYAt(floor(entity.x).toInt(), floor(entity.z).toInt())
        return floor(entity.y).toInt() >= highestY
    }

    private fun countCopperArmor(entity: LivingEntity): Int {
        val equipment = entity.equipment ?: return 0
        var count = 0
        for (item in equipment.armorContents) {
            if (item != null && COPPER_ARMOR_MATERIALS.contains(item.type)) {
                count++
            }
        }
        return count
    }

    private fun checkAndStrike(entity: LivingEntity, world: World) {
        val copperCount = countCopperArmor(entity)
        if (copperCount == 0) return

        val chance = (copperCount * strikeChancePerPiece).coerceAtMost(1.0)
        if (ThreadLocalRandom.current().nextDouble() < chance) {
            world.strikeLightning(entity.location)
        }
    }

    private fun spawnCopperParticlesIfEligible(entity: LivingEntity, world: World) {
        val copperCount = countCopperArmor(entity)
        if (copperCount == 0) return

        val particleCount = if (copperCount >= 4) 10 else copperCount * 2
        val offsetXZ = 0.15 * copperCount
        val offsetY = entity.height / 2.0

        world.spawnParticle(
            Particle.ELECTRIC_SPARK,
            entity.x,
            entity.y + offsetY,
            entity.z,
            particleCount,
            offsetXZ,
            offsetY,
            offsetXZ,
            0.01
        )
    }
}