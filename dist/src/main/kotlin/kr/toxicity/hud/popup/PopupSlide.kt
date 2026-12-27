package kr.toxicity.hud.popup

import kr.toxicity.hud.api.yaml.YamlObject
import kotlin.math.roundToInt

class PopupSlide(private val from: Int, millis: Long) {
    constructor(section: YamlObject) : this(section.getAsInt("from", 0), section.getAsLong("millis", 350))

    private val nanos = millis.coerceAtLeast(1) * 1_000_000

    fun start(clock: () -> Long = System::nanoTime) = Running(clock)

    inner class Running(private val clock: () -> Long) {
        private val startedAt = clock()

        val offset: Int
            get() {
                val left = 1.0 - ((clock() - startedAt).toDouble() / nanos).coerceIn(0.0, 1.0)
                return (from * left * left * left).roundToInt()
            }

        val done get() = clock() - startedAt >= nanos
    }
}
