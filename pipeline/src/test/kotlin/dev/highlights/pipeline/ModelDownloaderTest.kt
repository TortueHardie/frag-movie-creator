package dev.highlights.pipeline

import com.sun.net.httpserver.HttpServer
import dev.highlights.core.HighlightsException
import dev.highlights.core.progress.ProgressReporter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes

/** Faux serveur de fichiers : sert [files] par chemin, honore `Range: bytes=n-`, note les en-têtes reçus. */
private class FakeFiles(val files: Map<String, ByteArray>) : AutoCloseable {
    val ranges = CopyOnWriteArrayList<String?>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex ->
            val body = files[ex.requestURI.path]
            if (body == null) {
                ex.sendResponseHeaders(404, -1)
                ex.close()
                return@createContext
            }
            val range = ex.requestHeaders.getFirst("Range")
            ranges += range
            val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            val slice = body.copyOfRange(from, body.size)
            ex.sendResponseHeaders(if (range != null) 206 else 200, slice.size.toLong())
            ex.responseBody.use { it.write(slice) }
        }
        start()
    }

    fun url(path: String) = "http://127.0.0.1:${server.address.port}$path"

    override fun close() = server.stop(0)
}

private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

private fun bytes(n: Int, seed: Int) = ByteArray(n) { ((it * 31 + seed) % 251).toByte() }

