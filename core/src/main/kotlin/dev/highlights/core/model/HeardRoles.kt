package dev.highlights.core.model

import kotlin.math.max
import kotlin.time.Duration

/**
 * Retrouve à l'écoute quelle piste porte le jeu, le micro et le chat, passage par passage, quand les noms des pistes ne
 * sont pas fiables.
 *
 * Mesuré le 29/12/2026 sur 18 captures de FTHRClips + SteelSeries Sonar (une piste par appareil, « Gaming », « Chat »,
 * « SteelSeries Sonar - Microphone ») : les noms sont permutés dans onze captures VALORANT sur quinze à plusieurs pistes,
 * et les pistes échangent leur contenu en cours d'enregistrement. Ce qui ne ment pas, c'est le son :
 * - le jeu est en vraie stéréo (côtés à −7…−20 dB du milieu), les voix en mono (sous −45 dB) ;
 * - le micro n'est jamais tout à fait muet : entre deux phrases il garde un résidu à −108…−125 dB ;
 * - le chat vient d'une application : quand personne ne parle, zéro numérique exact.
 *
 * Contrôlé par la voix elle-même (empreintes WeSpeaker, référence prise dans une capture aux noms justes) : aucun des
 * passages donnés au chat ne ressemble au joueur, et micro et chat sont séparés à 0,96 (aire sous la courbe), contre 0,39
 * d'après les noms.
 *
 * Rien n'est supposé des autres enregistreurs ([doubtful]) : un micro d'OBS derrière un « noise gate » tombe lui aussi à
 * zéro, et passerait pour le chat.
 */
object HeardRoles {
    /** Ce qu'un passage montre d'une piste. */
    enum class Cue {
        /** Vraie stéréo : le jeu. */
        STEREO,

        /** Se tait en gardant un résidu : le micro. */
        RESIDUE,

        /** Se tait à zéro : le chat. */
        ZERO,

        /** Parle en mono sans s'arrêter : une voix, on ne sait pas laquelle. */
        VOICE,

        /** Rien de net. */
        UNKNOWN,
    }

    const val RATE = 32_000

    /** Tranche de 20 ms. */
    private const val FRAME = RATE / 50

    /** Tranches réunies pour juger la largeur stéréo (120 ms). */
    private const val BLOCK = 6

    /** Énergie moyenne sous laquelle un bloc ne s'entend pas (−54 dBFS). */
    private const val AUDIBLE = 4e-6

    /** Côté / milieu (énergies) d'un bloc en vraie stéréo : −25 dB, entre le jeu et les voix. */
    private const val STEREO = 0.003

    /** Part des blocs sonores en stéréo d'une piste du jeu ; en dessous de [MONO_SHARE], c'est une voix. */
    private const val STEREO_SHARE = 0.2
    private const val MONO_SHARE = 0.05

    /** Une piste se tait sous −80 dBFS ; sous −140 dBFS, c'est le zéro numérique. */
    private const val QUIET = 1e-8
    private const val DIGITAL_ZERO = 1e-14

    /** Part de silence qu'il faut dans un passage pour en juger la nature. */
    private const val MIN_QUIET = 0.05

    /** Rôles qui s'échangent. */
    private val VOICED = listOf(AudioRole.GAME, AudioRole.MIC, AudioRole.CHAT)

    /**
     * Preuves nettes qu'il faut pour contredire les noms, ou pour croire à un échange : un passage isolé (une musique
     * stéréo jouée dans Discord) n'y suffit pas.
     */
    private const val CHANGE = 3.0

    /**
     * Rôle que son nom donne à chaque piste de [streams], quand ces noms sont de ceux qui se trompent : des appareils de
     * SteelSeries Sonar, un rôle différent par piste. Null pour toute autre capture : ses noms font foi.
     */
    fun doubtful(streams: List<AudioStream>): List<AudioRole>? {
        if (streams.size !in 2..VOICED.size || streams.none { it.title?.contains("sonar", ignoreCase = true) == true }) return null
        if (streams.any { it.source == AudioSourceKind.SYSTEM || it.source == AudioSourceKind.APPLICATION }) return null
        return streams.map { AudioTracks.roleOfTitle(it.title) ?: return null }.takeIf { it.distinct().size == it.size && it.all { r -> r in VOICED } }
    }

