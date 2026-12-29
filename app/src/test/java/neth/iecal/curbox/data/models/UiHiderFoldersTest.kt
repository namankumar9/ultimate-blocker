package neth.iecal.curbox.data.models

import org.junit.Assert.assertEquals
import org.junit.Test

class UiHiderFoldersTest {
    private val settings = Settings(uiHiderFolders = mapOf("a" to "Shorts", "b" to "Feeds"))

    @Test
    fun `folders come first and the rest go under their app`() {
        val items = listOf("x" to "yt", "a" to "yt", "y" to "ig", "b" to "ig")
        val folders = groupIntoFolders(items, settings.uiHiderFolders, { it.first }, { it.second }, { it.uppercase() })
        assertEquals(listOf("Feeds", "Shorts", "IG", "YT"), folders.map { it.name })
        assertEquals(listOf(listOf("b"), listOf("a"), listOf("y"), listOf("x")), folders.map { f -> f.items.map { it.first } })
    }

    @Test
    fun `a folder named like an app stays apart from it`() {
        val folders = groupIntoFolders(
            listOf("a" to "ig", "b" to "ig"), mapOf("a" to "Instagram"), { it.first }, { it.second }, { "Instagram" }
        )
        assertEquals(2, folders.map { it.key }.distinct().size)
    }

    @Test
    fun `moving uses the folder that is already there`() {
        assertEquals("Shorts", settings.withItemInFolder("c", " shorts ").uiHiderFolders["c"])
        assertEquals(mapOf("b" to "Feeds"), settings.withItemInFolder("a", "").uiHiderFolders)
    }

    @Test
    fun `renaming can change case, join folders, and remove one`() {
        assertEquals("SHORTS", settings.withFolderRenamed("Shorts", "SHORTS").uiHiderFolders["a"])
        assertEquals(listOf("Feeds"), settings.withFolderRenamed("Shorts", "feeds").uiHiderFolderNames)
        assertEquals(mapOf("b" to "Feeds"), settings.withFolderRenamed("Shorts", "").uiHiderFolders)
    }
}
