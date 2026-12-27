import kr.toxicity.hud.api.component.WidthComponent
import kr.toxicity.hud.player.HudLine
import kr.toxicity.hud.util.HudCompactor
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.ShadowColor
import net.kyori.adventure.text.format.Style
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class HudCompactorTest {
    private val spaceFont = Key.key("betterhud", "space")
    private val fonts = listOf(spaceFont, Key.key("betterhud", "hud_a"), Key.key("betterhud", "hud_b"), Key.key("minecraft", "default"))

    private fun Random.style(): Style {
        if (nextInt(4) == 0) return Style.empty()
        val b = Style.style()
        if (nextBoolean()) b.font(fonts.random(this))
        if (nextInt(3) == 0) b.color(if (nextBoolean()) NamedTextColor.WHITE else TextColor.color(nextInt(0xFFFFFF)))
        if (nextInt(4) == 0) b.shadowColor(ShadowColor.shadowColor(nextInt()))
        if (nextInt(4) == 0) b.decoration(TextDecoration.entries.random(this), TextDecoration.State.entries.random(this))
        return b.build()
    }

    private fun Random.text() = when (nextInt(5)) {
        0 -> ""
        1 -> " "
        else -> buildString { repeat(1 + nextInt(4)) { appendCodePoint(0xC0000 + nextInt(64)) } }
    }

    private fun Random.tree(depth: Int): TextComponent.Builder {
        val b = Component.text().content(text()).style(style())
        if (depth > 0) repeat(nextInt(4)) { b.append(tree(depth - 1)) }
        return b
    }

    private fun Random.hud() = WidthComponent(tree(3), nextInt(-40, 40))

    private fun space(width: Int) = WidthComponent(Component.text().content((0xD0000 + width).toChar().toString()), 0)

    /** The bossbar component and its child sources, built the way HudPlayerImpl builds them. */
    private fun build(huds: List<WidthComponent>): Pair<TextComponent, List<WidthComponent?>> {
        var comp = WidthComponent(Component.text().content((0xD0000 - 1).toChar().toString()), 0)
        val sources = ArrayList<WidthComponent?>()
        huds.forEach {
            if (it.component.content().isNotEmpty() || it.component.children().isNotEmpty()) sources += it
            comp += it
            comp += space(-it.width)
            sources += null
        }
        comp.component.font(spaceFont)
        return comp.component.build() to sources
    }

    @Test
    fun compactsLikeAdventure() {
        val random = Random(42)
        repeat(500) { run ->
            val compactor = HudCompactor()
            var huds = List(1 + random.nextInt(6)) { random.hud() }
            repeat(12) { frame ->
                val (built, sources) = build(huds)
                assertEquals(built.compact(), compactor.fast(built, sources), "run $run frame $frame")
                // most huds stay the same object while they do not change; some change, some move, one is edited in place
                huds = huds.map { if (random.nextInt(4) == 0) random.hud() else it }.toMutableList().apply {
                    if (random.nextInt(5) == 0 && size > 1) add(removeAt(0))
                    if (random.nextInt(6) == 0) add(random.hud())
                    if (random.nextInt(8) == 0 && isNotEmpty()) first().component.append(random.tree(1))
                }
            }
        }
    }

    @Test
    fun allocatesLessThanCompactingTheWholeHud() {
        val threads = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val random = Random(3)
        // ten huds of a realistic size where one of them (a speedometer, say) changes every frame
        val huds = MutableList(10) { WidthComponent(random.tree(4), random.nextInt(-40, 40)) }
        val frames = List(100) {
            huds[3] = random.hud()
            build(huds.toList())
        }
        fun measure(block: (Pair<TextComponent, List<WidthComponent?>>) -> Unit): Long {
            frames.forEach(block) // warm up
            val before = threads.currentThreadAllocatedBytes
            frames.forEach(block)
            return (threads.currentThreadAllocatedBytes - before) / frames.size
        }
        val whole = measure { it.first.compact() }
        val compactor = HudCompactor()
        val cached = measure { compactor.fast(it.first, it.second) }
        println("bytes allocated per hud update: whole compaction $whole, cached $cached")
        kotlin.test.assertTrue(cached * 3 < whole, "cached $cached vs whole $whole")
    }

    @Test
    fun keepsWorkingWhenTheRootStyleChanges() {
        val random = Random(7)
        val compactor = HudCompactor()
        val huds = List(4) { random.hud() }
        repeat(3) {
            val (built, sources) = build(huds)
            val restyled = built.style(built.style().color(NamedTextColor.RED))
            assertEquals(built.compact(), compactor.fast(built, sources))
            assertEquals(restyled.compact(), compactor.fast(restyled, sources))
        }
    }

    private fun advance(component: Component): Int {
        val text = (component as TextComponent).content()
        var sum = 0
        text.codePoints().forEach { if (it in 0xD0000 - 2048..0xD0000 + 2047) sum += it - 0xD0000 }
        return sum + component.children().sumOf { advance(it) }
    }

    private fun block(width: Int) = WidthComponent(Component.text().content("a"), width)

    @Test
    fun aSlidingPopupMovesOnlyItself() {
        val huds = listOf(block(40), block(224), block(12))
        val still = HudLine.of(huds, emptyList()).component.component.build()
        val sliding = HudLine.of(huds, listOf(0, -100, 0)).component.component.build()
        assertEquals(advance(still), advance(sliding))
        assertEquals(still.children().size + 1, sliding.children().size)
        assertEquals(-100, advance(sliding.children()[2]))
    }

    @Test
    fun aSlidingPopupCompactsLikeAdventure() {
        repeat(300) { seed ->
            val random = Random(seed)
            val huds = List(1 + random.nextInt(6)) { random.hud() }
            val compactor = HudCompactor()
            for (offset in listOf(-232, -90, -3, 0)) {
                val line = HudLine.of(huds, huds.indices.map { if (it == huds.lastIndex) offset else 0 })
                val built = line.component.component.build()
                assertEquals(built.compact(), compactor.compact(built, line.sources))
            }
        }
    }
}
