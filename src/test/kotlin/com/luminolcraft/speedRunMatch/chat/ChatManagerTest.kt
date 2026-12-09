package com.luminolcraft.speedRunMatch.chat

import com.luminolcraft.speedRunMatch.config.Lang
import com.luminolcraft.speedRunMatch.config.Settings
import com.luminolcraft.speedRunMatch.game.MatchPlayer
import com.luminolcraft.speedRunMatch.game.PlayerState
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.UUID
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ChatManagerTest {

    @TempDir
    lateinit var tempDir: File

    private val logger = Logger.getLogger("ChatManagerTest").apply { level = Level.OFF }

    private fun chatManager(): ChatManager {
        val settings = Settings(logger, File(tempDir, "config.yml")).also { it.reload() }
        val lang = Lang(logger, File(tempDir, "lang.yml")).also { it.reload() }
        return ChatManager(settings, lang)
    }

    private fun player(state: PlayerState, teamId: String? = null) =
        MatchPlayer(UUID.randomUUID(), state, teamId = teamId)

    @Test
    fun `global prefix is stripped`() {
        assertEquals("hello" to true, ChatManager.splitGlobal("!hello"))
        assertEquals("hello" to true, ChatManager.splitGlobal("@hello"))
        assertEquals("你好" to true, ChatManager.splitGlobal("！你好"))
        assertEquals("hello" to false, ChatManager.splitGlobal("hello"))
        assertEquals("" to true, ChatManager.splitGlobal("!"))
    }

    @Test
    fun `idle only sees idle`() {
        val sender = player(PlayerState.IDLE)
        val idle1 = player(PlayerState.IDLE)
        val idle2 = player(PlayerState.IDLE)
        val waiting = player(PlayerState.WAITING)
        val gaming = player(PlayerState.GAMING, "red")

        val audience = ChatManager.audience(sender, listOf(sender, idle1, idle2, waiting, gaming), global = true)

        assertEquals(setOf(sender.uuid, idle1.uuid, idle2.uuid), audience.toSet())
    }

    @Test
    fun `waiting only sees waiting`() {
        val sender = player(PlayerState.WAITING)
        val waiting = player(PlayerState.WAITING)
        val idle = player(PlayerState.IDLE)

        val audience = ChatManager.audience(sender, listOf(sender, waiting, idle), global = false)

        assertEquals(setOf(sender.uuid, waiting.uuid), audience.toSet())
    }

    @Test
    fun `watching only sees watching`() {
        val sender = player(PlayerState.WATCHING, "red")
        val watcher = player(PlayerState.WATCHING, "blue")
        val gaming = player(PlayerState.GAMING, "red")

        val audience = ChatManager.audience(sender, listOf(sender, watcher, gaming), global = true)

        assertEquals(setOf(sender.uuid, watcher.uuid), audience.toSet())
    }

    @Test
    fun `gaming team chat reaches same team gaming and watching`() {
        val sender = player(PlayerState.GAMING, "red")
        val teammate = player(PlayerState.GAMING, "red")
        val deadTeammate = player(PlayerState.WATCHING, "red")
        val enemy = player(PlayerState.GAMING, "blue")
        val spectator = player(PlayerState.WATCHING)

        val audience = ChatManager.audience(
            sender,
            listOf(sender, teammate, deadTeammate, enemy, spectator),
            global = false
        )

        assertEquals(setOf(sender.uuid, teammate.uuid, deadTeammate.uuid), audience.toSet())
    }

    @Test
    fun `gaming global reaches all gaming and watching`() {
        val sender = player(PlayerState.GAMING, "red")
        val enemy = player(PlayerState.GAMING, "blue")
        val spectator = player(PlayerState.WATCHING)
        val idle = player(PlayerState.IDLE)

        val audience = ChatManager.audience(
            sender,
            listOf(sender, enemy, spectator, idle),
            global = true
        )

        assertEquals(setOf(sender.uuid, enemy.uuid, spectator.uuid), audience.toSet())
    }

    @Test
    fun `render uses chinese team name and colored player name`() {
        val chat = chatManager()
        val teamName = chat.teamName("red")
        val sender = chat.playerComponent("Steve", "red")
        val message = Component.text("大家好")

        val teamText = PlainTextComponentSerializer.plainText().serialize(teamName)
        val teamLine = PlainTextComponentSerializer.plainText()
            .serialize(chat.render(global = false, team = teamName, sender = sender, message = message))
        val globalLine = PlainTextComponentSerializer.plainText()
            .serialize(chat.render(global = true, team = teamName, sender = sender, message = message))

        assertEquals("红队", teamText)
        assertTrue(teamLine.contains("红队"))
        assertTrue(teamLine.contains("Steve"))
        assertTrue(teamLine.contains("大家好"))
        assertTrue(globalLine.contains("全局"))
    }

    @Test
    fun `empty message after prefix is not sent`() {
        val chat = chatManager()
        val sender = player(PlayerState.IDLE)
        val sent = mutableListOf<Pair<UUID, Component>>()

        chat.handle(sender, "Steve", "!", listOf(sender)) { uuid, component -> sent.add(uuid to component) }

        assertTrue(sent.isEmpty())
    }
}
