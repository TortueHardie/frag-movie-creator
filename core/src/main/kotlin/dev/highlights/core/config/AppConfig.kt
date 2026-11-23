package dev.highlights.core.config

import dev.highlights.core.i18n.Message
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.charleskorn.kaml.YamlException
import dev.highlights.core.ConfigException
import dev.highlights.core.ffmpeg.Hwaccel
import dev.highlights.core.model.IntroOutroSettings
import dev.highlights.core.model.ExportPresets
import dev.highlights.core.model.MontageStyles
import dev.highlights.core.model.PlatformProfile
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

@Serializable
data class AppConfig(
    val ffmpeg: FfmpegSettings = FfmpegSettings(),
    /** Chemins relatifs résolus par rapport au dossier du fichier app.yaml. */
    val outputDir: String = "../output",
    val profilesDir: String = "profiles",
    /** Fichiers temporaires. null = %TEMP%\highlights. */
    val workDir: String? = null,
    val analysis: AnalysisSettings = AnalysisSettings(),
    val encoder: EncoderSettings = EncoderSettings(),
    val publish: PublishSettings = PublishSettings(),
    /** Plateformes : ajoutées à celles connues ([PlatformProfile.DEFAULTS]) ou les remplaçant, par identifiant. */
    val platforms: Map<String, PlatformProfile> = emptyMap(),
    /** Cartes d'ouverture et de fin de tous les jeux ; un profil qui a les siennes (`intro:`) les remplace. */
    val intro: IntroOutroSettings? = null,
    /** Styles de montage kills (`--style`, choix en haut de la fenêtre de montage) ; fichier absent : aucun style. */
    val montageStyles: String = "montage-styles.yaml",
    /** Préréglages d'export (`--preset`, puces en haut de la barre d'export et de la fenêtre de montage) ; fichier absent : aucun. */
    val exportPresets: String = "export-presets.yaml",
    /** Transcription des sous-titres par `whisper-cli` (whisper.cpp), commune à tous les jeux. */
    val whisper: WhisperSettings = WhisperSettings(),
    /** Modèle de langue local (llama.cpp) qui choisit les répliques sous-titrées du montage story. */
    val llama: LlamaSettings = LlamaSettings(),
)

@Serializable
data class LlamaSettings(
    /**
     * Programme `llama-completion.exe` de llama.cpp ; chemin relatif au dossier de configuration. null = recherche
     * automatique : `llama/llama-completion.exe` du dossier de configuration, puis le PATH. Introuvable : règle simple.
     */
    val cli: String? = null,
)

@Serializable
data class WhisperSettings(
    /**
     * Programme `whisper-cli.exe` ; chemin relatif au dossier de configuration. null = recherche automatique :
     * `whisper/whisper-cli.exe` du dossier de configuration, puis le PATH. Introuvable : filtre `whisper` de FFmpeg.
     */
    val cli: String? = null,
    /**
     * Pseudos des amis avec qui on joue, ajoutés au vocabulaire de chaque jeu : whisper les écrit alors comme il faut
     * au lieu d'inventer un mot qui sonne pareil.
     */
    val names: List<String> = emptyList(),
)

@Serializable
data class FfmpegSettings(
    /** null = recherche automatique (PATH, installation livrée, winget). */
    val ffmpegPath: String? = null,
    val ffprobePath: String? = null,
    /**
     * Décodage matériel des sources (`-hwaccel`). « auto » laisse FFmpeg prendre ce que la machine sait faire et
     * retomber en logiciel : c'est le réglage qui marche sur n'importe quelle carte. « none » force le logiciel ;
     * un nom précis (d3d11va, qsv, cuda…) est possible, avec repli logiciel si le rendu échoue.
     */
    val hwaccelDecode: String? = Hwaccel.AUTO,
)

