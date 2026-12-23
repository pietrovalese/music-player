package com.pietro.musicplayer.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AndroidAutoMediaTreeTest {

    @Test
    fun `encodePlayableId and parsePlayableId round-trip complex container ids`() {
        val containers = listOf(
            AndroidAutoMediaTree.NODE_ALL_SONGS,
            "${AndroidAutoMediaTree.PREFIX_PLAYLIST}42",
            "${AndroidAutoMediaTree.PREFIX_MIX}daily_mix_1",
            "${AndroidAutoMediaTree.PREFIX_ARTIST}daft punk",
            "${AndroidAutoMediaTree.PREFIX_GENRE}Hip-Hop & Rap"
        )
        for (container in containers) {
            val encoded = AndroidAutoMediaTree.encodePlayableId(container, 12345L)
            val parsed = AndroidAutoMediaTree.parsePlayableId(encoded)
            assertEquals(container to 12345L, parsed)
        }
    }

    @Test
    fun `parsePlayableId rejects invalid ids`() {
        assertNull(AndroidAutoMediaTree.parsePlayableId("12345"))
        assertNull(AndroidAutoMediaTree.parsePlayableId("PLAY:"))
        assertNull(AndroidAutoMediaTree.parsePlayableId("PLAY:|123"))
        assertNull(AndroidAutoMediaTree.parsePlayableId("PLAY:node_all_songs|not_a_number"))
    }

    @Test
    fun `paginate bounds pages safely and caps pageSize`() {
        val items = (1..250).toList()
        assertEquals((1..100).toList(), AndroidAutoMediaTree.paginate(items, page = 0, pageSize = 500))
        assertEquals((11..20).toList(), AndroidAutoMediaTree.paginate(items, page = 1, pageSize = 10))
        assertEquals(emptyList<Int>(), AndroidAutoMediaTree.paginate(items, page = 30, pageSize = 10))
        assertEquals(emptyList<Int>(), AndroidAutoMediaTree.paginate(items, page = -1, pageSize = 10))
        assertEquals(emptyList<Int>(), AndroidAutoMediaTree.paginate(items, page = 0, pageSize = 0))
    }

    @Test
    fun `windowAroundIndex keeps tapped item inside bounded queue window`() {
        val items = (0 until 120).toList()

        val (startWindow, startIdx) = AndroidAutoMediaTree.windowAroundIndex(items, targetIndex = 2, windowSize = 50)
        assertEquals(50, startWindow.size)
        assertEquals(0, startWindow.first())
        assertEquals(2, startWindow[startIdx])

        val (midWindow, midIdx) = AndroidAutoMediaTree.windowAroundIndex(items, targetIndex = 60, windowSize = 50)
        assertEquals(50, midWindow.size)
        assertEquals(60, midWindow[midIdx])

        val (endWindow, endIdx) = AndroidAutoMediaTree.windowAroundIndex(items, targetIndex = 119, windowSize = 50)
        assertEquals(50, endWindow.size)
        assertEquals(119, endWindow.last())
        assertEquals(119, endWindow[endIdx])

        val (smallWindow, smallIdx) = AndroidAutoMediaTree.windowAroundIndex(listOf(10, 20, 30), targetIndex = 1, windowSize = 50)
        assertEquals(listOf(10, 20, 30), smallWindow)
        assertEquals(1, smallIdx)
    }

    @Test
    fun `root and extra constants match Android Auto contract`() {
        assertEquals("auto_recent_root", AndroidAutoMediaTree.RECENT_ROOT_ID)
        assertEquals("android.media.browse.CONTENT_STYLE_SUPPORTED", AndroidAutoMediaTree.EXTRA_CONTENT_STYLE_SUPPORTED)
        assertEquals("android.media.browse.SEARCH_SUPPORTED", AndroidAutoMediaTree.EXTRA_SEARCH_SUPPORTED)
    }
}
