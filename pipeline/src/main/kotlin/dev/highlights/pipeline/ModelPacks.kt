package dev.highlights.pipeline

import dev.highlights.core.HighlightsException
import dev.highlights.core.i18n.Message
import dev.highlights.core.progress.ProgressReporter
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.Duration
import java.util.zip.ZipInputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

private val log = KotlinLogging.logger {}

/** Les paquets que l'application sait télécharger. */
enum class ModelPackId {
    /** Sous-titres justes : modèle whisper large-v3, détection de la voix, voix des amis (~1,1 Go). */
    SUBTITLES,

    /** Choix des répliques : modèle de langue Qwen 2.5 7B et le programme llama.cpp qui le lit (~4,7 Go). */
    LINES,

    /** Écoute des morceaux : le réseau qui les sépare en voix, batterie, basse et reste (~0,1 Go). */
    SONGS,
}

/**
 * Un fichier à télécharger, épinglé par son empreinte : un fichier remplacé chez Hugging Face ou GitHub est refusé
 * plutôt que d'installer autre chose que ce qui a été essayé.
 *
 * [target] est relatif au dossier de configuration (là où les profils cherchent `models/…`). Une archive ([unzip])
 * est décompressée dans [target] (un dossier), seulement les fichiers de premier niveau qu'[keep] retient.
 */
data class ModelDownload(
    val url: String,
    val target: String,
    val sha256: String,
    val size: Long,
    val unzip: Boolean = false,
    val keep: (String) -> Boolean = { true },
    /** Fichier dont la présence dit que l'archive est installée (relatif au dossier de configuration). */
    val installedFile: String = target,
)

/** Un paquet : ce qu'il installe et le fichier de chacun qui prouve qu'il est là. */
data class ModelPack(val id: ModelPackId, val downloads: List<ModelDownload>) {
    /** Taille totale téléchargée, en octets. */
    val size: Long get() = downloads.sumOf { it.size }
}

/** État d'un paquet dans un dossier de configuration. */
data class ModelPackStatus(val id: ModelPackId, val installed: Boolean, val size: Long, val missingBytes: Long)

/**
 * Catalogue des paquets. Empreintes vérifiées le 2026-11-28 contre les fichiers essayés sur la machine du joueur
 * (et l'ETag Hugging Face, qui est le SHA-256 du fichier) ; versions des programmes : celles mesurées dans
 * `output/revue/sous-titres-precis/` et `output/revue/sous-titres-selectifs/`.
 */
object ModelPacks {
    private const val HF = "https://huggingface.co"

    val SUBTITLES = ModelPack(
        ModelPackId.SUBTITLES,
        listOf(
            ModelDownload(
                "$HF/ggerganov/whisper.cpp/resolve/main/ggml-large-v3-q5_0.bin", "models/ggml-large-v3-q5_0.bin",
                "d75795ecff3f83b5faa89d1900604ad8c780abd5739fae406de19f23ecd98ad1", 1_081_140_203,
            ),
            ModelDownload(
                "$HF/ggml-org/whisper-vad/resolve/main/ggml-silero-v5.1.2.bin", "models/ggml-silero-v5.1.2.bin",
                "29940d98d42b91fbd05ce489f3ecf7c72f0a42f027e4875919a28fb4c04ea2cf", 885_098,
            ),
            ModelDownload(
                "$HF/Wespeaker/wespeaker-voxceleb-resnet34-LM/resolve/main/voxceleb_resnet34_LM.onnx",
                "models/wespeaker-voxceleb-resnet34-LM.onnx",
                "7bb2f06e9df17cdf1ef14ee8a15ab08ed28e8d0ef5054ee135741560df2ec068", 26_530_309,
            ),
        ),
    )

