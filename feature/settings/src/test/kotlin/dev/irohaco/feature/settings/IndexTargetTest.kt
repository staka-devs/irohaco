package dev.irohaco.feature.settings

import dev.irohaco.core.contracts.FolderRef
import dev.irohaco.core.contracts.LibraryFolder
import org.junit.Test
import kotlin.test.assertEquals

class IndexTargetTest {
    private val cloud = listOf("A/", "B/").map { LibraryFolder(FolderRef("p", it), "PCLOUD:1", false, 1, accountName = "me") }
    private val device = listOf("internal", "sd").map { LibraryFolder(FolderRef(it, "A/"), it, false, 1) }
    private val all = device + cloud

    @Test
    fun `a target opens as places and folders, the device's storages as one place`() {
        assertEquals(setOf("device", "p"), chosenOf(all, null))
        assertEquals(setOf("p"), chosenOf(all, setOf("p")))
        assertEquals(setOf("p:B/"), chosenOf(all, setOf("p:B/")))
        assertEquals(setOf("sd:A/"), chosenOf(all, setOf("sd:A/")))
        assertEquals(setOf("device", "p:A/"), chosenOf(all, setOf("A/")))
    }

    @Test
    fun `a place is checked and cleared whole, leaving the others`() {
        assertEquals(setOf("device"), togglePlace(setOf("p", "device"), cloud))
        assertEquals(setOf("device", "p"), togglePlace(setOf("p:A/", "device"), cloud))
        assertEquals(setOf("p"), togglePlace(setOf("p", "device"), device))
    }

    @Test
    fun `clearing one folder keeps the rest of its place, and checking it again takes the place back`() {
        val without = toggleFolder(setOf("device", "p"), cloud, cloud[0])
        assertEquals(setOf("device", "p:B/"), without)
        assertEquals(setOf("device", "p"), toggleFolder(without, cloud, cloud[0]))
    }
}