    /** Indices de chaque piste d'un passage : [samples], [count] pistes stéréo entrelacées à [RATE]. */
    fun cues(samples: FloatArray, count: Int): List<Cue> {
        val step = count * 2
        val frames = samples.size / step / FRAME
        return List(count) { k ->
            val mid = DoubleArray(frames)
            val side = DoubleArray(frames)
            for (f in 0 until frames) {
                for (j in 0 until FRAME) {
                    val at = (f * FRAME + j) * step + k * 2
                    val m = (samples[at] + samples[at + 1]) / 2.0
                    val s = (samples[at] - samples[at + 1]) / 2.0
                    mid[f] += m * m / FRAME
                    side[f] += s * s / FRAME
                }
            }
            var audible = 0
            var stereo = 0
            for (b in 0 until frames / BLOCK) {
                val range = b * BLOCK until (b + 1) * BLOCK
                val m = range.sumOf { mid[it] } / BLOCK
                val s = range.sumOf { side[it] } / BLOCK
                if (m + s <= AUDIBLE) continue
                audible++
                if (s > m * STEREO) stereo++
            }
            val zero = (0 until frames).count { mid[it] + side[it] < DIGITAL_ZERO }
            val residue = (0 until frames).count { mid[it] + side[it] in DIGITAL_ZERO..QUIET }
            val quiet = zero + residue
            when {
                audible >= 2 && stereo >= audible * STEREO_SHARE -> Cue.STEREO
                quiet > 0 && quiet >= frames * MIN_QUIET && residue > quiet * 0.9 -> Cue.RESIDUE
                quiet > 0 && quiet >= frames * MIN_QUIET && residue < quiet * 0.5 -> Cue.ZERO
                quiet < frames * MIN_QUIET && audible >= 2 && stereo < audible * MONO_SHARE -> Cue.VOICE
                else -> Cue.UNKNOWN
            }
        }
    }

    private fun weight(role: AudioRole, cue: Cue): Double = when (cue) {
        Cue.STEREO -> if (role == AudioRole.GAME) 1.0 else -1.0
        Cue.RESIDUE -> when (role) { AudioRole.MIC -> 1.0; AudioRole.CHAT -> -1.0; else -> 0.0 }
        Cue.ZERO -> when (role) { AudioRole.CHAT -> 1.0; AudioRole.MIC -> -1.0; else -> 0.0 }
        Cue.VOICE -> if (role == AudioRole.GAME) -0.5 else 0.0
        Cue.UNKNOWN -> 0.0
    }

    /** Accord d'un passage ([cues], par piste) avec une disposition ([roles], par piste). */
    fun fit(roles: List<AudioRole>, cues: List<Cue>): Double = roles.indices.sumOf { weight(roles[it], cues[it]) }

    /**
     * Disposition la plus plausible de chaque passage : une permutation des rôles nommés ([named]), au meilleur accord sur
     * toute la capture, chaque échange coûtant [CHANGE] ainsi que le fait de partir d'autre chose que les noms (Viterbi).
     */
    fun decode(named: List<AudioRole>, passages: List<List<Cue>>): List<List<AudioRole>> {
        if (passages.isEmpty()) return emptyList()
        val states = permutations(named)
        var score = DoubleArray(states.size) { (if (states[it] == named) 0.0 else -CHANGE) + fit(states[it], passages[0]) }
        val from = ArrayList<IntArray>()
        for (cues in passages.drop(1)) {
            val best = score.indices.maxByOrNull { score[it] }!!
            val changed = score[best] - CHANGE
            from += IntArray(states.size) { if (score[it] >= changed) it else best }
            score = DoubleArray(states.size) { max(score[it], changed) + fit(states[it], cues) }
        }
        var state = score.indices.maxByOrNull { score[it] }!!
        val path = ArrayList<List<AudioRole>>()
        path += states[state]
        for (step in from.asReversed()) { state = step[state]; path += states[state] }
        return path.asReversed()
    }

    private fun permutations(roles: List<AudioRole>): List<List<AudioRole>> =
        if (roles.size <= 1) listOf(roles) else roles.flatMap { r -> permutations(roles - r).map { listOf(r) + it } }

    /**
     * Rôles de chaque piste pendant la capture, à partir des dispositions successives ([layouts] : début, rôles par
     * piste) ; vide si les noms ([named]) sont justes d'un bout à l'autre, qui restent alors seuls à décider.
     */
    fun spans(named: List<AudioRole>, layouts: List<Pair<Duration, List<AudioRole>>>, duration: Duration): List<List<RoleSpan>> {
        if (layouts.all { it.second == named }) return named.map { emptyList() }
        return named.indices.map { k ->
            val out = ArrayList<RoleSpan>()
            layouts.forEachIndexed { i, (start, roles) ->
                val end = layouts.getOrNull(i + 1)?.first ?: duration
                val last = out.lastOrNull()
                if (last?.role == roles[k]) out[out.lastIndex] = RoleSpan(TimeRange(last.range.start, end), last.role) else out += RoleSpan(TimeRange(start, end), roles[k])
            }
            out
        }
    }
}
