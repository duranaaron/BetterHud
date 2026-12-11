package kr.toxicity.hud.util

import kr.toxicity.hud.api.component.WidthComponent
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.VirtualComponent
import net.kyori.adventure.text.format.Style
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Compacts a player's hud exactly like [Component.compact], without compacting the whole hud again on every change.
 *
 * Adventure compacts each child of the root on its own, against the root's style, and then only joins the
 * results at the root. The huds hand back the same [WidthComponent] while nothing in them changed, so what
 * each of them compacted to is kept and only the huds that changed are compacted again. The root is then
 * put together the way [Component.compact] does it, so the result is equal to it (see HudCompactorTest).
 */
class HudCompactor {
    companion object {
        private const val ALWAYS_CHECKED = 64L
        private const val CHECK_EVERY = 512L
        private const val MAX_LEAVES = 4096

        private val compactions = AtomicLong()
        @Volatile
        private var disabled = false

        private fun Component.isText() = this is TextComponent && this !is VirtualComponent

        private fun join(one: TextComponent, two: TextComponent): TextComponent =
            Component.text(one.content() + two.content(), one.style()).children(two.children())

        /** What [child] compacts to under a parent of [parentStyle], or null where Adventure drops it. */
        private fun compactUnder(child: Component, parentStyle: Style): Component? =
            // a parent that is not text keeps its child apart, so this is the child compacted in its context
            Component.translatable("").style(parentStyle).children(listOf(child)).compact().children().firstOrNull()
    }

    private class Compacted(val child: Component, val compacted: Component?)

    private var style: Style? = null
    private var previous = IdentityHashMap<WidthComponent, Compacted>()
    private val leaves = HashMap<Component, Compacted>()

    /**
     * The compacted [built]. [sources] has one entry per child of [built]: the hud that child was built from,
     * or null for a child that was not (the spaces between them).
     */
    fun compact(built: TextComponent, sources: List<WidthComponent?>): Component {
        if (disabled) return built.compact()
        val result = fast(built, sources) ?: return built.compact()
        // the shortcut must stay the same as Adventure's own compaction: check it now and then, and stop at a difference
        val n = compactions.incrementAndGet()
        if (n <= ALWAYS_CHECKED || n % CHECK_EVERY == 0L) {
            val expected = built.compact()
            if (expected != result) {
                disabled = true
                runCatching { warn("The hud is compacted the slow way from now on: the cached compaction differed from Adventure's.") }
                return expected
            }
        }
        return result
    }

    internal fun fast(built: TextComponent, sources: List<WidthComponent?>): Component? {
        val children = built.children()
        if (children.size != sources.size || !built.isText()) return null
        // an empty root around a single child is unwrapped by Adventure, which this does not repeat
        if (children.size == 1 && built.content().isEmpty()) return null
        val parentStyle = built.style()
        if (parentStyle != style) {
            previous.clear()
            leaves.clear()
            style = parentStyle
        }
        if (leaves.size > MAX_LEAVES) leaves.clear()

        val next = IdentityHashMap<WidthComponent, Compacted>(sources.size)
        val append = ArrayList<Component>(children.size)
        for (i in children.indices) {
            val child = children[i]
            val source = sources[i]
            val done = when {
                source != null -> previous[source]?.takeIf { it.child == child }
                    ?: Compacted(child, compactUnder(child, parentStyle))
                child.children().isEmpty() -> leaves.getOrPut(child) { Compacted(child, compactUnder(child, parentStyle)) }
                else -> Compacted(child, compactUnder(child, parentStyle))
            }
            if (source != null) next[source] = done
            done.compacted?.let { append += it }
        }
        previous = next

        // from here on the same steps as Adventure takes at the root, with the root's own style as the context
        var root: TextComponent = built.children(emptyList())
        while (append.isNotEmpty()) {
            val child = append[0]
            if (child.isText() && child.style().merge(parentStyle, Style.Merge.Strategy.IF_ABSENT_ON_TARGET) == parentStyle) {
                root = join(root, child as TextComponent)
                append.removeAt(0)
                append.addAll(0, child.children())
            } else break
        }
        var i = 0
        while (i + 1 < append.size) {
            val child = append[i]
            val neighbor = append[i + 1]
            if (child.children().isEmpty() && child.isText() && neighbor.isText()) {
                val childStyle = child.style().merge(parentStyle, Style.Merge.Strategy.IF_ABSENT_ON_TARGET)
                val neighborStyle = neighbor.style().merge(parentStyle, Style.Merge.Strategy.IF_ABSENT_ON_TARGET)
                if (childStyle == neighborStyle) {
                    append[i] = join(child as TextComponent, neighbor as TextComponent)
                    append.removeAt(i + 1)
                    continue
                }
            }
            i++
        }
        return root.children(append)
    }
}
