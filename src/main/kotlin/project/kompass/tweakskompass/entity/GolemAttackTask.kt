package project.kompass.tweakskompass.entity

import org.bukkit.Bukkit
import org.bukkit.attribute.Attribute
import org.bukkit.entity.*
import org.bukkit.scheduler.BukkitRunnable
import project.kompass.tweakskompass.TweaksKompass

class GolemAttackTask(private val plugin: TweaksKompass) : BukkitRunnable() {

    override fun run() {
        val cfg = plugin.config
        if (!cfg.getBoolean("entity-tweaks.golem-attack-system", true)) return

        val golemRange = cfg.getDouble("entity-tweaks.iron-golem-detection-range", 32.0).coerceIn(8.0, 64.0)
        val golemRangeSq = golemRange * golemRange
        val requireLineOfSight = cfg.getBoolean("entity-tweaks.iron-golem-require-line-of-sight", true)

        for (world in Bukkit.getWorlds()) {
            // 1. Iron Golems (32-block radius with clear Line-of-Sight filtering)
            val ironGolems = world.getEntitiesByClass(IronGolem::class.java)
            for (golem in ironGolems) {
                if (!golem.isValid || golem.isDead) continue

                // Ensure NMS FOLLOW_RANGE matches detection radius (vanilla default is only 16.0)
                val followAttr = golem.getAttribute(Attribute.FOLLOW_RANGE)
                if (followAttr != null && followAttr.baseValue < golemRange) {
                    followAttr.baseValue = golemRange
                }

                val gx = golem.x
                val gy = golem.y
                val gz = golem.z

                // Validate existing target: drop if dead, out of range, or hidden behind walls (> 6 blocks away)
                val currentTarget = golem.target
                if (currentTarget != null) {
                    if (!currentTarget.isValid || currentTarget.isDead || currentTarget.world != world) {
                        golem.target = null
                    } else {
                        val cdx = gx - currentTarget.x
                        val cdy = gy - currentTarget.y
                        val cdz = gz - currentTarget.z
                        val curDistSq = cdx * cdx + cdy * cdy + cdz * cdz

                        if (curDistSq > golemRangeSq || (requireLineOfSight && curDistSq > 36.0 && !golem.hasLineOfSight(currentTarget))) {
                            golem.target = null
                        } else if (isHighPriority(currentTarget)) {
                            // Already locked onto a visible high-priority threat: skip 32-block scan
                            continue
                        }
                    }
                }

                var closestHighPriority: LivingEntity? = null
                var closestHighDistSq = Double.MAX_VALUE

                var closestStandardThreat: LivingEntity? = null
                var closestStandardDistSq = Double.MAX_VALUE

                // Engine-level predicate skips items, villagers, animals, ZombieVillagers, and fellow Golems
                val candidates = world.getNearbyEntities(golem.location, golemRange, golemRange, golemRange) { entity ->
                    entity is LivingEntity &&
                            entity.isValid &&
                            !entity.isDead &&
                            entity !is ZombieVillager &&
                            !EntityTweaksListener.isGolemFaction(entity) &&
                            (entity is Monster || entity is AbstractCubeMob)
                }

                for (entity in candidates) {
                    val candidate = entity as LivingEntity
                    val dx = gx - candidate.x
                    val dy = gy - candidate.y
                    val dz = gz - candidate.z
                    val distSq = dx * dx + dy * dy + dz * dz
                    if (distSq > golemRangeSq) continue

                    if (isHighPriority(candidate)) {
                        // Only run expensive hasLineOfSight raytrace if this mob is closer than our best candidate
                        if (distSq < closestHighDistSq) {
                            if (!requireLineOfSight || golem.hasLineOfSight(candidate)) {
                                closestHighDistSq = distSq
                                closestHighPriority = candidate
                            }
                        }
                    } else if (closestHighPriority == null) {
                        // Skip standard threats completely once any visible high-priority threat has been found
                        if (distSq < closestStandardDistSq) {
                            if (!requireLineOfSight || golem.hasLineOfSight(candidate)) {
                                closestStandardDistSq = distSq
                                closestStandardThreat = candidate
                            }
                        }
                    }
                }

                val targetToSet = closestHighPriority ?: closestStandardThreat
                if (targetToSet != null && golem.target != targetToSet) {
                    golem.target = targetToSet
                }
            }

            // 2. Snow Golems (Creeper prioritization with Line-of-Sight check)
            val snowGolems = world.getEntitiesByClass(Snowman::class.java)
            for (snowman in snowGolems) {
                if (!snowman.isValid || snowman.isDead) continue

                val currentTarget = snowman.target
                if (currentTarget is Creeper && currentTarget.isValid && !currentTarget.isDead) {
                    if (!requireLineOfSight || snowman.hasLineOfSight(currentTarget)) {
                        continue
                    } else {
                        snowman.target = null
                    }
                }

                var closestCreeper: Creeper? = null
                var closestDistSq = Double.MAX_VALUE
                val sx = snowman.x
                val sy = snowman.y
                val sz = snowman.z

                val creepers = world.getNearbyEntities(snowman.location, 15.0, 15.0, 15.0) { entity ->
                    entity is Creeper && entity.isValid && !entity.isDead
                }

                for (entity in creepers) {
                    val creeper = entity as Creeper
                    val dx = sx - creeper.x
                    val dy = sy - creeper.y
                    val dz = sz - creeper.z
                    val distSq = dx * dx + dy * dy + dz * dz
                    if (distSq < closestDistSq) {
                        if (!requireLineOfSight || snowman.hasLineOfSight(creeper)) {
                            closestDistSq = distSq
                            closestCreeper = creeper
                        }
                    }
                }

                if (closestCreeper != null && snowman.target != closestCreeper) {
                    snowman.target = closestCreeper
                }
            }
        }
    }

    private fun isHighPriority(entity: Entity): Boolean {
        return (entity is Zombie && entity !is ZombieVillager) || entity is Raider
    }
}