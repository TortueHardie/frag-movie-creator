package dev.highlights.pipeline

import dev.highlights.core.i18n.Message
import dev.highlights.core.InputException
import dev.highlights.core.model.CardAnimation
import dev.highlights.core.model.ClipOrder
import dev.highlights.core.model.EditSettings
import dev.highlights.core.model.EditStyle
import dev.highlights.core.model.Highlight
import dev.highlights.core.model.IntroOutroSettings
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.model.ReactionMontage
import dev.highlights.core.model.TimeRange
import dev.highlights.core.model.TimelineSegment
import dev.highlights.core.model.WebcamChoice
import dev.highlights.core.session.Session
import dev.highlights.editing.DefaultEditPlanner
import dev.highlights.editing.story.StoryPlanner
import dev.highlights.montage.Reaction
import dev.highlights.montage.ReactionKind
import dev.highlights.montage.Reactions
import dev.highlights.montage.SessionReactions
import dev.highlights.montage.ThumbnailMoment
import dev.highlights.montage.ThumbnailStyle
import dev.highlights.export.ReportCaption
import kotlin.math.roundToLong
import java.nio.file.Path
import kotlin.math.absoluteValue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Forme de la vidéo des réactions. */
enum class ReactionCut {
    /** Les réactions choisies, chacune avec ce qui la provoque, bout à bout. */
    BEST_OF,

    /** La partie entière, temps morts coupés : ce qui se dit et ce qui se passe restent. */
    FULL,
}

/**
 * Options de la vidéo des réactions ([HighlightPipeline.reactionVideo]) ; null = réglage du profil.
 * [pick] : réactions gardées (début de chaque réaction, par capture, à [MomentPick.TOLERANCE] près) ; null = toutes.
 */
data class ReactionVideoOptions(
    val cut: ReactionCut = ReactionCut.BEST_OF,
    val pick: MomentPick? = null,
    /** false : aucun écart minimal entre deux réactions ([ReactionMontage.spacing] à 0). */
    val spacing: Boolean = true,
    /** Musique de fond, facultative : sans elle, le son de la partie seul. */
    val music: Path? = null,
    val formats: List<OutputFormat>? = null,
    val platform: String? = null,
    /** Durée maximale du best-of : les réactions les moins fortes sortent jusqu'à ce qu'il tienne. */
    val maxDuration: Duration? = null,
    val outputDir: Path? = null,
    val thumbnail: ThumbnailStyle? = null,
    val intro: Boolean? = null,
    val introSettings: IntroOutroSettings? = null,
    val introAnimation: CardAnimation? = null,
    val webcam: WebcamChoice? = null,
    val webcamOffset: Duration? = null,
)

/** Ce que donnera la vidéo des réactions : sa durée, ses moments, ses plans, et le temps retiré par les coupes. */
data class ReactionVideoPlan(val duration: Duration, val moments: Int, val shots: Int, val removed: Duration)

/**
 * Vidéo des réactions (choix du joueur, 01/12) : un vrai montage de la partie, pas un montage calé sur une musique.
 * Rendue par l'export « story » ([EditStyle.STORY]) : jump cuts dans les temps morts, sous-titres de tout ce qui se dit
 * ([dev.highlights.core.model.CaptionPick.all]), musique de fond seulement si on en choisit une, et aucun effet à
 * l'écran : ni accroche, ni punch-in, ni secousse, ni flash, ni bruitage, ni libellé, ni ralenti, ni cadrage alterné.
 * Avant, le montage kills le rendait : musique obligatoire, chaque réaction calée sur un temps.
 */
object ReactionVideo {
    /** Morceau de partie (entre deux passages hors jeu) trop court pour être montré seul. */
    val MIN_PIECE = 5.seconds