class ModelDownloaderTest : FunSpec({
    test("télécharge un paquet, vérifie les empreintes et le dit installé") {
        val model = bytes(300_000, 1)
        val vad = bytes(5_000, 2)
        FakeFiles(mapOf("/m.bin" to model, "/v.bin" to vad)).use { server ->
            val config = tempdir().toPath()
            val pack = ModelPack(
                ModelPackId.SUBTITLES,
                listOf(
                    ModelDownload(server.url("/m.bin"), "models/m.bin", sha(model), model.size.toLong()),
                    ModelDownload(server.url("/v.bin"), "models/v.bin", sha(vad), vad.size.toLong()),
                ),
            )
            ModelPacks.status(pack, config).installed shouldBe false
            val fractions = CopyOnWriteArrayList<Double>()
            ModelDownloader(spareBytes = 0).install(pack, config, object : ProgressReporter {
                override fun update(fraction: Double, detail: String?) { fractions += fraction }
                override fun child(label: String, weight: Double) = this
            })
            config.resolve("models/m.bin").readBytes().contentEquals(model) shouldBe true
            config.resolve("models/v.bin").readBytes().contentEquals(vad) shouldBe true
            ModelPacks.status(pack, config).installed shouldBe true
            fractions.last() shouldBe 1.0
            // Rien ne traîne : ni .part ni fichier temporaire.
            config.resolve("models").listDirectoryEntries().map { it.name } shouldContainExactlyInAnyOrder listOf("m.bin", "v.bin")
        }
    }

    test("un téléchargement coupé reprend où il s'était arrêté") {
        val model = bytes(200_000, 3)
        FakeFiles(mapOf("/m.bin" to model)).use { server ->
            val config = tempdir().toPath()
            config.resolve("models").createDirectories().resolve("m.bin.part").writeBytes(model.copyOfRange(0, 120_000))
            val pack = ModelPack(ModelPackId.SUBTITLES, listOf(ModelDownload(server.url("/m.bin"), "models/m.bin", sha(model), model.size.toLong())))
            ModelDownloader(spareBytes = 0).install(pack, config, ProgressReporter.NONE)
            server.ranges shouldBe listOf("bytes=120000-")
            config.resolve("models/m.bin").readBytes().contentEquals(model) shouldBe true
        }
    }

    test("un fichier à la mauvaise empreinte est refusé et effacé, rien n'est installé") {
        val model = bytes(10_000, 4)
        FakeFiles(mapOf("/m.bin" to model)).use { server ->
            val config = tempdir().toPath()
            val pack = ModelPack(ModelPackId.SUBTITLES, listOf(ModelDownload(server.url("/m.bin"), "models/m.bin", sha(bytes(10_000, 5)), model.size.toLong())))
            shouldThrow<HighlightsException> { ModelDownloader(spareBytes = 0).install(pack, config, ProgressReporter.NONE) }
            config.resolve("models/m.bin").exists() shouldBe false
            config.resolve("models/m.bin.part").exists() shouldBe false
        }
    }

    test("une archive n'installe que les fichiers retenus, à plat dans son dossier") {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                listOf("build/llama-completion.exe", "build/ggml.dll", "build/llama-server.exe", "build/LICENSE-LLVM-OpenMP").forEach { name ->
                    z.putNextEntry(ZipEntry(name))
                    z.write(name.toByteArray())
                    z.closeEntry()
                }
            }
        }.toByteArray()
        FakeFiles(mapOf("/llama.zip" to zip)).use { server ->
            val config = tempdir().toPath()
            val download = ModelDownload(
                server.url("/llama.zip"), "llama", sha(zip), zip.size.toLong(), unzip = true,
                keep = { it == LlamaLocator.PROGRAM || it.endsWith(".dll") || it.startsWith("LICENSE") },
                installedFile = "llama/${LlamaLocator.PROGRAM}",
            )
            val pack = ModelPack(ModelPackId.LINES, listOf(download))
            ModelDownloader(spareBytes = 0).install(pack, config, ProgressReporter.NONE)
            config.resolve("llama").listDirectoryEntries().map { it.name } shouldContainExactlyInAnyOrder
                listOf("llama-completion.exe", "ggml.dll", "LICENSE-LLVM-OpenMP")
            ModelPacks.status(pack, config).installed shouldBe true
            LlamaLocator.locate(null, config, emptyMap()) shouldBe config.resolve("llama/llama-completion.exe").toAbsolutePath()
        }
    }

    test("pas assez de place : refusé avant de télécharger") {
        FakeFiles(emptyMap()).use { server ->
            val config = tempdir().toPath()
            val pack = ModelPack(ModelPackId.LINES, listOf(ModelDownload(server.url("/x"), "models/x", "00", 10)))
            shouldThrow<HighlightsException> { ModelDownloader(spareBytes = Long.MAX_VALUE / 2).install(pack, config, ProgressReporter.NONE) }
            server.ranges shouldBe emptyList()
        }
    }

    test("un export story demande les paquets manquants ; style simple ou paquets installés : rien") {
        val base = tempdir().toPath()
        val config = dev.highlights.core.config.LoadedConfig(
            app = dev.highlights.core.config.AppConfig(
                profilesDir = kotlin.io.path.Path("../config/profiles").toAbsolutePath().toString(),
                outputDir = base.resolve("out").toString(),
            ),
            baseDir = base,
            source = null,
        )
        val ffmpeg = dev.highlights.ffmpeg.ProcessFfmpegService(base.resolve("ffmpeg.exe"), base.resolve("ffprobe.exe"))
        val pipeline = Pipelines.create(config, ffmpeg)
        val media = dev.highlights.core.model.MediaInfo(base.resolve("partie.mp4"), 5, kotlin.time.Duration.parse("60s"))
        val grid = dev.highlights.core.model.WindowGrid(kotlin.time.Duration.parse("1s"), kotlin.time.Duration.parse("1s"), media.duration)
        val session = dev.highlights.core.session.Session(
            createdAt = java.time.Instant.now(), media = media, profileId = "valorant",
            timeline = dev.highlights.core.model.ScoredTimeline(grid, List(grid.count) { 0.0 }, emptyMap()), highlights = emptyList(),
        )
        pipeline.missingModelPacks(listOf(session), dev.highlights.core.model.EditStyle.STORY) shouldBe listOf(ModelPackId.SUBTITLES, ModelPackId.LINES)
        pipeline.missingModelPacks(listOf(session), dev.highlights.core.model.EditStyle.SIMPLE) shouldBe emptyList()
        // Paquet des sous-titres posé (fichiers à la bonne taille) : seul le choix des répliques manque.
        ModelPacks.SUBTITLES.downloads.forEach { d ->
            java.io.RandomAccessFile(base.resolve(d.target).also { it.parent.createDirectories() }.toFile(), "rw").use { it.setLength(d.size) }
        }
        pipeline.missingModelPacks(listOf(session), dev.highlights.core.model.EditStyle.STORY) shouldBe listOf(ModelPackId.LINES)
        pipeline.modelPacks().map { it.id to it.installed } shouldBe listOf(ModelPackId.SUBTITLES to true, ModelPackId.LINES to false, ModelPackId.SONGS to false)
    }

    test("le catalogue épingle chaque fichier par son empreinte et sa taille") {
        ModelPacks.ALL.map { it.id } shouldBe ModelPackId.entries
        ModelPacks.ALL.flatMap { it.downloads }.forEach { d ->
            d.sha256.length shouldBe 64
            (d.size > 0) shouldBe true
            d.url.startsWith("https://") shouldBe true
        }
    }
})
