package dev.highlights.core.model

import dev.highlights.core.i18n.tr
import dev.highlights.core.serialization.SerialDuration
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Manière de monter les meilleurs moments. */
@Serializable
enum class EditStyle {
    /** Les moments bout à bout, tels qu'ils ont été sélectionnés, séparés par un fondu. */
    @SerialName("simple") SIMPLE,

    /**
     * Montage façon vidéo YouTube : temps morts retirés en jump cuts, accroche en ouverture, punch-in sur les réactions,
     * secousses sur les impacts, coupes franches soulignées d'un flash et d'un whoosh entre les moments.
     */
    @SerialName("story") STORY,
}

/**
 * Réglages du montage « story ». Chaque moment est raconté en trois temps : la mise en place (ce qui mène au pic), le
 * pic, la réaction ; tout ce qui ne sert ni l'un ni l'autre (silence, attente, déplacement) est coupé.
 */
@Serializable
data class StorySettings(
    val jumpCuts: JumpCutSettings = JumpCutSettings(),
    val coldOpen: ColdOpenSettings = ColdOpenSettings(),
    val punchIn: PunchInSettings = PunchInSettings(),
    val shake: ShakeSettings = ShakeSettings(),
    val transition: StoryTransition = StoryTransition(),
    val sfx: SfxSettings = SfxSettings(),
    val music: MusicBed = MusicBed(),
    val captions: CaptionSettings = CaptionSettings(),
    val labels: EventLabels = EventLabels(),
    val slowMo: StorySlowMo = StorySlowMo(),
    val scenes: SceneSettings = SceneSettings(),
    /** Fondu au noir (image et son) sur la fin du montage. */
    val fadeOut: SerialDuration = 600.milliseconds,
)

/**
 * Jump cuts : les passages creux d'un moment (ni voix, ni événement, score bas) sont retirés. Il en reste un peu de
 * chaque côté de la coupe ([breath]) pour que la phrase ou l'action ne soit pas tranchée net.
 */
@Serializable
data class JumpCutSettings(
    val enabled: Boolean = true,
    /** Passage creux plus court que ça : gardé, couper ferait sauter l'image pour rien. */
    val minGap: SerialDuration = 1500.milliseconds,
    /** Marge gardée de part et d'autre d'un passage retiré. */
    val breath: SerialDuration = 300.milliseconds,
    /**
     * Score relatif (0..1, rapporté au pic du moment) sous lequel une fenêtre est creuse, si rien d'autre (voix,
     * événement) ne la retient.
     */
    val deadScore: Double = 0.35,
    /** Plan plus court que ça après découpe : fusionné avec son voisin plutôt que de clignoter à l'écran. */
    val minShot: SerialDuration = 600.milliseconds,
    /**
     * Zoom alterné d'un plan à l'autre au sein d'un moment (1 = aucun) : le saut d'image d'un jump cut devient un
     * changement de cadre, comme deux caméras. 1,08 = 8 % plus serré un plan sur deux.
     */
    val alternateZoom: Double = 1.08,
    /** Temps gardé autour d'un événement (kill…) même si la fenêtre est calme. */
    val eventGuard: SerialDuration = 1500.milliseconds,
) {
    init {
        require(deadScore in 0.0..1.0) { "story.jumpCuts.deadScore doit être entre 0 et 1" }
        require(alternateZoom in 1.0..1.5) { "story.jumpCuts.alternateZoom doit être entre 1 et 1,5" }
    }
}

/**
 * Accroche : quelques secondes du meilleur moment ouvrent la vidéo, avant de reprendre dans l'ordre. C'est dans les
 * premières secondes que le spectateur décide de rester.
 */