    val LINES = ModelPack(
        ModelPackId.LINES,
        listOf(
            // Programme d'abord : petit, il échoue vite si GitHub ne répond pas, avant les 4,7 Go du modèle.
            ModelDownload(
                "https://github.com/ggml-org/llama.cpp/releases/download/b12647/llama-b12647-bin-win-vulkan-x64.zip", "llama",
                "2de585722862615e23054eee507abdd627b25eea423fe4cc2ab2713e84a41787", 38_939_463,
                unzip = true,
                // llama-completion et ses bibliothèques ; pas les vingt autres programmes de l'archive.
                keep = { it == LlamaLocator.PROGRAM || it.endsWith(".dll") || it.startsWith("LICENSE") },
                installedFile = "llama/${LlamaLocator.PROGRAM}",
            ),
            ModelDownload(
                "$HF/bartowski/Qwen2.5-7B-Instruct-GGUF/resolve/main/Qwen2.5-7B-Instruct-Q4_K_M.gguf",
                "models/Qwen2.5-7B-Instruct-Q4_K_M.gguf",
                "65b8fcd92af6b4fefa935c625d1ac27ea29dcb6ee14589c55a8f115ceaaa1423", 4_683_074_240,
            ),
        ),
    )

    /**
     * Réseau de Demucs (Meta, MIT) exporté par `outils/exporter-demucs.py` : personne ne publie cette version, elle est dans
     * une release à part du projet, marquée « pre-release » pour que la recherche de mise à jour ne la prenne pas.
     */
    val SONGS = ModelPack(
        ModelPackId.SONGS,
        listOf(
            ModelDownload(
                "https://github.com/TortueHardie/frag-movie-creator/releases/download/modele-musique-1/htdemucs-core.onnx",
                "models/htdemucs-core.onnx",
                "818509bc5522cb9fda2ce55d8a7c77cd696f9af7e4831bace08e9604de734472", 101_875_680,
            ),
        ),
    )

    val ALL: List<ModelPack> = listOf(SUBTITLES, LINES, SONGS)

    fun of(id: ModelPackId): ModelPack = ALL.first { it.id == id }

    /** Un fichier compte s'il est là à la bonne taille (une archive : son programme est là). */
    fun installed(download: ModelDownload, configDir: Path): Boolean {
        val file = configDir.resolve(download.installedFile)
        return if (download.unzip) file.isRegularFile() else file.isRegularFile() && file.fileSize() == download.size
    }

    fun status(pack: ModelPack, configDir: Path): ModelPackStatus {
        val missing = pack.downloads.filterNot { installed(it, configDir) }
        return ModelPackStatus(pack.id, missing.isEmpty(), pack.size, missing.sumOf { it.size })
    }

    fun status(configDir: Path): List<ModelPackStatus> = ALL.map { status(it, configDir) }
}

/**
 * Télécharge un paquet dans le dossier de configuration. Chaque fichier passe par `<cible>.part` : un téléchargement
 * coupé (annulé, réseau perdu, application fermée) reprend où il s'était arrêté (en-tête `Range`) ; l'empreinte est
 * vérifiée avant de mettre le fichier à sa place, d'un seul déplacement. Les fichiers déjà là ne sont pas refaits.
 */
