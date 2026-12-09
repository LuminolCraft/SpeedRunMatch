package com.luminolcraft.speedRunMatch.team

import com.luminolcraft.speedRunMatch.Main
import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.schedule.Scheduler
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import java.util.*
import java.util.concurrent.TimeUnit

class PartyManager(
    private val plugin: Main,
    private val lang: Lang,
    private val scheduler: Scheduler,
    private val teamManager: TeamManager
) {

    data class Party(val id: UUID, val members: MutableSet<UUID>, val createdAt: Long)

    private data class Invitation(val inviter: UUID, val expiresAt: Long)

    private val parties = HashMap<UUID, Party>()
    private val partyByPlayer = HashMap<UUID, UUID>()
    private val invitations = HashMap<UUID, MutableList<Invitation>>()

    fun startInviteCleanup() {
        scheduler.asyncTimer(INVITE_CLEANUP_SECONDS, INVITE_CLEANUP_SECONDS, TimeUnit.SECONDS) { pruneExpired() }
    }

    @Synchronized
    fun partySize(uuid: UUID): Int = partyByPlayer[uuid]?.let { parties[it]?.members?.size } ?: 1

    @Synchronized
    fun partyCount(): Int = parties.values.count { it.members.size >= 2 }

    @Synchronized
    fun snapshots(): List<TeamBalancer.PartySnapshot> {
        pruneExpiredLocked()
        return parties.values
            .filter { it.members.size >= 2 }
            .map { (val id, val members, val createdAt) -> TeamBalancer.PartySnapshot(id, members.toList(), createdAt) }
    }

    /** 当前允许的最大组队人数。 */
    @Synchronized
    fun maxPartySize(): Int {
        val waiting = plugin.playerManager.waitingCount()
        return teamManager.counts(waiting, partyCount()).maxTeamSize
    }

    /** WAITING 且可组队且未满时给羽毛。 */
    fun canUseFeather(uuid: UUID): Boolean {
        val max = maxPartySize()
        return max >= 2 && partySize(uuid) < max
    }

    fun invite(inviter: Player, target: Player) {
        if (inviter.uniqueId == target.uniqueId) return

        val max = maxPartySize()
        if (max < 2 || partySize(target.uniqueId) >= max) {
            lang.send(inviter, "team.full")
            return
        }
        if (partyIdOf(inviter.uniqueId) != null && partyIdOf(inviter.uniqueId) == partyIdOf(target.uniqueId)) return

        synchronized(this) {
            val list = invitations.getOrPut(target.uniqueId) { mutableListOf() }
            list.removeIf { it.inviter == inviter.uniqueId }
            list.add(Invitation(inviter.uniqueId, System.currentTimeMillis() + INVITE_TTL_MILLIS))
        }

        lang.send(inviter, "team.invite-sent", Placeholder.component("player", Component.text(target.name)))
        sendInviteMessage(target, inviter.name)
    }

    fun accept(invitee: Player, inviterName: String) {
        synchronized(this) {
            val invitation = takeInvitationLocked(invitee.uniqueId, inviterName)
            if (invitation == null) {
                lang.send(invitee, "team.invite-missing")
                return
            }
            val inviterId = invitation.inviter
            val inviteePartyId = partyByPlayer[invitee.uniqueId]
            if (inviteePartyId != null && inviteePartyId == partyByPlayer[inviterId]) return

            val inviterParty = partyByPlayer[inviterId]?.let { parties[it] }
            if ((inviterParty?.members?.size ?: 1) + 1 > maxPartySize()) {
                lang.send(invitee, "team.accept-full")
                return
            }

            // 只把被邀请者本人移入邀请者的组队，不合并整队
            removeFromPartyLocked(invitee.uniqueId)
            (val id, val members) = inviterParty ?: Party(
                UUID.randomUUID(),
                linkedSetOf(inviterId),
                System.currentTimeMillis()
            ).also {
                parties[it.id] = it
                partyByPlayer[inviterId] = it.id
            }
            members.add(invitee.uniqueId)
            partyByPlayer[invitee.uniqueId] = id

            // 清理与被邀请者相关的待处理邀请
            invitations.remove(invitee.uniqueId)
            invitations.entries.forEach { [_, list] -> list.removeIf { it.inviter == invitee.uniqueId } }
            invitations.entries.removeIf { it.value.isEmpty() }
        }

        plugin.playerManager.waitingPlayers().forEach { plugin.playerManager.refreshItems(it) }
        lang.send(invitee, "team.accepted", Placeholder.component("player", Component.text(inviterName)))
    }

    fun deny(invitee: Player, inviterName: String) {
        val removed = synchronized(this) { removeInvitationLocked(invitee.uniqueId, inviterName) }
        if (!removed) {
            lang.send(invitee, "team.invite-missing")
            return
        }
        lang.send(invitee, "team.denied", Placeholder.component("player", Component.text(inviterName)))
    }

    fun leave(uuid: UUID) {
        synchronized(this) { removeFromPartyLocked(uuid) }
    }

    private fun removeFromPartyLocked(uuid: UUID) {
        val partyId = partyByPlayer.remove(uuid) ?: return
        val party = parties[partyId] ?: return
        party.members.remove(uuid)
        if (party.members.size < 2) {
            // 剩 1 人不再构成组队
            party.members.forEach { partyByPlayer.remove(it) }
            parties.remove(partyId)
        }
    }

    /** 人数变化导致组队超限时暴力拆散并通知。 */
    fun onWaitingChanged(waiting: Int) {
        val max = teamManager.counts(waiting, partyCount()).maxTeamSize
        val dissolved = synchronized(this) {
            val oversized = parties.values.filter { it.members.size > max }
            oversized.forEach { (val id, val members) ->
                members.forEach { partyByPlayer.remove(it) }
                parties.remove(id)
            }
            oversized.map { it.members.toList() }
        }
        if (dissolved.isNotEmpty()) {
            for (members in dissolved) {
                for (uuid in members) {
                    val player = Bukkit.getPlayer(uuid) ?: continue
                    lang.send(player, "team.disbanded")
                }
            }
        }
        plugin.playerManager.waitingPlayers().forEach { plugin.playerManager.refreshItems(it) }
    }

    /** 开局前拆散指定组队，返回被拆散的成员。 */
    fun dissolve(partyIds: Set<UUID>): Set<UUID> {
        if (partyIds.isEmpty()) return emptySet()
        val members = mutableSetOf<UUID>()
        synchronized(this) {
            for (partyId in partyIds) {
                val party = parties.remove(partyId) ?: continue
                members.addAll(party.members)
            }
            partyByPlayer.entries.removeIf { it.value in partyIds }
        }
        return members
    }

    fun clearAll() {
        synchronized(this) {
            parties.clear()
            partyByPlayer.clear()
            invitations.clear()
        }
    }

    fun pruneExpired() {
        synchronized(this) { pruneExpiredLocked() }
    }

    private fun pruneExpiredLocked() {
        val now = System.currentTimeMillis()
        invitations.entries.forEach { [_, list] -> list.removeIf { it.expiresAt <= now } }
        invitations.entries.removeIf { it.value.isEmpty() }
    }

    @Synchronized
    private fun partyIdOf(uuid: UUID): UUID? = partyByPlayer[uuid]

    private fun sendInviteMessage(target: Player, inviterName: String) {
        val accept =
            lang.component("team.accept-button").clickEvent(ClickEvent.runCommand("/sr team accept $inviterName"))
        val deny = lang.component("team.deny-button").clickEvent(ClickEvent.runCommand("/sr team deny $inviterName"))
        val line = lang.prefix()
            .append(Component.text(" "))
            .append(
                lang.component(
                    "team.invite-received",
                    Placeholder.component("player", Component.text(inviterName))
                )
            )
            .append(Component.text(" "))
            .append(accept)
            .append(Component.text(" "))
            .append(deny)
        target.sendMessage(line)
    }

    private fun takeInvitationLocked(invitee: UUID, inviterName: String): Invitation? {
        pruneExpiredLocked()
        val inviter = Bukkit.getPlayerExact(inviterName) ?: return null
        val list = invitations[invitee] ?: return null
        return list.firstOrNull { it.inviter == inviter.uniqueId }?.also { list.remove(it) }
    }

    private fun removeInvitationLocked(invitee: UUID, inviterName: String): Boolean {
        pruneExpiredLocked()
        val inviter = Bukkit.getPlayerExact(inviterName) ?: return false
        val list = invitations[invitee] ?: return false
        return list.removeIf { it.inviter == inviter.uniqueId }
    }

    companion object {
        private const val INVITE_TTL_MILLIS = 60_000L
        private const val INVITE_CLEANUP_SECONDS = 10L
    }
}