    /** Réglages de l'export : ceux du profil, effets coupés, toutes les répliques sous-titrées, [music] ou rien. */
    fun settings(edit: EditSettings, cut: ReactionCut, music: Path?): EditSettings {
        val story = edit.story
        val jumps = story.jumpCuts.copy(enabled = true, alternateZoom = 1.0).let {
            // Partie entière : on ne coupe que les vrais creux (achat, attente, déplacement silencieux), avec de quoi
            // garder le contexte autour d'un kill ou d'une mort ; une coupe toutes les deux secondes fatiguerait.
            if (cut == ReactionCut.FULL) it.copy(minGap = maxOf(it.minGap, 3.seconds), breath = maxOf(it.breath, 500.milliseconds), eventGuard = maxOf(it.eventGuard, 3.seconds), minShot = maxOf(it.minShot, 1500.milliseconds)) else it
        }
        return edit.copy(
            style = EditStyle.STORY,
            order = ClipOrder.CHRONOLOGICAL,
            story = story.copy(
                jumpCuts = jumps,
                coldOpen = story.coldOpen.copy(enabled = false),
                punchIn = story.punchIn.copy(enabled = false),
                shake = story.shake.copy(enabled = false),
                transition = story.transition.copy(flash = false),
                sfx = story.sfx.copy(enabled = false),
                labels = story.labels.copy(enabled = false),
                slowMo = story.slowMo.copy(enabled = false),
                music = story.music.copy(file = music?.toAbsolutePath()?.toString(), dropOut = false),
                captions = story.captions.copy(enabled = true, pick = story.captions.pick.copy(all = true)),
            ),
        )
    }

    /**
     * Réactions dans la chronologie, comme [Reactions.annotate], sauf qu'un éclat de voix ([ReactionKind.VOICE]) y reste
     * de la parole (`speech`) : en segment `shout`, chaque phrase d'une réaction sortait en rouge, plus grosse (style
     * « cri » des sous-titres), et une vidéo faite de réactions n'avait presque plus que du rouge (best-of du 29/11 :
     * « on peut faire un A ou B à prix si vous voulez » en rouge). Rires et cris reconnus par YAMNet gardent leur sorte.
     */
    fun annotate(session: Session, reactions: List<Reaction>, settings: ReactionMontage): Session {
        val marked = Reactions.annotate(session, reactions, settings)
        val voices = reactions.filter { it.kind == ReactionKind.VOICE }.map { it.range }.toSet()
        val segments = marked.timeline.segments.map { s ->
            if (s.detectorId == Reactions.DETECTOR && s.range in voices) s.copy(kind = "speech") else s
        }
        return marked.copy(timeline = marked.timeline.copy(segments = segments))
    }

    /** Partie annotée de la voix du joueur ([dev.highlights.montage.MicLevels.voice]) : segments `speech` que les jump cuts gardent. */
    fun withVoice(session: Session, voice: List<TimeRange>): Session {
        if (voice.isEmpty()) return session
        val t = session.timeline
        val segments = (t.segments + voice.map { TimelineSegment(it, "speech", 1.0, VOICE_DETECTOR) }).sortedBy { it.range.start }
        return session.copy(timeline = t.copy(segments = segments))
    }

    /**
     * Best-of : chaque réaction gardée devient un moment, de [ReactionMontage.preRoll] avant elle (ce qui la provoque)
     * à [ReactionMontage.postRoll] après sa fin. Des réactions proches font une seule scène (`story.scenes`), le creux
     * qui les sépare part en jump cut.
     */
    fun bestOf(found: List<SessionReactions>, pick: MomentPick?, settings: ReactionMontage): List<Session> {
        val all = found.flatMap { it.reactions }
        val max = all.maxOfOrNull { it.strength }?.takeIf { it > 0 } ?: 1.0
        var n = 0
        return found.map { s ->
            val media = s.session.media
            val wanted = pick?.kills?.get(media.path.toAbsolutePath().normalize())
            val kept = s.reactions.filter { r -> pick == null || wanted.orEmpty().any { (it - r.range.start).absoluteValue <= MomentPick.TOLERANCE } }
            val highlights = kept.map { r ->
                val start = (r.range.start - settings.preRoll).coerceAtLeast(Duration.ZERO)
                val end = (maxOf(r.range.end, r.range.start) + settings.postRoll).coerceAtMost(media.duration)
                Highlight(
                    id = "r%03d".format(++n), source = media.path, range = TimeRange(start, end), peak = r.peak.coerceIn(start, end),
                    score = r.strength / max, events = r.cause?.let { mapOf(it to 1) }.orEmpty(),
                )
            }
            s.session.copy(highlights = highlights)
        }.filter { it.highlights.isNotEmpty() }
    }

