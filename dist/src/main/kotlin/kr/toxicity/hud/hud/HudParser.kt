package kr.toxicity.hud.hud

import kr.toxicity.hud.api.component.PixelComponent
import kr.toxicity.hud.api.component.WidthComponent
import kr.toxicity.hud.api.player.HudPlayer
import kr.toxicity.hud.api.update.UpdateEvent
import kr.toxicity.hud.component.LayoutComponentContainer
import kr.toxicity.hud.location.PixelLocation
import kr.toxicity.hud.layout.LayoutGroup
import kr.toxicity.hud.location.GuiLocation
import kr.toxicity.hud.renderer.ImageRenderer
import kr.toxicity.hud.resource.GlobalResource
import kr.toxicity.hud.util.EMPTY_WIDTH_COMPONENT
import kr.toxicity.hud.util.Runner
import kr.toxicity.hud.util.sameElementsAs

class HudParser(
    hud: HudImpl,
    resource: GlobalResource,
    private val layout: LayoutGroup,
    gui: GuiLocation,
    pixel: PixelLocation
) {
    private val imageElement = layout.image.map { image ->
        HudImageParser(hud, image, gui, pixel)
    }
    private val textElement = layout.text.mapIndexed { index, textLayout ->
        HudTextParser(index + 1, hud, resource, textLayout, gui, pixel)
    }
    private val headElement = layout.head.map { image ->
        HudHeadParser(hud, image, gui, pixel)
    }

    private val elements = listOf(
        imageElement,
        textElement,
        headElement
    ).flatten()

    val conditions = layout.conditions build UpdateEvent.EMPTY

    private val max = imageElement.maxOfOrNull {
        it.max
    } ?: 0

    fun getComponent(player: HudPlayer): Runner<WidthComponent> {
        val renderer = elements.map {
            it.render(player)
        }
        val empty = EMPTY_WIDTH_COMPONENT
        // the elements hand back the same components while they did not change, and so can this layout
        var lastElements = emptyList<PixelComponent>()
        var lastRecolors = -1L
        var last = empty
        return Runner {
            if (conditions(player)) {
                val f = player.tick
                val recolors = ImageRenderer.recolors.get()
                val components = renderer.map {
                    it(f)
                }
                if (recolors != lastRecolors || !components.sameElementsAs(lastElements)) {
                    last = LayoutComponentContainer(layout.offset, layout.align, layout.flow, layout.flowGap, max)
                        .append(components)
                        .build()
                    lastElements = components
                    lastRecolors = recolors
                }
                last
            } else empty
        }
    }
}