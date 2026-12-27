import kr.toxicity.hud.popup.PopupSlide
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PopupSlideTest {
    private var now = 0L
    private val slide = PopupSlide(-232, 350).start { now }

    private fun at(millis: Long) = millis.let { now = it * 1_000_000; slide.offset }

    @Test
    fun startsOutsideTheScreenAndEndsInPlace() {
        assertEquals(-232, at(0))
        assertFalse(slide.done)
        assertEquals(0, at(350))
        assertTrue(slide.done)
        assertEquals(0, at(5_000))
    }

    @Test
    fun onlyMovesInwardsAndSlowsDown() {
        val steps = (0L..350L step 16).map(::at).zipWithNext { a, b -> b - a }
        assertTrue(steps.all { it in 0..31 }, "$steps")
        assertTrue(steps.first() > steps.last())
    }
}
