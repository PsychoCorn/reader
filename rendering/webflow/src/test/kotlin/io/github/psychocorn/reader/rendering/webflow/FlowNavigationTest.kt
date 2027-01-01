package io.github.psychocorn.reader.rendering.webflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FlowNavigationTest {
    @Test
    fun `steps cover whole document and hit both boundaries`() {
        val blocks = listOf(FlowBlock("a", "a".repeat(1000)), FlowBlock("b", "b".repeat(1000)))
        val navigation = FlowNavigation(blocks, stepChars = 900)

        assertEquals(FlowPosition(0, 0), navigation.start)
        assertEquals(FlowPosition(1, 1000), navigation.end)
        assertEquals(
            listOf(
                FlowPosition(0, 0),
                FlowPosition(0, 900),
                FlowPosition(1, 800),
                FlowPosition(1, 1000),
            ),
            navigation.steps,
        )
        assertNull(navigation.previous(navigation.start))
        assertNull(navigation.next(navigation.end))
        assertEquals(FlowPosition(0, 900), navigation.next(FlowPosition(0, 0)))
        assertEquals(FlowPosition(0, 900), navigation.previous(FlowPosition(1, 800)))
        assertEquals(0.0, navigation.progression(FlowPosition(0, 0)), 0.0001)
        assertEquals(1.0, navigation.progression(FlowPosition(1, 1000)), 0.0001)
        assertEquals(0.5, navigation.progression(FlowPosition(1, 0)), 0.0001)
    }

    @Test
    fun `short document still has several steps`() {
        val navigation = FlowNavigation(listOf(FlowBlock("a", "01234567890123456789")), stepChars = 900)

        assertEquals(5, navigation.effectiveStepChars)
        assertEquals(FlowPosition(0, 0), navigation.start)
        assertEquals(FlowPosition(0, 20), navigation.end)
        assertEquals(4, navigation.steps.size - 1)
    }

    @Test
    fun `empty document has single position`() {
        val navigation = FlowNavigation(listOf(FlowBlock("a", "")), stepChars = 900)

        assertEquals(listOf(FlowPosition(0, 0)), navigation.steps)
        assertNull(navigation.next(navigation.start))
        assertNull(navigation.previous(navigation.start))
        assertEquals(0.0, navigation.progression(navigation.start), 0.0001)
        assertTrue(navigation.contains(FlowPosition(0, 0)))
        assertFalse(navigation.contains(FlowPosition(0, 1)))
        assertFalse(navigation.contains(FlowPosition(1, 0)))
    }

    @Test
    fun `global positions map to canonical block and offset`() {
        val blocks = listOf(FlowBlock("a", "abc"), FlowBlock("b", "defgh"))
        val navigation = FlowNavigation(blocks, stepChars = 100)

        assertEquals(FlowPosition(0, 0), navigation.positionForGlobal(0))
        assertEquals(FlowPosition(0, 2), navigation.positionForGlobal(2))
        assertEquals(FlowPosition(1, 0), navigation.positionForGlobal(3))
        assertEquals(FlowPosition(1, 4), navigation.positionForGlobal(7))
        assertEquals(FlowPosition(1, 5), navigation.positionForGlobal(8))
        assertEquals(FlowPosition(1, 5), navigation.positionForGlobal(999))
        assertEquals(8L, navigation.totalChars)
        assertEquals(FlowPosition(1, 1), navigation.positionAtProgression(0.5))
    }

    @Test
    fun `anchor codec rejects malformed values`() {
        val position = FlowPosition(7, 1234)
        assertEquals(position, FlowAnchorCodec.decode(FlowAnchorCodec.encode(position)))
        assertNull(FlowAnchorCodec.decode(""))
        assertNull(FlowAnchorCodec.decode("7"))
        assertNull(FlowAnchorCodec.decode("7:"))
        assertNull(FlowAnchorCodec.decode("-1:0"))
        assertNull(FlowAnchorCodec.decode("7:abc"))
        assertNull(FlowAnchorCodec.decode("7:1:2"))
    }
}