    /**
     * Partie entière : un moment par passage de jeu, entre les passages hors jeu (menus, chargement, replay : fenêtres
     * exclues par un détecteur `gate`), du premier événement du jeu ([EDGE] avant) au dernier ([EDGE] après) : la
     * sélection d'agent et l'écran de fin partent. Les jump cuts retirent ensuite les creux de chacun ; seuls la voix
     * et les événements de [keep] (kills, morts, réactions…) les retiennent. Mesuré sur la partie VALORANT du 29/11
     * (29 min de jeu) : avec tous les événements, les 461 tirs entendus gardaient 27 min 20 ; avec ceux-là, 24 min 50,
     * le joueur parlant la moitié du temps (sans la voix : 12 min).
     */
    fun full(session: Session, keep: Set<String>): Session {
        val t = session.timeline
        val game = t.events.filter { it.detectorId != dev.highlights.montage.Reactions.DETECTOR }.map { it.at }
        val bounds = if (game.isEmpty()) TimeRange(Duration.ZERO, session.media.duration)
        else TimeRange((game.min() - EDGE).coerceAtLeast(Duration.ZERO), (game.max() + EDGE).coerceAtMost(session.media.duration))
        val pieces = subtract(bounds, t.excluded).filter { it.length >= MIN_PIECE }
        val top = t.total.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        val highlights = pieces.mapIndexed { i, piece ->
            val windows = (0 until t.grid.count).filter { t.grid.centerOf(it) in piece }
            val best = windows.maxByOrNull { t.total[it] }
            Highlight(
                id = "p%03d".format(i + 1), source = session.media.path, range = piece,
                peak = best?.let { t.grid.centerOf(it) } ?: (piece.start + piece.length / 2), score = (best?.let { t.total[it] } ?: 0.0) / top,
            )
        }
        return session.copy(highlights = highlights, timeline = t.copy(events = t.events.filter { it.kind in keep }))
    }

    /** Marge gardée avant le premier et après le dernier événement de la partie entière. */
    val EDGE = 10.seconds

    /**
     * Best-of ramené sous [max] : la réaction la moins forte sort tant que le montage planifié (sans rendu) dépasse.
     * Il en reste toujours une : l'export dira si même celle-là est trop longue.
     */
    fun fit(sessions: List<Session>, settings: EditSettings, max: Duration): List<Session> {
        var current = sessions
        fun duration(s: List<Session>) = StoryPlanner.plan(DefaultEditPlanner.plan(s, settings), s).outputDuration
        while (current.sumOf { it.highlights.size } > 1 && duration(current) > max) {
            val weakest = current.flatMap { it.highlights }.minBy { it.score }
            current = current.map { s -> s.copy(highlights = s.highlights - weakest) }.filter { it.highlights.isNotEmpty() }
        }
        return current
    }

