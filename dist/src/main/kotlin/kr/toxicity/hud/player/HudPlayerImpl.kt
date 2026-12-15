package kr.toxicity.hud.player

import kr.toxicity.command.SenderType
import kr.toxicity.hud.api.component.WidthComponent
import kr.toxicity.hud.api.configuration.HudComponentSupplier
import kr.toxicity.hud.api.configuration.HudObject
import kr.toxicity.hud.api.configuration.HudObjectType
import kr.toxicity.hud.api.player.HudPlayer
import kr.toxicity.hud.api.player.HudPlayerHead
import kr.toxicity.hud.api.player.PointedLocation
import kr.toxicity.hud.api.popup.PopupIteratorGroup
import kr.toxicity.hud.api.popup.PopupUpdater
import kr.toxicity.hud.hud.HudImpl
import kr.toxicity.hud.manager.*
import kr.toxicity.hud.util.*
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import java.util.concurrent.ConcurrentHashMap
import kotlin.collections.forEach

abstract class HudPlayerImpl : HudPlayer {
    private val locationSet = HashSet<PointedLocation>()
    private val componentMap = ConcurrentHashMap<HudObject.Identifier, HudComponentSupplier<*>>()

    private var tick = 0L
    private var idleUpdates = 0L
    @Volatile
    private var fastShowing = false
    private var last: WidthComponent = EMPTY_WIDTH_COMPONENT
    private var additionalComp: WidthComponent? = null
    private var lastBuilt: Component? = null
    private var lastCompacted: Component? = null
    private var lastComps = emptyList<WidthComponent>()
    private val compactor = HudCompactor()
    private val variable = ConcurrentHashMap<String, String>()
    private val placeholderCache = HashMap<String, String>()
    private var updateThread: Thread? = null
    private val popupGroup = ConcurrentHashMap<String, PopupIteratorGroup>()
    private val popupKey = ConcurrentHashMap<Any, PopupUpdater>()
    private var color: BossBar.Color? = null
    private var enabled = true
    private val pointers: MutableSet<PointedLocation> = OverridableSet(keyMapper = {
        it.name
    })

    private val task = HudPlayerTask {
        val speed = ConfigManagerImpl.tickSpeed
        if (speed > 0) asyncTaskTimer(1, speed) {
            update()
        } else null
    }
    private val autoSave = HudPlayerTask {
        asyncTaskTimer(ConfigManagerImpl.autoSaveTime, ConfigManagerImpl.autoSaveTime) {
            save()
        }
    }
    private val locationProvide = HudPlayerTask {
        asyncTaskTimer(ConfigManagerImpl.locationProvideTime, ConfigManagerImpl.locationProvideTime) {
            PlayerManagerImpl.provideLocation(this)
        }
    }

    protected fun inject() {
        HudObjectType.types().forEach { type ->
            type.defaultObjects().forEach { it.add(this) }
        }
        VOLATILE_CODE.inject(this, ShaderManagerImpl.barColor)
    }

    final override fun getHudComponent(): WidthComponent = last
    final override fun getAdditionalComponent(): WidthComponent? = additionalComp
    final override fun setAdditionalComponent(component: WidthComponent?) {
        additionalComp = component
    }

    final override fun getHudObjects(): MutableMap<HudObject.Identifier, HudComponentSupplier<*>> = componentMap

    final override fun getBarColor(): BossBar.Color? = color
    final override fun setBarColor(color: BossBar.Color?) {
        this.color = color
    }

    final override fun getPointedLocation(): MutableSet<PointedLocation> = locationSet

    final override fun cancelTick() {
        task.cancel()
    }

    final override fun startTick() {
        task.restart()
    }

    final override fun getPopupGroupIteratorMap(): MutableMap<String, PopupIteratorGroup> = popupGroup
    final override fun getPopupKeyMap(): MutableMap<Any, PopupUpdater> = popupKey

    final override fun getTick(): Long = tick
    final override fun getVariableMap(): MutableMap<String, String> = variable
    final override fun getHead(): HudPlayerHead = PlayerHeadManager.provideHead(name())
    final override fun isHudEnabled(): Boolean = enabled
    final override fun setHudEnabled(toEnable: Boolean) {
        enabled = toEnable
    }

    final override fun save() {
        val current = DatabaseManagerImpl.currentDatabase
        if (!current.isClosed) current.save(this)
    }

