package dev.highlights.montage

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.ffmpeg.StdoutHandler
import dev.highlights.core.i18n.Message
import dev.highlights.core.model.AudioLayout
import dev.highlights.core.model.AudioRole
import dev.highlights.core.model.AudioTracks
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.TimeRange
import dev.highlights.core.serialization.Durations
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.pow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val log = KotlinLogging.logger {}

/**
 * Son du jeu de chaque plan d'un montage sans les voix ([GameSound]) : pistes à garder et volume ([gains], 1 : tel quel) par
 * plan, et ce qui n'a pas pu l'être.
 */
data class GameTracks(val byClip: List<List<Int>>, val gains: List<Double> = byClip.map { 1.0 }, val notices: List<Message> = emptyList())

/**
 * Montage sans les voix ([dev.highlights.core.model.MontageAudio.muteVoices]) : la piste du jeu de chaque plan, seule.
 *
 * Le nom des pistes ne suffit pas. Mesuré le 29/12 sur les parties VALORANT de FTHRClips (jeu, chat et micro de Sonar) :
 * la piste qui monte aux kills (+10 dB) s'appelle « Gaming », « Chat » ou « Microphone » selon la partie, et change même
 * de piste en cours d'enregistrement (13/12 22:07 : « Gaming » pendant 20 min, puis « Chat »). Le son du jeu est en
 * vraie stéréo (côté à −7…−11 dB du milieu), les voix en mono (sous −50 dB) : on écoute donc autour de chaque plan et on
 * garde la piste stéréo. Se fier au nom aurait coupé le jeu et gardé les voix dans une partie sur deux.
 *
 * Seul, ce jeu est trop faible : ses tirs culminent vers −30 dB dans ces parties (le joueur le baisse pour entendre ses
 * coéquipiers), contre −7 dB pour la musique, et on n'entendait plus qu'elle. Il est donc remonté, d'un même gain sur toute
 * la capture pour garder ses nuances ([gain]).
 */
class GameSound(private val ffmpeg: FfmpegService) {
    suspend fun pick(plan: MontagePlan, layout: AudioLayout): GameTracks {
        val gate = Semaphore(PARALLELISM)
        val choices = coroutineScope {
            plan.clips.map { clip ->
                async {
                    val media = clip.group.media
                    known(media, layout) ?: gate.withPermit { heard(media, layout, TimeRange(clip.start, clip.end)) }
                }
            }.awaitAll()
        }
        val byMedia = plan.clips.indices.groupBy { plan.clips[it].group.media.path }
        // Un plan calme n'a pas de son du jeu à lui : une capture n'en a pas du tout quand aucun de ses plans n'en a.
        val without = byMedia.filterValues { clips -> clips.all { choices[it].tracks.isEmpty() } }.keys
        val mixed = byMedia.filterValues { clips -> clips.any { choices[it].mixed } }.keys
        val gains = byMedia.mapValues { (_, clips) -> gain(clips.mapNotNull { choices[it].peak }) }
        log.info { "Montage sans les voix : pistes ${choices.map { it.tracks }}, volume du jeu ${gains.map { (path, g) -> "${path.fileName} ×${String.format(java.util.Locale.ROOT, "%.1f", g)}" }}, voix mêlées au jeu dans ${mixed.size} capture(s), pas de son du jeu dans ${without.size}" }
        return GameTracks(
            choices.map { it.tracks },
            plan.clips.map { gains.getValue(it.group.media.path) },
            listOfNotNull(
                Message("notice.montage.voicesMixed").takeIf { mixed.isNotEmpty() },
                Message("notice.montage.noGameSound").takeIf { without.isNotEmpty() },
            ),
        )
    }