@Serializable
data class ColdOpenSettings(
    val enabled: Boolean = true,
    /** Durée de l'extrait, centrée un peu avant le pic (la mise en place compte). */
    val length: SerialDuration = 3.seconds,
    /** Part de l'extrait avant le pic. */
    val beforePeak: Double = 0.6,
    /** Moments nécessaires pour qu'une accroche ait un sens (sinon elle répète le seul moment de la vidéo). */
    val minMoments: Int = 2,
) {
    init {
        require(beforePeak in 0.0..1.0) { "story.coldOpen.beforePeak doit être entre 0 et 1" }
        require(minMoments >= 1) { "story.coldOpen.minMoments doit être ≥ 1" }
    }
}

/** Punch-in : l'image se resserre pendant une réaction (rire, cri) et revient à la coupe suivante. */
@Serializable
data class PunchInSettings(
    val enabled: Boolean = true,
    /** 0,15 = 15 % plus serré. */
    val amount: Double = 0.15,
    /** Durée de la montée du zoom : assez courte pour paraître voulue, assez longue pour ne pas sauter. */
    val ramp: SerialDuration = 120.milliseconds,
    /** Types de segments qui déclenchent le punch-in. */
    val on: List<String> = listOf("laughter", "shout"),
    /** Réaction plus courte que ça : pas de punch-in. */
    val minLength: SerialDuration = 500.milliseconds,
) {
    init {
        require(amount in 0.0..0.6) { "story.punchIn.amount doit être entre 0 et 0,6" }
    }
}

/** Secousse de l'image sur les impacts : événements (kills…) et pic de chaque moment. */
@Serializable
data class ShakeSettings(
    val enabled: Boolean = true,
    /** Amplitude, en part de la hauteur de l'image. */
    val amplitude: Double = 0.012,
    val duration: SerialDuration = 350.milliseconds,
    /** Oscillations par seconde. */
    val frequency: Double = 18.0,
    /** Événements qui secouent l'image ; le pic de chaque moment la secoue aussi si [onPeak]. */
    val events: List<String> = listOf("kill"),
    val onPeak: Boolean = true,
) {
    init {
        require(amplitude in 0.0..0.05) { "story.shake.amplitude doit être entre 0 et 0,05" }
    }
}

/** Passage d'un moment au suivant : coupe franche, soulignée d'un flash blanc de quelques images. */
@Serializable
data class StoryTransition(
    val flash: Boolean = true,
    val flashDuration: SerialDuration = 80.milliseconds,
    /** Fondu du son à chaque coupe, jump cuts compris : sans lui, une coupe au milieu d'un son claque. */
    val audioFade: SerialDuration = 15.milliseconds,
)

/**
 * Bruitages : whoosh aux changements de moment, impact sourd sous les secousses. Sans fichier, plusieurs variantes
 * générées par FFmpeg servent à tour de rôle. Avec un dossier ([whooshDir], [impactDir]), chaque bruitage y est pris
 * à son tour, dans un ordre mélangé : l'oreille repère vite un même son répété. [whooshFile] / [impactFile] imposent un
 * seul fichier. Chemins relatifs au dossier de configuration.
 */
@Serializable
data class SfxSettings(
    val enabled: Boolean = true,
    val whooshVolume: Double = 0.35,
    val impactVolume: Double = 0.5,
    val whooshFile: String? = null,
    val impactFile: String? = null,
    val whooshDir: String? = null,
    val impactDir: String? = null,
) {
    init {
        require(whooshVolume in 0.0..2.0 && impactVolume in 0.0..2.0) { "story.sfx : volumes entre 0 et 2" }
    }
}

/**
 * Musique de fond, facultative : baissée sous la voix, et coupée net sur le pic de chaque moment pour laisser la place
 * à l'action (le « drop » du silence), puis relancée en fondu.
 */
@Serializable
data class MusicBed(
    /** Fichier audio ; chemin relatif au dossier de configuration. null = pas de musique. */
    val file: String? = null,
    val volume: Double = 0.25,
    /** Volume sous la voix et les réactions. */
    val underVoice: Double = 0.1,
    /** Silence de la musique sur le pic de chaque moment. */
    val dropOut: Boolean = true,
    val dropLength: SerialDuration = 1500.milliseconds,
) {
    init {
        require(volume in 0.0..2.0 && underVoice in 0.0..2.0) { "story.music : volumes entre 0 et 2" }
    }
}

