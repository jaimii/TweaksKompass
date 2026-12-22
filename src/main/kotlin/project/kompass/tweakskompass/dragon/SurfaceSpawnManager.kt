package project.kompass.tweakskompass.dragon

import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.Statistic
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.entity.EntityType
import org.bukkit.entity.Player
import project.kompass.tweakskompass.TweaksKompass
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class SurfaceSpawnManager(private val plugin: TweaksKompass) {

    private val playerdataFolder = File(plugin.dataFolder, "playerdata")
    private val freeTheEndKey = NamespacedKey.minecraft("end/kill_dragon")

    private val activeSuppression = ConcurrentHashMap.newKeySet<UUID>()

    init {
        if (!playerdataFolder.exists()) {
            playerdataFolder.mkdirs()
        }
        for (player in Bukkit.getOnlinePlayers()) {
            loadPlayer(player)
        }
    }

    fun hasAnyActive(): Boolean = activeSuppression.isNotEmpty()

    fun isSuppressed(uuid: UUID): Boolean = activeSuppression.contains(uuid)

    fun hasDefeatedDragon(player: Player): Boolean {
        if (player.isOp) return true
        if (player.getStatistic(Statistic.KILL_ENTITY, EntityType.ENDER_DRAGON) > 0) return true

        val adv = Bukkit.getAdvancement(freeTheEndKey)
        if (adv != null && player.getAdvancementProgress(adv).isDone) {
            return true
        }
        return false
    }

    fun loadPlayer(player: Player) {
        val file = File(playerdataFolder, "${player.uniqueId}.yml")
        val config = YamlConfiguration.loadConfiguration(file)

        val isSuppressionToggled = config.getBoolean("surface-spawn-suppression", true)
        val qualified = hasDefeatedDragon(player)

        if (isSuppressionToggled && qualified) {
            activeSuppression.add(player.uniqueId)
        } else {
            activeSuppression.remove(player.uniqueId)
        }

        savePlayerFile(player, isSuppressionToggled)
    }

    fun unloadPlayer(uuid: UUID) {
        activeSuppression.remove(uuid)
    }

    fun setSuppression(player: Player, enabled: Boolean) {
        if (enabled && hasDefeatedDragon(player)) {
            activeSuppression.add(player.uniqueId)
        } else {
            activeSuppression.remove(player.uniqueId)
        }

        savePlayerFile(player, enabled)
    }

    private fun savePlayerFile(player: Player, enabled: Boolean) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, Runnable {
            val file = File(playerdataFolder, "${player.uniqueId}.yml")
            val config = YamlConfiguration()
            config.set("name", player.name)
            config.set("surface-spawn-suppression", enabled)

            try {
                config.save(file)
            } catch (e: IOException) {
                plugin.logger.warning("Failed to save playerdata for ${player.name}: ${e.message}")
            }
        })
    }
}