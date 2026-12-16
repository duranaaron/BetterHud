import kr.toxicity.hud.pack.containsAll
import kr.toxicity.hud.pack.writeBuildFolder
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PackBuildFolderTest {
    private val build = mapOf(
        "pack.mcmeta" to "{}".toByteArray(),
        "assets/betterhud/font/hud_a.json" to "a".toByteArray(),
        "assets/minecraft/shaders/core/text.vsh" to "vsh".toByteArray(),
        "betterhud_26_3/assets/minecraft/shaders/core/text.fsh" to "fsh".toByteArray(),
    )

    private fun folder() = Files.createTempDirectory("betterhud-build").toFile()

    private fun File.write(path: String, text: String) = File(this, path).apply {
        parentFile.mkdirs()
        writeText(text)
    }

    private fun File.relativeFiles() = walk().filter { it.isFile }.map { it.relativeTo(this).invariantSeparatorsPath }.toSortedSet()

    @Test
    fun clearDeletesStaleFilesInEveryNamespace() {
        val root = folder()
        root.write("assets/betterhud/font/hud_kraak_image.json", "old")
        root.write("assets/betterhud/textures/old/image_kraak.png", "old")
        root.write("assets/minecraft/textures/old.png", "old")
        root.write("assets/betterhud/font/hud_a.json", "previous")

        root.writeBuildFolder(build, true)

        assertEquals(build.keys.toSortedSet(), root.relativeFiles())
        assertContentEquals("a".toByteArray(), File(root, "assets/betterhud/font/hud_a.json").readBytes())
        assertFalse(File(root, "assets/betterhud/textures").exists(), "a folder left empty is deleted")
        assertTrue(root.isDirectory, "the build folder itself stays")
    }

    @Test
    fun withoutClearStaleFilesStay() {
        val root = folder()
        root.write("assets/other/textures/kept.png", "kept")

        root.writeBuildFolder(build, false)

        assertEquals((build.keys + "assets/other/textures/kept.png").toSortedSet(), root.relativeFiles())
    }

    @Test
    fun containsAllNeedsEveryFile() {
        val root = folder()
        assertFalse(root.containsAll(build.keys), "an empty folder does not hold the build")

        root.writeBuildFolder(build, true)
        assertTrue(root.containsAll(build.keys))

        File(root, "assets/betterhud/font/hud_a.json").delete()
        assertFalse(root.containsAll(build.keys), "a folder missing one file does not hold the build")
    }
}