@Serializable
data class AnalysisSettings(
    /** Nombre de détecteurs exécutés en parallèle. */
    val parallelism: Int = 2,
    /** Si un détecteur échoue, continuer avec les autres signaux plutôt que d'abandonner. */
    val continueOnDetectorError: Boolean = true,
) {
    init {
        require(parallelism >= 1) { "analysis.parallelism doit être ≥ 1" }
    }
}

@Serializable
data class EncoderSettings(
    /**
     * Encodeurs essayés dans l'ordre : AMD, NVIDIA, Intel, Apple, puis le logiciel. Chacun est validé par un vrai
     * encodage avant d'être retenu, donc la liste couvre toutes les machines sans rien avoir à régler.
     */
    val preference: List<String> = listOf("h264_amf", "h264_nvenc", "h264_qsv", "h264_videotoolbox", "libx264"),
    /** Remplace les arguments vidéo par défaut d'un encodeur, ex. h264_amf: ["-c:v", "h264_amf", "-rc", "cqp", …]. */
    val videoArgs: Map<String, List<String>> = emptyMap(),
    val audioBitrate: String = "192k",
)

/** Configuration chargée et dossier de référence pour résoudre les chemins relatifs. */
data class LoadedConfig(val app: AppConfig, val baseDir: Path, val source: Path?) {
    /** Chemin relatif au dossier de config ; « ~/ » désigne le dossier de l'utilisateur. */
    fun resolve(path: String): Path =
        if (path == "~" || path.startsWith("~/") || path.startsWith("~\\")) {
            Path(System.getProperty("user.home"), path.drop(1).trimStart('/', '\\')).normalize()
        } else {
            baseDir.resolve(path).normalize()
        }

    val outputDir: Path get() = resolve(app.outputDir)
    val profilesDir: Path get() = resolve(app.profilesDir)
    val workDir: Path get() = app.workDir?.let(::resolve) ?: Path(System.getProperty("java.io.tmpdir"), "highlights")

    /** Plateformes connues, surchargées par celles d'app.yaml. */
    val platforms: Map<String, PlatformProfile> get() = PlatformProfile.DEFAULTS + app.platforms

    /** Styles de montage du fichier [AppConfig.montageStyles], relus à chaque appel ; fichier absent : aucun. */
    fun loadMontageStyles(): MontageStyles =
        resolve(app.montageStyles).takeIf { it.isRegularFile() }?.let { ConfigYaml.decodeFile(it, MontageStyles.serializer()) } ?: MontageStyles.NONE

    /** Préréglages d'export du fichier [AppConfig.exportPresets], relus à chaque appel ; fichier absent : aucun. */
    fun loadExportPresets(): ExportPresets =
        resolve(app.exportPresets).takeIf { it.isRegularFile() }?.let { ConfigYaml.decodeFile(it, ExportPresets.serializer()) } ?: ExportPresets.NONE
}

object ConfigYaml {
    val yaml = Yaml(configuration = YamlConfiguration(strictMode = true))

    fun <T> decodeFile(file: Path, deserializer: DeserializationStrategy<T>): T {
        val text = try {
            file.readText().removePrefix("﻿")
        } catch (e: Exception) {
            throw ConfigException(Message("error.config.read", "file" to file, "detail" to e.message), e)
        }
        return try {
            yaml.decodeFromString(deserializer, text)
        } catch (e: YamlException) {
            throw ConfigException(Message("error.config.yamlAt", "file" to file, "line" to e.line.toString(), "column" to e.column.toString(), "detail" to e.message), e)
        } catch (e: SerializationException) {
            throw ConfigException(Message("error.config.invalid", "file" to file, "detail" to e.message), e)
        } catch (e: IllegalArgumentException) {
            throw ConfigException(Message("error.config.invalid", "file" to file, "detail" to e.message), e)
        }
    }

    fun load(file: Path): LoadedConfig {
        if (!file.isRegularFile()) throw ConfigException(Message("error.config.notFound", "file" to file))
        val abs = file.toAbsolutePath().normalize()
        return LoadedConfig(decodeFile(abs, AppConfig.serializer()), abs.parent, abs)
    }
}