/**
 * Sous-titres de la voix, transcrite en local par whisper.cpp : quelques mots à la fois, qui apparaissent d'un coup de
 * zoom, en gros, comme dans les vidéos YouTube. Sans modèle, pas de sous-titres. Le programme `whisper-cli` de
 * whisper.cpp est pris quand il est là (vocabulaire du jeu, recherche en faisceau, détection de la voix) ; sinon le
 * filtre `whisper` de FFmpeg, plus rapide (GPU) mais sans aucun de ces réglages.
 */
@Serializable
data class CaptionSettings(
    val enabled: Boolean = true,
    /** Modèle whisper.cpp (ggml) ; chemin relatif au dossier de configuration. */
    val model: String? = null,
    /** Modèles pris dans l'ordre quand [model] n'a pas été téléchargé (large-v3, plus juste, sinon large-v3-turbo). */
    val fallbackModels: List<String> = emptyList(),
    /** Langue parlée ("auto" pour la détecter, au prix d'erreurs sur des extraits courts). */
    val language: String = "fr",
    /** Longueur maximale d'un sous-titre, en caractères : deux à quatre mots, lisibles d'un coup d'œil. */
    val maxChars: Int = 18,
    /** Piste transcrite : la voix du joueur (mic). */
    val role: AudioRole = AudioRole.MIC,
    /**
     * Transcrire le son complet quand la capture n'a pas de piste micro séparée ([role] absent). Sur le son complet,
     * whisper transcrit surtout l'annonceur et les voix du jeu : sur « Valorant- 44 kills » (piste unique), « Enemies
     * spotted », « Spike down, attacker spawned », « One enemy remains », « *Bruit de feu* », et aucune phrase du joueur.
     * - null (défaut, automatique) : seulement là où l'analyse a trouvé la voix du joueur (segments `speech`, `laughter`
     *   ou `shout`, d'un détecteur qui l'isole) ; sans détecteur de ce genre sur une piste unique, pas de sous-titres ;
     * - true : toujours (jeu sans voix, où le son complet est surtout celui du joueur) ;
     * - false : jamais.
     */
    val withoutMic: Boolean? = null,
    /**
     * Répliques du jeu à ne jamais sous-titrer (fragments, comparés sans casse ni accents, mot entier) : annonceur et
     * voix des personnages, que whisper transcrit dès qu'elles passent dans la piste transcrite.
     */
    val ignore: List<String> = emptyList(),
    /** Police des sous-titres et libellés, remplacée par un repli de Windows pour les caractères qu'elle n'a pas (`VideoFonts`). */
    val font: String = "C:/Windows/Fonts/impact.ttf",
    /** Taille du texte, en part de la hauteur de l'image. */
    val size: Double = 0.075,
    /** Position verticale du centre du texte (0 = haut, 1 = bas), en paysage et en vertical. */
    val y: Double = 0.78,
    val verticalY: Double = 0.66,
    /** Apparition « pop » : le texte grossit jusqu'à sa taille en ce temps-là. */
    val pop: SerialDuration = 120.milliseconds,
    val uppercase: Boolean = true,
    /** Transcription sur le GPU quand whisper.cpp le permet. */
    val useGpu: Boolean = true,
    /**
     * Longueur des tranches d'audio transcrites d'un bloc. FFmpeg découpe par défaut en tranches de 3 s, qui coupent les
     * phrases : whisper se trompe de mots et invente du texte aux coupures. 20 s est la valeur que conseille FFmpeg.
     */
    val queue: SerialDuration = 20.seconds,
    /**
     * Mots mis en couleur ([emphasisColor]) : exclamations, jurons, vocabulaire du jeu. Comparés sans casse, sans
     * accents ni ponctuation ; une expression de plusieurs mots (« let's go ») colore tous ses mots.
     */
    val emphasis: List<String> = DEFAULT_EMPHASIS,
    val emphasisColor: String = "0xFFD21F",
    /** Phrase criée (recouvre un segment « shout ») : toute en [shoutColor], plus grosse de [shoutScale]. */
    val shoutColor: String = "0xFF4538",
    val shoutScale: Double = 1.25,
    /**
     * Sous-titrer aussi les coéquipiers quand la capture a leur voix sur une piste à elle (rôle `chat` : Discord,
     * chat de SteelSeries Sonar…), dans la couleur [friendColor].
     */
    val friends: Boolean = true,
    /** Couleur d'un coéquipier dont la voix n'est pas reconnue (sans modèle de voix, ou une seule voix entendue). */
    val friendColor: String = "0x7FD8FF",
    /** Une couleur par coéquipier, reconnu à sa voix sur la piste du chat (une seule piste pour tous les amis). */
    val speakers: SpeakerSettings = SpeakerSettings(),
    /**
     * Sous-titres mot à mot (montage story) : chaque phrase gardée apparaît mot après mot, au moment où il est dit,
     * jamais coupée en morceaux de quelques caractères ni en répliques à tirets de plusieurs personnes. Les mots sont
     * datés par `whisper-cli` (JSON complet, un instant par mot) ; avec le filtre de FFmpeg, répartis sur la phrase.
     * Faux : l'ancien affichage par morceaux de [maxChars] caractères (montage des réactions).
     */
    val wordByWord: Boolean = true,
    /** Choix des répliques à sous-titrer par un modèle de langue local (mot à mot seulement). */
    val pick: CaptionPick = CaptionPick(),
    /**
     * Mots que whisper doit s'attendre à entendre : agents, cartes, armes, annonces du jeu (« Cypher » et pas
     * « Seyfer »). Donnés à `whisper-cli` en amorce (`--prompt`), avec les pseudos des amis (`whisper.names` d'app.yaml).
     * Sans effet avec le filtre de FFmpeg, qui n'a pas d'amorce.
     */
    val vocabulary: List<String> = emptyList(),
    /**
     * Bonne orthographe → formes que whisper écrit à la place (`Cypher: [Seyfer, Sefer]`), corrigées dans le texte quel
     * que soit le moteur : l'amorce ne suffit pas pour les noms qu'il ne connaît pas.
     */
    val spelling: Map<String, List<String>> = emptyMap(),
    /** Largeur de la recherche en faisceau de `whisper-cli` (1 = glouton, comme le filtre de FFmpeg). */
    val beamSize: Int = 5,
    /**
     * Modèle de détection de la voix (Silero, ggml) ; chemin relatif au dossier de configuration. Absent : `whisper-cli`
     * transcrit tout l'extrait. Avec lui, whisper ne lit que la parole : il ne colle plus une phrase entière sur 14 s
     * de silence et rate moins les mots courts dits entre deux tirs.
     */
    val vadModel: String? = "models/ggml-silero-v5.1.2.bin",
    /**
     * Audio lu en plus de chaque côté du moment : une phrase commencée juste avant n'est pas coupée, et whisper a du
     * contexte pour deviner les mots. Mesuré sur une capture VALORANT de 37 s : ±2 s (l'ancien réglage) donnait le texte
     * le moins juste, ±6 s mieux, la capture entière le mieux ; les moments proches d'une capture sont lus d'un bloc.
     */
    val context: SerialDuration = 8.seconds,
    /** Moteur : `auto` = `whisper-cli` s'il est là, sinon le filtre de FFmpeg ; `ffmpeg` = toujours le filtre. */
    val engine: CaptionEngine = CaptionEngine.AUTO,
    /** Programme `whisper-cli` trouvé par le pipeline (`whisper.cli` d'app.yaml, installation, PATH) ; null = absent. */
    @Transient val cli: String? = null,
) {
    init {
        require(beamSize in 1..16) { "story.captions.beamSize doit être entre 1 et 16" }
        require(maxChars in 4..80) { "story.captions.maxChars doit être entre 4 et 80" }
        require(size in 0.02..0.2) { "story.captions.size doit être entre 0,02 et 0,2" }
        require(y in 0.0..1.0 && verticalY in 0.0..1.0) { "story.captions.y doit être entre 0 et 1" }
        require(shoutScale in 1.0..2.0) { "story.captions.shoutScale doit être entre 1 et 2" }
    }

    companion object {
        val DEFAULT_EMPHASIS = listOf(
            "gg", "ace", "clutch", "one tap", "headshot", "let's go", "go go", "oh", "ah", "non", "quoi", "wow", "incroyable",
            "putain", "merde", "bordel", "mort", "tué", "kill", "double", "triple", "spike", "ult", "ulti", "ez", "nice",
        )
    }
}