    private suspend fun heard(media: MediaInfo, layout: AudioLayout, clip: TimeRange): Choice {
        val start = (clip.start - MARGIN).coerceAtLeast(Duration.ZERO)
        val length = (minOf(clip.end + MARGIN, media.duration) - start).coerceAtMost(MAX_LENGTH)
        val tracks = AudioTracks.of(media.audio, layout)
        val samples: FloatArray
        val widths = try {
            samples = read(media, start, length)
            widths(samples, media.audio.size)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            log.warn { "Écoute des pistes de ${media.path.fileName} à $start impossible, jeu d'après son nom : ${e.message}" }
            return Choice(listOfNotNull(tracks.indexOf(AudioRole.GAME, clip.start)))
        }
        val chosen = choose(widths, tracks.indexOf(AudioRole.GAME, (clip.start + clip.end) / 2)) ?: return Choice(emptyList())
        val index = media.audio[chosen].audioIndex
        // Mix d'un enregistreur qui n'isole que le micro : la piste gardée contient les autres.
        return Choice(listOf(index), mixed = tracks.hasPremix && index in tracks.mixIndices(), peak = peak(samples, media.audio.size, chosen))
    }

    /** Toutes les pistes au même instant, en stéréo entrelacée. */
    private suspend fun read(media: MediaInfo, start: Duration, length: Duration): FloatArray {
        val count = media.audio.size
        val chains = media.audio.withIndex().joinToString(";") { (i, s) -> "[0:a:${s.audioIndex}]aresample=$RATE,aformat=sample_fmts=flt:channel_layouts=stereo[s$i]" }
        val merge = (0 until count).joinToString("") { "[s$it]" } + "amerge=inputs=$count[out]"
        var samples = FloatArray(0)
        ffmpeg.run(
            FfmpegCommand(
                listOf(
                    "-ss", Durations.ffmpegSecondsPrecise(start), "-t", Durations.ffmpegSeconds(length), "-i", media.path.toString(),
                    "-filter_complex", "$chains;$merge", "-map", "[out]", "-vn", "-f", "f32le", "-acodec", "pcm_f32le", "pipe:1",
                ),
                "recherche de la piste du jeu",
            ),
            StdoutHandler.Binary { input ->
                val bytes = input.readAllBytes()
                samples = FloatArray(bytes.size / 4).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
            },
        )
        return samples
    }

    /** Pistes gardées pour un plan ; [mixed] : la voix y est mêlée au jeu, on l'entendra ; [peak] : son instant le plus fort (dB), s'il a été écouté. */
    internal data class Choice(val tracks: List<Int>, val mixed: Boolean = false, val peak: Double? = null)

    /** Ce qu'on entend d'une piste : part des tranches sonores en vraie stéréo, et énergie de leurs côtés. */
    internal data class Width(val stereoShare: Double, val sideEnergy: Double)

