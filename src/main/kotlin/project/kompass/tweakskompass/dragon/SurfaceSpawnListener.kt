package project.kompass.tweakskompass.dragon

import com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent
import com.destroystokyo.paper.event.entity.SkeletonHorseTrapEvent
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.Tag
import org.bukkit.World
import org.bukkit.entity.*
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.CreatureSpawnEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.generator.structure.Structure
import project.kompass.tweakskompass.TweaksKompass
import java.util.EnumSet
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class SurfaceSpawnListener(
    private val plugin: TweaksKompass,
    private val manager: SurfaceSpawnManager
) : Listener {

    companion object {
        private val TRANSPARENT_ROOF_IGNORED: Set<Material> = EnumSet.noneOf(Material::class.java).apply {
            add(Material.SNOW)
            add(Material.WATER)
            add(Material.BUBBLE_COLUMN)
            add(Material.ICE)
            add(Material.FROSTED_ICE)
            add(Material.GLASS)
            add(Material.TINTED_GLASS)
            add(Material.GLASS_PANE)
            add(Material.BAMBOO)
            add(Material.MOSS_CARPET)
            add(Material.SCAFFOLDING)

            for (mat in Material.entries) {
                val n = mat.name
                if (n.startsWith("LEGACY_")) continue
                if (n.endsWith("_GLASS") || n.endsWith("_GLASS_PANE") ||
                    n.contains("BUSH") || n.contains("VINE") || n.contains("CARPET") ||
                    n.contains("GRASS") || n.contains("FLOWER") || n.contains("FERN") ||
                    n.contains("KELP") || n.contains("LITTER") || n.contains("MOSS")
                ) {
                    add(mat)
                }
            }
        }

        private val EXEMPT_CANDIDATE_TYPES: Set<EntityType> = EnumSet.of(
            EntityType.GUARDIAN,
            EntityType.ELDER_GUARDIAN,
            EntityType.WITCH,
            EntityType.PILLAGER,
            EntityType.VINDICATOR,
            EntityType.EVOKER,
            EntityType.ILLUSIONER
        )
    }

    private val recentTrapTimes = ConcurrentHashMap<UUID, Int>()

    private var isEnabled = true
    private var suppressionRadiusSq = 136.0 * 136.0
    private var allowSkeletonTraps = true

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("dragon-surface-spawn.enabled", true)
        val radius = cfg.getDouble("dragon-surface-spawn.suppression-radius", 136.0).coerceAtLeast(32.0)
        suppressionRadiusSq = radius * radius
        allowSkeletonTraps = cfg.getBoolean("dragon-surface-spawn.allow-skeleton-traps", true)
    }

    @EventHandler
    fun onPlayerJoin(event: PlayerJoinEvent) {
        manager.loadPlayer(event.player)
    }

    @EventHandler
    fun onPlayerQuit(event: PlayerQuitEvent) {
        manager.unloadPlayer(event.player.uniqueId)
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onDragonDeath(event: EntityDeathEvent) {
        val dragon = event.entity as? EnderDragon ?: return
        val endWorld = dragon.world

        Bukkit.getScheduler().runTask(plugin, Runnable {
            for (player in endWorld.players) {
                if (manager.hasDefeatedDragon(player)) {
                    manager.loadPlayer(player)
                    player.sendRichMessage(
                        "<gradient:#00b09b:#96c93d>✦ You have slain the Ender Dragon! Surface hostile mob spawns are now suppressed around you.</gradient>"
                    )
                }
            }
        })
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onSkeletonTrapTrigger(event: SkeletonHorseTrapEvent) {
        if (!isEnabled || !allowSkeletonTraps) return
        recentTrapTimes[event.entity.uniqueId] = Bukkit.getCurrentTick()
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onPreSpawn(event: PreCreatureSpawnEvent) {
        if (shouldSuppressSpawn(event.type, event.spawnLocation, event.reason)) {
            event.setCancelled(true)
            event.setShouldAbortSpawn(true)
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onCreatureSpawn(event: CreatureSpawnEvent) {
        if (shouldSuppressSpawn(event.entityType, event.location, event.spawnReason)) {
            event.isCancelled = true
        }
    }

    private fun shouldSuppressSpawn(
        entityType: EntityType,
        loc: Location,
        reason: CreatureSpawnEvent.SpawnReason
    ): Boolean {
        if (!isEnabled) return false
        if (!manager.hasAnyActive()) return false

        if (reason == CreatureSpawnEvent.SpawnReason.PATROL) return false

        if (allowSkeletonTraps) {
            if (reason == CreatureSpawnEvent.SpawnReason.TRAP ||
                reason == CreatureSpawnEvent.SpawnReason.LIGHTNING
            ) {
                return false
            }
            if (entityType == EntityType.SKELETON && isNearRecentSkeletonTrap(loc)) {
                return false
            }
        }

        // Removed deprecated SpawnReason.CHUNK_GEN for Paper 26.3
        if (reason != CreatureSpawnEvent.SpawnReason.NATURAL &&
            reason != CreatureSpawnEvent.SpawnReason.JOCKEY &&
            reason != CreatureSpawnEvent.SpawnReason.REINFORCEMENTS
        ) {
            return false
        }

        val entityClass = entityType.entityClass ?: return false
        if (!Monster::class.java.isAssignableFrom(entityClass) &&
            !AbstractCubeMob::class.java.isAssignableFrom(entityClass)
        ) {
            return false
        }

        val world = loc.world ?: return false
        if (world.environment != World.Environment.NORMAL) return false

        var hasSuppressedPlayerNearby = false
        val lx = loc.x
        val ly = loc.y
        val lz = loc.z
        for (player in world.players) {
            if (!manager.isSuppressed(player.uniqueId)) continue
            val dx = player.x - lx
            val dy = player.y - ly
            val dz = player.z - lz
            if (dx * dx + dy * dy + dz * dz <= suppressionRadiusSq) {
                hasSuppressedPlayerNearby = true
                break
            }
        }
        if (!hasSuppressedPlayerNearby) return false

        if (!isSurfaceLocation(world, loc)) return false

        if (EXEMPT_CANDIDATE_TYPES.contains(entityType) && isExemptStructureSpawn(world, loc, entityType)) {
            return false
        }

        return true
    }

    private fun isNearRecentSkeletonTrap(loc: Location): Boolean {
        if (recentTrapTimes.isEmpty()) return false
        val currentTick = Bukkit.getCurrentTick()

        recentTrapTimes.entries.removeIf { currentTick - it.value > 30 }
        if (recentTrapTimes.isEmpty()) return false

        val world = loc.world ?: return false
        for (entity in world.getNearbyEntities(loc, 10.0, 10.0, 10.0)) {
            if (entity is SkeletonHorse && recentTrapTimes.containsKey(entity.uniqueId)) {
                return true
            }
        }
        return false
    }

    private fun isExemptStructureSpawn(world: World, loc: Location, entityType: EntityType): Boolean {
        return when (entityType) {
            EntityType.GUARDIAN, EntityType.ELDER_GUARDIAN -> world.hasStructureAt(loc, Structure.MONUMENT)
            EntityType.WITCH -> world.hasStructureAt(loc, Structure.SWAMP_HUT)
            EntityType.PILLAGER, EntityType.VINDICATOR, EntityType.EVOKER, EntityType.ILLUSIONER -> {
                world.hasStructureAt(loc, Structure.PILLAGER_OUTPOST) || world.hasStructureAt(loc, Structure.MANSION)
            }

            else -> false
        }
    }

    private fun isSurfaceLocation(world: World, loc: Location): Boolean {
        val x = loc.blockX
        val z = loc.blockZ
        val spawnY = loc.blockY

        val highestY = world.getHighestBlockYAt(x, z)
        // Fast-exit BEFORE any CraftBlock or skylight lookup (covers ~80% of surface spawns)
        if (spawnY >= highestY) {
            return true
        }

        var cachedSkyLight = -1

        for (y in highestY downTo spawnY + 1) {
            val type = world.getType(x, y, z)

            if (type.isAir) continue
            if (Tag.LEAVES.isTagged(type)) continue
            if (TRANSPARENT_ROOF_IGNORED.contains(type)) continue

            // Lazily read sky light ONLY when encountering a tree log
            if (Tag.LOGS.isTagged(type)) {
                if (cachedSkyLight == -1) {
                    cachedSkyLight = world.getBlockAt(x, spawnY, z).lightFromSky.toInt()
                }
                if (cachedSkyLight >= 8) continue
            }

            // O(1) allocation-free check: full opaque solid cubes (stone, planks, dirt, deepslate) are guaranteed roofs
            if (type.isOccluding) return false

            // Only non-occluding blocks (slabs, stairs, or new 26.3 plants) allocate CraftBlock for isPassable
            if (world.getBlockAt(x, y, z).isPassable) continue

            return false
        }

        return true
    }
}