/**
 * Répliques à sous-titrer : seulement celles qui font rire ou qui comptent (blague, réaction, annonce qui paie, phrase
 * liée à l'action), comme les montages YouTube de VALORANT, pas toute la conversation. Un modèle de langue lit la
 * transcription (micro et chat, avec les kills et les morts) sur la machine, avec llama.cpp : rien n'est envoyé en ligne.
 * Sans programme ou sans modèle, une règle simple choisit (cris, mots forts, phrases dites près d'un kill) ; le choix est
 * gardé en cache, et un modèle en échec n'empêche jamais l'export.
 */
@Serializable
data class CaptionPick(
    val enabled: Boolean = true,
    /** Modèle de langue (GGUF) ; chemin relatif au dossier de configuration. Absent : la règle simple. */
    val model: String? = "models/Qwen2.5-7B-Instruct-Q4_K_M.gguf",
    /** Au plus une réplique sous-titrée par tranche de cette durée de vidéo, en moyenne. */
    val every: SerialDuration = 12.seconds,
    /** Couches du modèle sur la carte graphique (99 = toutes) ; refait sur le processeur seul si ça échoue. */
    val gpuLayers: Int = 99,
    /** Temps laissé au modèle ; au-delà, la règle simple choisit. */
    val timeout: SerialDuration = 3.minutes,
    /**
     * Sous-titrer toutes les répliques, sans choix : la vidéo des réactions (`ReactionVideo` du pipeline) montre une
     * partie pour ce qui s'y dit, chaque phrase compte.
     */
    val all: Boolean = false,
    /** Programme `llama-completion` trouvé par le pipeline (`llama.cli` d'app.yaml, dossier `llama/`, PATH) ; null = absent. */
    @Transient val cli: String? = null,
) {
    init {
        require(every.isPositive()) { "story.captions.pick.every doit être positif" }
        require(gpuLayers >= 0) { "story.captions.pick.gpuLayers doit être positif ou nul" }
    }
}

