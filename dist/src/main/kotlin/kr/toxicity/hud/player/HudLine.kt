package kr.toxicity.hud.player

import kr.toxicity.hud.api.component.WidthComponent
import kr.toxicity.hud.util.*

class HudLine(val component: WidthComponent, val sources: List<WidthComponent?>) {
    companion object {
        fun of(components: List<WidthComponent>, offsets: List<Int>): HudLine {
            var comp = NEGATIVE_ONE_SPACE_COMPONENT
            val sources = ArrayList<WidthComponent?>(components.size * 3)
            components.forEachIndexed { i, it ->
                val offset = offsets.getOrElse(i) { 0 }
                if (offset != 0) {
                    comp += offset.toSpaceComponent()
                    sources += null
                }
                if (it.component.content().isNotEmpty() || it.component.children().isNotEmpty()) sources += it
                comp += it
                comp += (-it.width - offset).toSpaceComponent()
                sources += null
            }
            return HudLine(comp.finalizeFont(), sources)
        }
    }
}
