package kr.toxicity.hud.nms.v26_R2

import io.netty.buffer.Unpooled
import io.netty.buffer.UnpooledByteBufAllocator
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.ShadowColor
import net.kyori.adventure.text.format.Style
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.minecraft.SharedConstants
import net.minecraft.core.RegistryAccess
import net.minecraft.nbt.NbtOps
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.VarInt
import net.minecraft.network.chat.ComponentSerialization
import net.minecraft.network.protocol.game.ClientboundBossEventPacket
import net.minecraft.network.protocol.game.GamePacketTypes
import net.minecraft.network.protocol.game.GameProtocols
import net.minecraft.server.Bootstrap
import net.minecraft.world.BossEvent
import java.lang.management.ManagementFactory
import java.util.UUID
import kotlin.random.Random
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class BossBarNameEncoderTest {
    companion object {
        private var booted = false
    }

    @BeforeTest
    fun boot() {
        if (booted) return
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        booted = true
    }

    private val updateName = ClientboundBossEventPacket::class.java.declaredClasses.first { it.isEnum }.enumConstants
        .map { it as Enum<*> }.first { it.name == "UPDATE_NAME" }.ordinal

    private fun handler() = PreEncodedBossBarHandler(
        ClientboundBossEventPacket.createUpdateProgressPacket(
            object : BossEvent(UUID(0, 0), net.minecraft.network.chat.Component.empty(), BossBarColor.WHITE, BossBarOverlay.PROGRESS) {}
        ),
        updateName
    )

    private fun vanillaTag(component: Component) =
        ComponentSerialization.CODEC.encodeStart(NbtOps.INSTANCE, AdventureConverter.convert(component)!!).orThrow

    /** A tree shaped like the hud: an empty root, layout nodes with a font, glyph runs, spaces and some plain text. */
    private fun hudLike(random: Random, depth: Int = 0): Component {
        val fonts = listOf("betterhud:hud_0", "betterhud:hud_1", "betterhud:default", "minecraft:default")
        fun style(): Style {
            val b = Style.style()
            if (random.nextInt(3) > 0) b.font(Key.key(fonts.random(random)))
            when (random.nextInt(4)) {
                0 -> b.color(NamedTextColor.NAMES.values().random(random))
                1 -> b.color(TextColor.color(random.nextInt(0xFFFFFF)))
            }
            if (random.nextInt(5) == 0) b.shadowColor(ShadowColor.shadowColor(random.nextInt()))
            if (random.nextInt(4) == 0) b.decoration(TextDecoration.BOLD, random.nextBoolean())
            if (random.nextInt(6) == 0) b.decoration(TextDecoration.ITALIC, false)
            return b.build()
        }
        fun content() = when (random.nextInt(4)) {
            0 -> ""
            1 -> " ".repeat(random.nextInt(1, 4))
            2 -> "speed ${random.nextInt(200)} km/h"
            else -> String(CharArray(random.nextInt(1, 8)) { (0xE000 + random.nextInt(0x800)).toChar() })
        }
        val plain = random.nextInt(4) == 0
        val node = Component.text(content(), if (plain) Style.empty() else style())
        if (depth >= 3 || random.nextInt(3) == 0) return node
        return node.children(List(random.nextInt(1, 6)) { hudLike(random, depth + 1) })
    }

    @Test
    fun encodesTheSameTagAsTheVanillaCodec() {
        val random = Random(42)
        repeat(2000) {
            val component = Component.text("").children(List(random.nextInt(1, 12)) { hudLike(random) })
            assertEquals(vanillaTag(component), BossBarNameEncoder.encode(component), "for $component")
            // the next frame keeps most of the same subtrees, which come from the cache, and the first must not have changed
            val next = Component.text("").children(component.children().mapIndexed { i, child -> if (i == 0) hudLike(random) else child })
            assertEquals(vanillaTag(next), BossBarNameEncoder.encode(next), "for $next")
            assertEquals(vanillaTag(component), BossBarNameEncoder.encode(component), "again for $component")
        }
        // a few edge shapes: a bare leaf, a plain root with children, a styled empty root
        for (component in listOf(
            Component.text("plain"),
            Component.text("a").append(Component.text("b")),
            Component.text("", NamedTextColor.RED).append(Component.text("x", Style.style().font(Key.key("betterhud:hud_0")).build())),
            Component.text("").append(Component.text("same")).append(Component.text("same")),
        )) {
            assertEquals(vanillaTag(component), BossBarNameEncoder.encode(component), "for $component")
        }
    }

    @Test
    fun leavesWhatTheHudDoesNotBuildToVanilla() {
        assertNull(BossBarNameEncoder.encode(Component.translatable("block.minecraft.stone")))
        assertNull(BossBarNameEncoder.encode(Component.text("").append(Component.keybind("key.jump"))))
        assertNull(BossBarNameEncoder.encode(Component.text("click").clickEvent(net.kyori.adventure.text.event.ClickEvent.runCommand("/x"))))
    }

    @Test
    fun packetBytesDecodeToTheSameName() {
        val handler = handler()
        val random = Random(7)
        val uuid = UUID.randomUUID()
        repeat(200) {
            val component = Component.text("").children(List(random.nextInt(1, 12)) { hudLike(random) })
            val tag = assertNotNull(BossBarNameEncoder.encode(component))
            val buf = handler.write(UnpooledByteBufAllocator.DEFAULT, 1234, PreEncodedName(uuid, tag))
            assertEquals(1234, VarInt.read(buf))
            val packet = ClientboundBossEventPacket.STREAM_CODEC.decode(RegistryFriendlyByteBuf(buf, RegistryAccess.EMPTY))
            assertEquals(0, buf.readableBytes())
            var decoded: net.minecraft.network.chat.Component? = null
            var decodedId: UUID? = null
            packet.dispatch(object : ClientboundBossEventPacket.Handler {
                override fun updateName(id: UUID, name: net.minecraft.network.chat.Component) {
                    decodedId = id
                    decoded = name
                }
            })
            assertEquals(uuid, decodedId)
            assertEquals(AdventureConverter.convert(component), decoded)
            buf.release()
        }
    }

    @Test
    fun readsTheBossEventIdFromTheLiveCodec() {
        val info = GameProtocols.CLIENTBOUND_TEMPLATE.bind { RegistryFriendlyByteBuf(it, RegistryAccess.EMPTY) }
        var expected = -1
        GameProtocols.CLIENTBOUND_TEMPLATE.details().listPackets { type, id -> if (type == GamePacketTypes.CLIENTBOUND_BOSS_EVENT) expected = id }
        assertEquals(expected, handler().packetId(info))
    }

    @Test
    fun allocatesFarLessThanTheVanillaCodec() {
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val random = Random(3)
        // one hud frame and the next, where a single glyph run changed
        val parts = List(40) { hudLike(random) }
        val frames: List<Component> = List(50) { i -> Component.text("").children(parts.mapIndexed { j, part -> if (j == 7) Component.text("speed $i", NamedTextColor.WHITE) else part }) }
        fun measure(block: (Component) -> Unit): Long {
            frames.forEach(block) // warm up
            val before = threads.currentThreadAllocatedBytes
            frames.forEach(block)
            return (threads.currentThreadAllocatedBytes - before) / frames.size
        }
        // what the netty thread did per packet: encode the already converted name
        val converted = frames.associateWith { AdventureConverter.convert(it)!! }
        val vanilla = measure { c ->
            val buf = RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY)
            ComponentSerialization.TRUSTED_STREAM_CODEC.encode(buf, converted.getValue(c))
            buf.release()
        }
        val handler = handler()
        val ours = measure { c ->
            handler.write(UnpooledByteBufAllocator.DEFAULT, 1, PreEncodedName(UUID(0, 0), BossBarNameEncoder.encode(c)!!)).release()
        }
        println("bytes allocated per name: vanilla codec $vanilla, pre-encoded $ours")
        kotlin.test.assertTrue(ours * 4 < vanilla, "pre-encoded $ours vs vanilla $vanilla")
    }
}