/**
 * Reconnaissance des voix du chat : chaque phrase d'un coéquipier reçoit l'empreinte de sa voix (modèle ONNX
 * WeSpeaker), les phrases sont regroupées par voix sur toute la vidéo, et chaque ami garde sa couleur du début à la fin
 * (le plus bavard prend la première). Sans modèle : tous les amis dans [CaptionSettings.friendColor].
 */
@Serializable
data class SpeakerSettings(
    val enabled: Boolean = true,
    /** Modèle d'empreinte de la voix (ONNX) ; chemin relatif au dossier de configuration. */
    val model: String? = "models/wespeaker-voxceleb-resnet34-LM.onnx",
    /** Couleurs des amis, du plus bavard au moins bavard. */
    val colors: List<String> = listOf("0x7FD8FF", "0x8CFF7A", "0xFF9BE0", "0xB89CFF"),
    /** Ressemblance (cosinus) en dessous de laquelle deux groupes de phrases sont deux personnes. */
    val threshold: Double = 0.5,
    /** Au plus tant d'amis différents (une équipe de VALORANT : quatre coéquipiers). */
    val maxFriends: Int = 4,
) {
    init {
        require(colors.isNotEmpty()) { "story.captions.speakers.colors ne doit pas être vide" }
        require(threshold in -1.0..1.0) { "story.captions.speakers.threshold doit être entre -1 et 1" }
        require(maxFriends >= 1) { "story.captions.speakers.maxFriends doit être au moins 1" }
    }
}

