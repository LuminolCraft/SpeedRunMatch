package com.luminolcraft.speedRunMatch.event

import com.luminolcraft.speedRunMatch.game.MatchManager
import org.bukkit.entity.EntityType
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDeathEvent

class EntityListener(
    private val matchManager: MatchManager
) : Listener {

    /** 末影龙死亡：击杀者所在队伍获胜。 */
    @EventHandler
    fun onEntityDeath(event: EntityDeathEvent) {
        if (event.entity.type != EntityType.ENDER_DRAGON) return
        matchManager.onDragonDeath(event.entity.world, event.damageSource.causingEntity)
    }
}