    /**
     * Moments de la miniature : les réactions les plus fortes montrées dans la vidéo, avec ce que le joueur y dit (sa
     * phrase la plus proche du sommet de la réaction, à une seconde près de ses bords), en texte. Seules comptent les
     * réactions dont une phrase est dans le rapport : celui-ci ne liste que ce qui passe à l'écran. La miniature
     * d'avant (choisie par les kills) tombait, sans kill dans la vidéo, sur une image calme sans texte (partie du 29/11).
     */
    fun thumbnailMoments(reactions: List<Pair<Path, Reaction>>, lines: List<ReportCaption>, count: Int = THUMBNAIL_CONTENDERS): List<ThumbnailMoment> {
        val mine = lines.filter { it.who == "ME" && it.source != null && it.sourceSeconds != null }
        return reactions.sortedByDescending { it.second.strength }.mapNotNull { (path, r) ->
            val near = mine.filter { l ->
                Path.of(l.source!!) == path && (l.sourceSeconds!! * 1000).roundToLong().milliseconds in (r.range.start - 1.seconds)..(r.range.end + 1.seconds)
            }.minByOrNull { l -> ((l.sourceSeconds!! * 1000).roundToLong().milliseconds - r.peak).absoluteValue } ?: return@mapNotNull null
            ThumbnailMoment(path, r.peak, 0, text = shortLine(near.text))
        }.take(count)
    }

    /** Phrase de la miniature : en capitales, sans ponctuation finale, au plus [THUMBNAIL_WORDS] mots (« … » si coupée). */
    fun shortLine(text: String): String {
        val words = text.trim().trimEnd('.', ',', ';', ':', '…').split(Regex("\\s+")).filter { it.isNotEmpty() }
        val kept = words.take(THUMBNAIL_WORDS).joinToString(" ")
        return (if (words.size > THUMBNAIL_WORDS) "$kept…" else kept).uppercase()
    }

    private const val THUMBNAIL_CONTENDERS = 2
    private const val THUMBNAIL_WORDS = 5

    /**
     * Volumes de la musique (sans voix, sous la voix) qui la posent [MUSIC_BELOW_VOICE] LU sous la voix du joueur, et
     * [UNDER_VOICE_DB] dB plus bas pendant qu'il parle, quel que soit le mastering du morceau. Les volumes fixes du style
     * story (0,25 et 0,1) mettaient la musique 6 LU au-dessus de la voix entre les phrases, 2 LU sous elle pendant
     * (partie du 29/11 : BACK2BACK à −3,9 LUFS, micro à −22,3, jeu à −13,1) : « bien trop forte pour une vidéo de
     * réactions » (le joueur, 01/12).
     */
    fun musicVolumes(musicLufs: Double, voiceLufs: Double): Pair<Double, Double> {
        val base = Math.pow(10.0, (voiceLufs - MUSIC_BELOW_VOICE - musicLufs) / 20).coerceIn(MIN_MUSIC, 1.0)
        return base to base * Math.pow(10.0, -UNDER_VOICE_DB / 20)
    }

    /** Musique sous la voix du joueur quand il se tait, en LU. */
    const val MUSIC_BELOW_VOICE = 12.0

    /** Baisse de plus pendant qu'il parle, en dB. */
    const val UNDER_VOICE_DB = 8.0

    private const val MIN_MUSIC = 0.003

    /** Partie trop courte ou entièrement hors jeu : rien à monter. */
    fun requireMoments(sessions: List<Session>) {
        if (sessions.none { it.highlights.isNotEmpty() }) throw InputException(Message("error.montage.noReactions"))
    }

    /** Réactions sans l'écart minimal si le joueur l'a coupé. */
    fun spacing(settings: ReactionMontage, keep: Boolean): ReactionMontage = if (keep) settings else settings.copy(spacing = Duration.ZERO)

    private const val VOICE_DETECTOR = "mic-voice"

    private fun subtract(range: TimeRange, holes: List<TimeRange>): List<TimeRange> {
        var pieces = listOf(range)
        for (h in holes.sortedBy { it.start }) {
            pieces = pieces.flatMap { p ->
                if (h.end <= p.start || h.start >= p.end) listOf(p) else listOfNotNull(
                    if (h.start > p.start) TimeRange(p.start, h.start) else null,
                    if (h.end < p.end) TimeRange(h.end, p.end) else null,
                )
            }
        }
        return pieces
    }
}