/** Moteur de transcription des sous-titres. */
@Serializable
enum class CaptionEngine {
    /** `whisper-cli` de whisper.cpp quand il est là (plus juste), sinon le filtre `whisper` de FFmpeg. */
    @SerialName("auto") AUTO,

    /** Toujours le filtre de FFmpeg : plus rapide (GPU), sans vocabulaire ni recherche en faisceau. */
    @SerialName("ffmpeg") FFMPEG,
}

/**
 * Libellés des séries de kills : « DOUBLÉ », « TRIPLÉ »… au kill qui complète la série, en haut de l'image. Des kills
 * espacés de moins de [gap] forment une série, même si le montage en a coupé le début.
 */
@Serializable
data class EventLabels(
    val enabled: Boolean = true,
    val event: String = "kill",
    val gap: SerialDuration = 5.seconds,
    /**
     * Libellé du 2e, 3e… kill d'une série ; le dernier vaut pour les séries plus longues. null = libellés de la langue
     * de l'interface (DOUBLE KILL, TRIPLE KILL, QUADRA KILL, ACE en anglais ; clés `video.streak.*`, `video.ace`).
     */
    val multiKill: List<String>? = null,
    val color: String = "0xFFD21F",
    val duration: SerialDuration = 1100.milliseconds,
    /** Position verticale du centre du libellé, en paysage et en vertical. */
    val y: Double = 0.2,
    val verticalY: Double = 0.3,
    /** Taille, en part de la hauteur de l'image. */
    val size: Double = 0.09,
) {
    /** Libellés à incruster : ceux de la configuration, sinon ceux de la langue de l'interface. */
    val labels: List<String> get() = multiKill ?: listOf(tr("video.streak.2"), tr("video.streak.3"), tr("video.streak.4"), tr("video.ace"))

    init {
        require(y in 0.0..1.0 && verticalY in 0.0..1.0) { "story.labels.y doit être entre 0 et 1" }
        require(size in 0.02..0.25) { "story.labels.size doit être entre 0,02 et 0,25" }
    }
}

/**
 * Ralenti sur le pic des moments forts : le meilleur moment et les séries de kills. Le son du jeu y garde sa vitesse
 * puis s'efface (un tir étiré sonne faux), l'image seule ralentit.
 */
@Serializable
data class StorySlowMo(
    val enabled: Boolean = true,
    /** 0,5 = deux fois plus lent. */
    val factor: Double = 0.5,
    /** Durée source ralentie avant et après le pic. */
    val before: SerialDuration = 250.milliseconds,
    val after: SerialDuration = 600.milliseconds,
    /** Ralentir seulement les moments forts (meilleur moment, séries de kills) ; faux = chaque moment. */
    val onlyStrong: Boolean = true,
) {
    init {
        require(factor in 0.25..1.0) { "story.slowMo.factor doit être entre 0,25 et 1" }
    }
}

/**
 * Scènes : des moments proches d'une même capture racontent une seule histoire (un round de VALORANT, un combat de
 * Wardogs). Ils sont montés d'un seul tenant, sans flash ni whoosh entre eux : ce qui les sépare est retiré en jump cuts
 * s'il est creux, gardé s'il fait avancer l'action. Le rythme dépend du jeu : rounds courts et denses d'un côté,
 * longues parties aux temps morts nombreux de l'autre.
 */
@Serializable
data class SceneSettings(
    /** Moments séparés de moins que ça : une seule scène. Zéro = chaque moment est une scène. */
    val gap: SerialDuration = 12.seconds,
    /** Longueur maximale d'une scène dans la source (avant jump cuts). */
    val maxLength: SerialDuration = 45.seconds,
)