    companion object {
        private const val PARALLELISM = 4
        private const val RATE = 16000
        /** Tranche d'un quart de seconde. */
        private const val FRAME = RATE / 4
        /** Écoute élargie autour du plan : un plan d'une demi-seconde ne suffit pas à juger. */
        private val MARGIN = 4.seconds
        private val MAX_LENGTH = 20.seconds
        /** Énergie moyenne sous laquelle une tranche se tait (−54 dBFS). */
        private const val SILENCE = 4e-6
        /** Rapport côté / milieu (énergies) d'une tranche en vraie stéréo : −25 dB, entre le jeu (−11) et les voix (−50). */
        private const val STEREO = 0.003
        /** Part des tranches sonores en stéréo d'une piste du jeu : le jeu au centre (menus, tir droit devant) en laisse en mono. */
        private const val MIN_SHARE = 0.2

        /**
         * Capture dont le son du jeu se connaît sans écouter : piste imposée par le profil, piste unique (les voix y sont
         * mêlées, sauf si son nom dit que c'est le jeu), ou mix plus jeu séparé (Outplayed, OBS). Null : il faut écouter.
         */
        internal fun known(media: MediaInfo, layout: AudioLayout): Choice? {
            val tracks = AudioTracks.of(media.audio, layout)
            val game = tracks.indexOf(AudioRole.GAME)
            return when {
                media.audio.isEmpty() -> Choice(emptyList())
                layout.game != null && game != null -> Choice(listOf(game))
                media.audio.size == 1 -> media.audio[0].let { Choice(listOf(it.audioIndex), mixed = AudioTracks.roleOfTitle(it.title) != AudioRole.GAME) }
                game != null && tracks.indexOf(AudioRole.MIX) != game -> Choice(listOf(game))
                else -> null
            }
        }

        /** Largeur stéréo de chaque piste de [samples] ([count] pistes stéréo entrelacées). */
        internal fun widths(samples: FloatArray, count: Int): List<Width> {
            val step = count * 2
            val frames = samples.size / step / FRAME
            return List(count) { k ->
                var audible = 0
                var stereo = 0
                var energy = 0.0
                for (f in 0 until frames) {
                    var mid = 0.0
                    var side = 0.0
                    for (j in 0 until FRAME) {
                        val at = (f * FRAME + j) * step + k * 2
                        val m = (samples[at] + samples[at + 1]) / 2.0
                        val s = (samples[at] - samples[at + 1]) / 2.0
                        mid += m * m
                        side += s * s
                    }
                    if ((mid + side) / FRAME < SILENCE) continue
                    audible++
                    if (side > mid * STEREO) { stereo++; energy += side }
                }
                Width(if (audible == 0) 0.0 else stereo.toDouble() / audible, energy)
            }
        }

        /** Niveau visé des tirs (dB, par tranche de 50 ms) : 9 dB sous la musique ([MusicLevel.REFERENCE_DB]), l'attaque passe devant. */
        private const val TARGET_DB = -16.0
        /** Gain au plus : au-delà, c'est le souffle d'une piste presque vide qu'on monterait. */
        private const val MAX_GAIN_DB = 18.0

        /** Volume du jeu d'une capture d'après l'instant le plus fort de chacun de ses plans ([peaks]) ; jamais baissé, 1 sans mesure. */
        internal fun gain(peaks: List<Double>): Double =
            if (peaks.isEmpty()) 1.0 else 10.0.pow((TARGET_DB - peaks.sorted()[peaks.size / 2]).coerceIn(0.0, MAX_GAIN_DB) / 20)

        /** Tranche de 50 ms la plus forte (dB) de la piste [k] parmi [count]. */
        internal fun peak(samples: FloatArray, count: Int, k: Int): Double {
            val step = count * 2
            val frame = RATE / 20
            val loudest = (0 until samples.size / step / frame).maxOfOrNull { f ->
                (0 until frame).sumOf { j ->
                    val at = (f * frame + j) * step + k * 2
                    (samples[at] * samples[at] + samples[at + 1] * samples[at + 1]) / 2.0
                } / frame
            } ?: 0.0
            return 10 * log10(loudest + 1e-12)
        }

        /** Énergie des côtés de la piste nommée, en part de la plus large, pour que son nom départage (−6 dB). */
        private const val NAMED_SHARE = 0.25

        /**
         * Position de la piste du jeu : la plus large en stéréo, ou celle que son nom désigne ([named]) si elle l'est presque
         * autant (tout le son du PC et le jeu seul côte à côte) ; null si toutes sont mono. Le nom seul ne suffit pas : à
         * 24:48 de la partie du 13/12 22:07, quelques bribes stéréo de « Gaming » l'emportaient sur le vrai jeu, sur « Chat ».
         */
        internal fun choose(widths: List<Width>, named: Int?): Int? {
            val wide = widths.indices.filter { widths[it].stereoShare >= MIN_SHARE }
            val widest = wide.maxByOrNull { widths[it].sideEnergy } ?: return null
            return named?.takeIf { it in wide && widths[it].sideEnergy >= widths[widest].sideEnergy * NAMED_SHARE } ?: widest
        }
    }
}
