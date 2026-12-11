package kr.toxicity.hud.nms.v26_R2

import com.google.common.collect.MapMaker
import io.netty.buffer.ByteBuf
import kr.toxicity.hud.api.BetterHudAPI
import io.netty.buffer.ByteBufAllocator
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.ChannelPromise
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.NbtOps
import net.minecraft.nbt.StringTag
import net.minecraft.nbt.Tag
import net.minecraft.network.ConnectionProtocol
import net.minecraft.network.PacketEncoder
import net.minecraft.network.ProtocolInfo
import net.minecraft.network.VarInt
import net.minecraft.network.chat.ComponentSerialization
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ClientboundBossEventPacket
import net.minecraft.server.MinecraftServer
import java.lang.reflect.Field
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Encodes the hud bossbar name to NBT without running the whole component tree through the vanilla codec.
 *
 * The netty threads used to encode every name update from scratch: the codec walks the hud's hundreds of text
 * nodes through DataFixerUpper on each packet, which was about a third of all allocations on a busy server.
 * The hud only changes in a few nodes from one update to the next, so each childless node is encoded once with
 * the vanilla codec and kept, and a name is put together from those tags the way the codec nests them.
 * The result is the same tag the codec builds (see BossBarNameEncoderTest).
 */
internal object BossBarNameEncoder {
    private const val MAX_CACHED_NODES = 1 shl 15

    private val nodes = ConcurrentHashMap<Component, Tag>()
    // the hud keeps handing back the same compacted subtrees while they do not change; weak keys compare by identity
    private val trees = MapMaker().weakKeys().makeMap<Component, Tag>()
    private val serverOps by lazy {
        runCatching { MinecraftServer.getServer().registryAccess().createSerializationContext(NbtOps.INSTANCE) }.getOrNull()
    }

    /** The name as the vanilla codec would write it, or null for anything the hud does not build itself. */
    fun encode(component: Component): Tag? {
        if (component !is TextComponent) return null
        val children = component.children()
        if (children.isEmpty()) return node(component)
        trees[component]?.let { return it }
        val own = node(component.children(emptyList())) ?: return null
        val extra = ArrayList<Tag>(children.size)
        for (child in children) extra += encode(child) ?: return null
        val result = when (own) {
            is CompoundTag -> own.copy()
            is StringTag -> CompoundTag().apply { putString("text", own.value) }
            else -> return null
        }
        result.put("extra", NbtOps.INSTANCE.createList(extra.stream()))
        // a tag handed out here is only ever read: parents and the packet hold it as it is
        trees[component] = result
        return result
    }

    private fun node(component: Component): Tag? {
        nodes[component]?.let { return it }
        val vanilla = AdventureConverter.convert(component) ?: return null
        val tag = ComponentSerialization.CODEC.encodeStart(serverOps ?: NbtOps.INSTANCE, vanilla).result().orElse(null) ?: return null
        if (nodes.size >= MAX_CACHED_NODES) nodes.clear()
        nodes[component] = tag
        return tag
    }
}

/** A name update whose name is already encoded. */
internal class PreEncodedName(val uuid: UUID, val name: Tag)

/**
 * Sits just before the vanilla encoder and writes the bytes of a name update that [BossBarNameEncoder] already
 * encoded, so the packet never goes through the component codec. Every other handler still sees the packet itself.
 * Anything it cannot handle goes on unchanged, and vanilla encodes it as before.
 */
@ChannelHandler.Sharable
internal class PreEncodedBossBarHandler(
    private val probe: ClientboundBossEventPacket,
    private val updateNameOrdinal: Int
) : ChannelOutboundHandlerAdapter() {
    companion object {
        const val NAME = "betterhud_bossbar_name"
        /** Right after this handler the vanilla encoder runs, after every plugin handler on the way. */
        const val ANCHOR = "hackfix"
        private const val ENCODER = "encoder"
        private const val UNKNOWN = Int.MIN_VALUE
        private val protocolInfo: Field? = runCatching {
            PacketEncoder::class.java.declaredFields.first { ProtocolInfo::class.java.isAssignableFrom(it.type) }.apply { isAccessible = true }
        }.getOrNull()
    }

    private val pending = MapMaker().weakKeys().makeMap<ClientboundBossEventPacket, PreEncodedName>()
    @Volatile
    private var bossEventId = UNKNOWN

    /** Marks [packet] as a name update whose name is [name]; it is written from that when it gets here. */
    fun attach(packet: ClientboundBossEventPacket, name: PreEncodedName) {
        pending[packet] = name
    }

    override fun write(ctx: ChannelHandlerContext, msg: Any?, promise: ChannelPromise?) {
        val name = if (msg is ClientboundBossEventPacket) pending.remove(msg) else null
        if (name != null) {
            val id = playBossEventId(ctx)
            if (id >= 0) {
                ctx.write(write(ctx.alloc(), id, name), promise)
                return
            }
        }
        ctx.write(msg, promise)
    }

    fun write(alloc: ByteBufAllocator, id: Int, name: PreEncodedName): ByteBuf {
        val buf = alloc.ioBuffer()
        VarInt.write(buf, id)
        buf.writeLong(name.uuid.mostSignificantBits)
        buf.writeLong(name.uuid.leastSignificantBits)
        VarInt.write(buf, updateNameOrdinal)
        ByteBufCodecs.TRUSTED_TAG.encode(buf, name.name)
        return buf
    }

    /** The boss event packet id while the connection is in play, else -1 so vanilla handles it. */
    private fun playBossEventId(ctx: ChannelHandlerContext): Int {
        val field = protocolInfo ?: return -1
        val encoder = ctx.pipeline().get(ENCODER) as? PacketEncoder<*> ?: return -1
        val info = runCatching { field.get(encoder) as ProtocolInfo<*> }.getOrNull() ?: return -1
        if (info.id() != ConnectionProtocol.PLAY) return -1
        val known = bossEventId
        if (known != UNKNOWN) return known
        // a version whose codec this cannot read leaves every name to vanilla from then on
        return runCatching { packetId(info) }
            .onSuccess { log { info("Bossbar names are encoded ahead (boss event packet $it).") } }
            .onFailure { e -> log { warn("Bossbar names go through the vanilla encoder: ${e.message}") } }
            .getOrDefault(-1).also { bossEventId = it }
    }

    private fun log(block: kr.toxicity.hud.api.BetterHudLogger.() -> Unit) {
        runCatching { BetterHudAPI.inst().bootstrap().logger().block() }
    }

    /** Reads the id the live codec writes for a boss event packet, so it follows the running version. */
    @Suppress("UNCHECKED_CAST")
    fun packetId(info: ProtocolInfo<*>): Int {
        val buf = Unpooled.buffer()
        try {
            (info.codec() as StreamCodec<ByteBuf, Packet<*>>).encode(buf, probe)
            return VarInt.read(buf)
        } finally {
            buf.release()
        }
    }
}
