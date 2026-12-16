package kr.toxicity.hud.pack

import kr.toxicity.hud.manager.ConfigManagerImpl
import kr.toxicity.hud.util.DATA_FOLDER
import kr.toxicity.hud.util.forEachAsync
import kr.toxicity.hud.util.info
import kr.toxicity.hud.util.subFolder
import java.io.File
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.file.Files
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.text.DecimalFormat
import java.util.*
import java.util.function.Function
import java.util.stream.Collectors
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.pathString

enum class PackType {
    FOLDER {
        override fun generate(byteMap: Map<String, ByteArray>): File {
            if (PackUploader.stop()) info("Resource pack host is stopped.")
            val file = DATA_FOLDER.parentFile.subFolder(ConfigManagerImpl.buildFolderLocation)
            if (byteMap.isSameHash { file.containsAll(byteMap.keys) }) return file
            file.writeBuildFolder(byteMap, ConfigManagerImpl.clearBuildFolder)
            info("File packed: ${byteMap.values.sumOf { it.size.toLong() }.mbFormat()}")
            return file
        }
    },
    ZIP {
        override fun generate(byteMap: Map<String, ByteArray>): File {
            val file = File(DATA_FOLDER.parentFile, "${ConfigManagerImpl.buildFolderLocation}.zip")
            if (!byteMap.isSameHash { file.isFile }) {
                val digest = MessageDigest.getInstance("SHA-1")
                file.outputStream()
                    .buffered()
                    .let { DigestOutputStream(it, digest) }
                    .let { ZipOutputStream(it) }
                    .use { zip ->
                        zip.setComment("BetterHud's resource pack.")
                        zip.setLevel(Deflater.BEST_COMPRESSION)
                        byteMap.forEach {
                            val entry = ZipEntry(it.key)
                            zip.putNextEntry(entry)
                            zip.write(it.value)
                            zip.closeEntry()
                            if (ConfigManagerImpl.enableProtection) {
                                entry.crc = it.value.size.toLong()
                                entry.size = BigInteger(it.value).mod(BigInteger.valueOf(Long.MAX_VALUE)).toLong()
                            }
                        }
                    }
                info("Zip packed: ${file.length().mbFormat()}")
                PackUUID.from(digest).apply {
                    save()
                }
            } else {
                PackUUID.previous
            }?.let { uuid ->
                if (ConfigManagerImpl.enableSelfHost) {
                    PackUploader.upload(uuid, file.inputStream().buffered().use {
                        it.readAllBytes()
                    })
                }
            }
            return file
        }
    },
    NONE {
        override fun generate(byteMap: Map<String, ByteArray>): File? {
            if (PackUploader.stop()) info("Resource pack host is stopped.")
            return null
        }
    },
    ;
    companion object {
        private val decimal = DecimalFormat("#,###.###")

        private fun Long.mbFormat(): String {
            return "${decimal.format(BigDecimal("$this.000") / BigDecimal("1048576.000"))}MB"
        }

        private fun Map<String, ByteArray>.isSameHash(isBuilt: () -> Boolean): Boolean {
            return File(DATA_FOLDER.subFolder(".cache"), "zip-hash.txt").run {
                runCatching {
                    MessageDigest.getInstance("SHA-256")
                }.map { digest ->
                    values.forEach {
                        digest.update(it)
                    }
                    UUID.nameUUIDFromBytes(digest.digest()).toString()
                }.getOrNull()?.let {
                    val same = exists() && readText() == it && isBuilt()
                    if (!same) writeText(it)
                    same
                }
            } == true
        }
    }

    abstract fun generate(byteMap: Map<String, ByteArray>): File?
}

/**
 * Whether every path of a build is a file in this folder, so a build whose hash is unchanged
 * is only skipped when the folder really holds it.
 */
internal fun File.containsAll(paths: Collection<String>) = paths.all {
    File(this, it).isFile
}

/**
 * Writes a build into this folder. With [clear], whatever the folder holds that the build did not
 * write is deleted, along with folders left empty by that.
 */
internal fun File.writeBuildFolder(byteMap: Map<String, ByteArray>, clear: Boolean) {
    val root = apply {
        mkdirs()
    }.toPath()
    // Reverse order puts every file before the folders that hold it.
    val pathMap = Files.walk(root).use { stream ->
        stream.collect(Collectors.toMap(
            Function { root.relativize(it).pathString },
            Function { it.toFile() },
            { _, b -> b },
            { TreeMap(Comparator.reverseOrder()) }
        ))
    }
    fun String.toFile(): File {
        val replace = replace('/', File.separatorChar)
        return synchronized(pathMap) {
            pathMap.remove(replace)
        } ?: File(this@writeBuildFolder, replace).apply {
            parentFile.mkdirs()
        }
    }
    byteMap.entries.forEachAsync { (path, bytes) ->
        path.toFile().outputStream().buffered().use {
            it.write(bytes)
        }
    }
    if (clear) pathMap.entries
        .asSequence()
        .filter { (key, _) -> key.isNotEmpty() }
        .forEach { (_, value) -> value.delete() }
}