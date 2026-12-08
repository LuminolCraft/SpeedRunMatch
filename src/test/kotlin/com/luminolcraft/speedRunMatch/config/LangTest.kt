package com.luminolcraft.speedRunMatch.config

import org.bukkit.configuration.file.YamlConfiguration
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LangTest {

    @TempDir
    lateinit var tempDir: File

    private val logger = Logger.getLogger("LangTest").apply { level = Level.OFF }
    private val langFile: File get() = File(tempDir, "lang.yml")

    private fun lang(): Lang = Lang(logger, langFile).also { it.reload() }

    @Test
    fun `generates chinese defaults`() {
        val lang = lang()

        assertTrue(langFile.exists())
        assertTrue(lang.raw("prefix").contains("速通大赛"))
        val prefix = PlainTextComponentSerializer.plainText().serialize(lang.component("prefix"))
        assertTrue(prefix.contains("速通大赛"))
        assertEquals(8, lang.rawLines("command.help").size)
        assertEquals(5, lang.lines("menu.stats-lore").size)
        assertTrue(langFile.readText(Charsets.UTF_8).contains("补给已空投"))
    }

    @Test
    fun `keeps user override`() {
        lang()

        val config = YamlConfiguration.loadConfiguration(langFile)
        config.set("game.start", "<yellow>自定义开始</yellow>")
        config.save(langFile)

        assertEquals("<yellow>自定义开始</yellow>", lang().raw("game.start"))
    }

    @Test
    fun `missing keys are restored on reload`() {
        lang()

        val config = YamlConfiguration.loadConfiguration(langFile)
        config.set("game.start", null)
        config.set("menu.stats-lore", null)
        config.save(langFile)

        val reloaded = lang()

        assertTrue(reloaded.raw("game.start").contains("比赛开始"))
        assertEquals(5, reloaded.rawLines("menu.stats-lore").size)
    }
}