class ModelDownloader(
    private val http: HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.ALWAYS)
        .connectTimeout(Duration.ofSeconds(20))
        .build(),
    /** Place libre gardée en plus de ce qui reste à télécharger. */
    private val spareBytes: Long = 200L * 1024 * 1024,
) {
    suspend fun install(pack: ModelPack, configDir: Path, progress: ProgressReporter) = withContext(Dispatchers.IO) {
        val todo = pack.downloads.filterNot { ModelPacks.installed(it, configDir) }
        checkSpace(configDir, todo.sumOf { it.size - partSize(configDir, it) })
        val total = pack.size.toDouble()
        var done = pack.size - todo.sumOf { it.size }
        for (download in todo) {
            val base = done
            fetch(download, configDir) { bytes -> progress.update((base + bytes) / total, download.target.substringAfterLast('/')) }
            done += download.size
        }
        progress.complete()
        log.info { "Paquet ${pack.id} installé dans $configDir" }
    }

    private fun partOf(configDir: Path, download: ModelDownload): Path =
        if (download.unzip) configDir.resolve(download.target).resolve(".download").resolve(download.url.substringAfterLast('/') + ".part")
        else configDir.resolve(download.target + ".part")

    private fun partSize(configDir: Path, download: ModelDownload): Long =
        partOf(configDir, download).let { if (it.isRegularFile()) it.fileSize() else 0L }

    private fun checkSpace(configDir: Path, needed: Long) {
        configDir.createDirectories()
        val free = Files.getFileStore(configDir).usableSpace
        if (free < needed + spareBytes) {
            throw HighlightsException(Message("error.models.noSpace", "needed" to gigabytes(needed + spareBytes), "free" to gigabytes(free)))
        }
    }

    private suspend fun fetch(download: ModelDownload, configDir: Path, onBytes: (Long) -> Unit) {
        val part = partOf(configDir, download)
        part.parent.createDirectories()
        var have = if (part.isRegularFile()) part.fileSize() else 0L
        if (have > download.size) {
            part.deleteIfExists()
            have = 0
        }
        if (have < download.size) {
            val request = HttpRequest.newBuilder(URI.create(download.url))
                .header("User-Agent", "Highlights")
                .apply { if (have > 0) header("Range", "bytes=$have-") }
                .GET().build()
            val response = try {
                http.send(request, HttpResponse.BodyHandlers.ofInputStream())
            } catch (e: IOException) {
                throw failure(download, e.message ?: e.toString())
            }
            val append = when (response.statusCode()) {
                206 -> true
                200 -> false.also { have = 0 }
                // Déjà tout reçu (un .part complet dont l'empreinte reste à vérifier).
                416 -> true.also { response.body().close() }
                else -> {
                    response.body().close()
                    throw failure(download, "HTTP ${response.statusCode()}")
                }
            }
            if (response.statusCode() != 416) {
                response.body().use { input -> copy(input, part, append, have, onBytes) }
            }
        }
        onBytes(download.size)
        val sha = sha256(part)
        if (!sha.equals(download.sha256, ignoreCase = true)) {
            part.deleteIfExists()
            throw HighlightsException(Message("error.models.corrupt", "file" to download.url.substringAfterLast('/')))
        }
        if (download.unzip) {
            unzip(part, configDir.resolve(download.target), download.keep)
            part.deleteIfExists()
            part.parent.toFile().delete()
        } else {
            Files.move(part, configDir.resolve(download.target), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    private suspend fun copy(input: InputStream, part: Path, append: Boolean, start: Long, onBytes: (Long) -> Unit) {
        val options = if (append) arrayOf(StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        else arrayOf(StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)
        Files.newOutputStream(part, *options).use { out ->
            val buffer = ByteArray(1 shl 16)
            var written = start
            var reported = 0L
            while (true) {
                // Annulation : le .part reste, le prochain essai reprend là.
                currentCoroutineContext().ensureActive()
                val n = try {
                    input.read(buffer)
                } catch (e: IOException) {
                    throw HighlightsException(Message("error.models.download", "file" to part.name.removeSuffix(".part"), "reason" to (e.message ?: e.toString())))
                }
                if (n < 0) break
                out.write(buffer, 0, n)
                written += n
                if (written - reported >= 1 shl 20) {
                    reported = written
                    onBytes(written)
                }
            }
        }
    }

    private fun unzip(archive: Path, into: Path, keep: (String) -> Boolean) {
        into.createDirectories()
        ZipInputStream(Files.newInputStream(archive)).use { zip ->
            generateSequence { zip.nextEntry }.forEach { entry ->
                // Fichiers de premier niveau seulement (ou du seul dossier de l'archive) : jamais de chemin hors du dossier.
                val name = entry.name.replace('\\', '/').substringAfterLast('/')
                if (entry.isDirectory || name.isEmpty() || !keep(name)) return@forEach
                val target = into.resolve(name)
                val tmp = into.resolve("$name.tmp")
                Files.copy(zip, tmp, StandardCopyOption.REPLACE_EXISTING)
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    private fun failure(download: ModelDownload, reason: String) =
        HighlightsException(Message("error.models.download", "file" to download.url.substringAfterLast('/'), "reason" to reason))

    companion object {
        fun sha256(file: Path): String {
            val digest = MessageDigest.getInstance("SHA-256")
            Files.newInputStream(file).use { input ->
                val buffer = ByteArray(1 shl 20)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        private fun gigabytes(bytes: Long): String = dev.highlights.core.i18n.I18n.decimal(bytes / 1e9, 1)
    }
}
