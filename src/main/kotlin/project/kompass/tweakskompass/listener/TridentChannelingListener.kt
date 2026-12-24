package project.kompass.tweakskompass.listener

import com.google.common.cache.Cache
import com.google.common.cache.CacheBuilder
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.enchantments.Enchantment
import org.bukkit.entity.ExperienceOrb
import org.bukkit.entity.Item
import org.bukkit.entity.LightningStrike
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import org.bukkit.entity.Trident
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.BlockIgniteEvent
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import org.bukkit.event.entity.EntityDeathEvent
import org.bukkit.event.entity.EntityPickupItemEvent
import org.bukkit.event.entity.EntitySpawnEvent
import org.bukkit.event.entity.ItemDespawnEvent
import org.bukkit.event.entity.ItemMergeEvent
import org.bukkit.event.entity.ProjectileHitEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.persistence.PersistentDataType
import project.kompass.tweakskompass.TweaksKompass
import project.kompass.tweakskompass.util.TridentUtil
import java.time.Duration
import java.util.HashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class TridentChannelingListener(private val plugin: TweaksKompass) : Listener {

    private val protectedEntitiesCache: Cache<UUID, Boolean> = CacheBuilder.newBuilder()
        .expireAfterWrite(Duration.ofMinutes(10))
        .build()

    private val recentChannelingDeaths = HashMap<Location, Int>()
    private val strongAttackTicks = ConcurrentHashMap<UUID, Int>()

    private var isEnabled = true
    private var channelingAllItems = true
    private var protectMobDrops = true

    init {
        reloadConfig()
    }

    fun reloadConfig() {
        val cfg = plugin.config
        isEnabled = cfg.getBoolean("trident-settings.enabled", true)
        channelingAllItems = cfg.getBoolean("trident-settings.channeling-all-items", true)
        protectMobDrops = cfg.getBoolean("trident-settings.protect-mob-drops", true)
    }

    // 1. Capture Pre-Reset Attack Cooldown (Matches vanilla's > 0.9F strong-attack threshold)
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    fun onPrePlayerAttack(event: PrePlayerAttackEntityEvent) {
        if (!isEnabled || !channelingAllItems) return
        val player = event.player
        val item = player.inventory.itemInMainHand
        if (!item.containsEnchantment(Enchantment.CHANNELING)) return

        if (player.attackCooldown >= 0.9f) {
            strongAttackTicks[player.uniqueId] = Bukkit.getCurrentTick()
        } else {
            strongAttackTicks.remove(player.uniqueId)
        }
    }

    // 2. Thrown Trident Channeling
    @EventHandler
    fun onTridentHit(event: ProjectileHitEvent) {
        if (!isEnabled) return
        val trident = event.entity as? Trident ?: return
        val item = trident.itemStack

        if (item.containsEnchantment(Enchantment.CHANNELING)) {
            val hitEntity = event.hitEntity
            val hitBlock = event.hitBlock
            val targetLoc = hitEntity?.location?.clone() ?: hitBlock?.location?.clone() ?: trident.location.clone()
            val shooter = trident.shooter as? Player

            Bukkit.getScheduler().runTask(plugin, Runnable {
                val strike = trident.world.spawn(targetLoc, LightningStrike::class.java)
                strike.persistentDataContainer.set(TridentUtil.CHANNELING_LIGHTNING_KEY, PersistentDataType.BYTE, 1.toByte())
                shooter?.let { strike.causingPlayer = it }

                if (hitEntity is LivingEntity && hitEntity.isValid && !hitEntity.isDead) {
                    hitEntity.noDamageTicks = 0
                }
            })
        }
    }

    // 3. Melee Channeling (Requires a full-strength attack; spam-clicking will not summon lightning)
    @EventHandler(priority = EventPriority.NORMAL, ignoreCancelled = true)
    fun onMeleeHit(event: EntityDamageByEntityEvent) {
        if (!isEnabled || !channelingAllItems) return
        if (event.cause == EntityDamageEvent.DamageCause.THORNS) return

        val player = event.damager as? Player ?: return
        val item = player.inventory.itemInMainHand
        if (!item.containsEnchantment(Enchantment.CHANNELING)) return

        val recordedTick = strongAttackTicks.remove(player.uniqueId) ?: return
        if (recordedTick != Bukkit.getCurrentTick()) return

        val victim = event.entity
        val targetLoc = victim.location.clone()

        Bukkit.getScheduler().runTask(plugin, Runnable {
            val strike = victim.world.spawn(targetLoc, LightningStrike::class.java)
            strike.persistentDataContainer.set(TridentUtil.CHANNELING_LIGHTNING_KEY, PersistentDataType.BYTE, 1.toByte())
            strike.causingPlayer = player

            if (victim is LivingEntity && victim.isValid && !victim.isDead) {
                victim.noDamageTicks = 0
            }
        })
    }

    @Suppress("DEPRECATION")
    @EventHandler
    fun onLightningDamage(event: EntityDamageByEntityEvent) {
        val lightning = event.damager as? LightningStrike ?: return
        val entity = event.entity

        val isChanneling = lightning.persistentDataContainer.has(
            TridentUtil.CHANNELING_LIGHTNING_KEY,
            PersistentDataType.BYTE
        )

        if (entity is Item || entity is ExperienceOrb) {
            if (!isChanneling || !protectMobDrops) {
                event.damage = 5.0
                return
            }

            if (protectedEntitiesCache.getIfPresent(entity.uniqueId) != null) {
                event.isCancelled = true
            } else {
                event.damage = 2.0
            }
            return
        }

        if (entity is Player && entity == lightning.causingPlayer) {
            event.isCancelled = true
            return
        }

        event.damage = if (isChanneling) 2.0 else 5.0

        if (event.isApplicable(EntityDamageEvent.DamageModifier.ARMOR)) {
            event.setDamage(EntityDamageEvent.DamageModifier.ARMOR, 0.0)
        }
    }

    @EventHandler
    fun onMobDeath(event: EntityDeathEvent) {
        if (!protectMobDrops) return
        val mob = event.entity as? Mob ?: return

        val damageEvent = mob.lastDamageCause as? EntityDamageByEntityEvent ?: return
        val killedByChanneling = when (val damager = damageEvent.damager) {
            is Trident -> damager.itemStack.containsEnchantment(Enchantment.CHANNELING)
            is Player -> damager.inventory.itemInMainHand.containsEnchantment(Enchantment.CHANNELING)
            is LightningStrike -> damager.causingPlayer != null
            else -> false
        }

        if (killedByChanneling) {
            recentChannelingDeaths[mob.location] = Bukkit.getCurrentTick()
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onEntitySpawn(event: EntitySpawnEvent) {
        if (recentChannelingDeaths.isEmpty()) return

        val entity = event.entity
        if (entity !is Item && entity !is ExperienceOrb) return

        val loc = entity.location
        val world = entity.world
        val currentTick = Bukkit.getCurrentTick()

        var isChannelingDrop = false
        val iterator = recentChannelingDeaths.entries.iterator()

        while (iterator.hasNext()) {
            val (deathLoc, deathTick) = iterator.next()

            if (currentTick - deathTick > 10) {
                iterator.remove()
                continue
            }

            if (deathLoc.world == world && deathLoc.distanceSquared(loc) <= 4.0) {
                isChannelingDrop = true
            }
        }

        if (isChannelingDrop) {
            protectedEntitiesCache.put(entity.uniqueId, true)
            entity.fireTicks = 0
        }
    }

    @EventHandler
    fun onEntityDamage(event: EntityDamageEvent) {
        val entity = event.entity
        if (entity is Item || entity is ExperienceOrb) {
            if (protectedEntitiesCache.getIfPresent(entity.uniqueId) != null) {
                event.isCancelled = true
                entity.fireTicks = 0
            }
        }
    }

    @EventHandler
    fun onItemMerge(event: ItemMergeEvent) {
        val target = event.target
        val entity = event.entity

        if (protectedEntitiesCache.getIfPresent(entity.uniqueId) != null ||
            protectedEntitiesCache.getIfPresent(target.uniqueId) != null
        ) {
            protectedEntitiesCache.put(target.uniqueId, true)
        }

        protectedEntitiesCache.invalidate(entity.uniqueId)
    }

    @EventHandler
    fun onItemPickup(event: EntityPickupItemEvent) {
        protectedEntitiesCache.invalidate(event.item.uniqueId)
    }

    @EventHandler
    fun onItemDespawn(event: ItemDespawnEvent) {
        protectedEntitiesCache.invalidate(event.entity.uniqueId)
    }

    @EventHandler
    fun onBlockIgnite(event: BlockIgniteEvent) {
        if (event.cause == BlockIgniteEvent.IgniteCause.LIGHTNING) {
            val igniter = event.ignitingEntity as? LightningStrike ?: return
            if (igniter.persistentDataContainer.has(TridentUtil.CHANNELING_LIGHTNING_KEY, PersistentDataType.BYTE)) {
                event.isCancelled = true
            }
        }
    }

    @EventHandler
    fun onPlayerQuit(event: PlayerQuitEvent) {
        strongAttackTicks.remove(event.player.uniqueId)
    }
}