    protected abstract fun updatePlaceholder()

    /**
     * Resolves [key] once per update of this player: the elements and conditions of a hud ask for
     * the same placeholders many times in one update. Outside of that update it always resolves anew.
     */
    fun cachedPlaceholder(key: String, resolver: (HudPlayer) -> String): String =
        if (updateThread === Thread.currentThread()) placeholderCache.getOrPut(key) { resolver(this) } else resolver(this)

    @Synchronized
    final override fun update() {
        // popups count their frames and duration in updates and need every one; without a popup
        // the hud only changes when its placeholders do, so it may rebuild less often
        if (popupGroup.isEmpty() && !fastShowing && ++idleUpdates % ConfigManagerImpl.idleTickSpeed != 0L) return
        updateThread = Thread.currentThread()
        try {
            update0()
        } finally {
            updateThread = null
            placeholderCache.clear()
        }
    }

    private fun update0() {
        updatePlaceholder()
        tick++
        val compList = ArrayList<WidthComponent>()
        var fast = false

        if (enabled && !PLUGIN.isOnReload) {
            componentMap.entries.removeIf { (k, v) ->
                runCatching {
                    val comps = v.get()
                    if (!fast && (v.parent() as? HudImpl)?.fast == true && comps.any {
                            it.component.content().isNotEmpty() || it.component.children().isNotEmpty()
                        }) fast = true
                    compList.addAll(comps)
                    false
                }.handleFailure {
                    "Unable to update ${k}."
                }.getOrDefault(true)
            }
            val popupGroupIterator = popupGroup.values.iterator()
            while (popupGroupIterator.hasNext()) {
                val next = popupGroupIterator.next()
                if (next.index == 0) {
                    popupGroupIterator.remove()
                    continue
                }
                val comp = next.next()
                if (comp.isEmpty()) {
                    popupGroupIterator.remove()
                } else compList += comp
            }
        }
        fastShowing = fast
        if (compList.isNotEmpty() || additionalComp != null) {
            // the huds hand back the same components while nothing in them changed, so the last bossbar still holds
            val compacted = if (additionalComp == null && compList.sameElementsAs(lastComps)) lastCompacted!! else {
                additionalComp?.let {
                    compList += (-it.width / 2).toSpaceComponent() + it
                }
                var comp = NEGATIVE_ONE_SPACE_COMPONENT
                // which hud each child of the bossbar component comes from, so its compaction can be kept
                val sources = ArrayList<WidthComponent?>(compList.size * 2)
                compList.forEach {
                    if (it.component.content().isNotEmpty() || it.component.children().isNotEmpty()) sources += it
                    comp += it
                    comp += (-it.width).toSpaceComponent()
                    sources += null
                }
                last = comp.finalizeFont()

                // compact() is costly and the hud is usually the same as last tick, so reuse that result
                val built = comp.component.build()
                if (built != lastBuilt) {
                    lastCompacted = compactor.compact(built, sources)
                    lastBuilt = built
                }
                lastComps = compList
                lastCompacted!!
            }
            VOLATILE_CODE.showBossBar(this, color ?: ShaderManagerImpl.barColor, compacted)
        } else VOLATILE_CODE.showBossBar(this, color ?: ShaderManagerImpl.barColor, EMPTY_COMPONENT)
    }

    override fun reload() {
        autoSave.restart()
        locationProvide.restart()
        startTick()
        val popupNames = popups.toNonDefaultNames()
        val hudNames = huds.toNonDefaultNames()
        val compassNames = compasses.toNonDefaultNames()
        popupKey.clear()
        componentMap.clear()
        popupGroup.clear()

        HudObjectType.types().forEach { type ->
            type.defaultObjects().forEach { it.add(this) }
        }
        hudNames.toNonDefaultHud().forEach { it.add(this) }
        popupNames.toNonDefaultPopup().forEach { it.add(this) }
        compassNames.toNonDefaultCompass().forEach { it.add(this) }
    }

    final override fun cancel() {
        popupGroup.forEach {
            it.value.clear()
        }
        VOLATILE_CODE.removeBossBar(this)
        cancelTick()
        autoSave.cancel()
        locationProvide.cancel()
    }

    override fun type(): SenderType = SenderType.PLAYER

    override fun pointers(): MutableSet<PointedLocation> = pointers
}