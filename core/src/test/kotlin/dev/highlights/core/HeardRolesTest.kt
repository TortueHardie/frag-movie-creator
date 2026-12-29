package dev.highlights.core

import dev.highlights.core.model.AudioLayout
import dev.highlights.core.model.AudioRole
import dev.highlights.core.model.AudioRole.CHAT
import dev.highlights.core.model.AudioRole.GAME
import dev.highlights.core.model.AudioRole.MIC
import dev.highlights.core.model.AudioSelection
import dev.highlights.core.model.AudioSourceKind
import dev.highlights.core.model.AudioStream
import dev.highlights.core.model.AudioTracks
import dev.highlights.core.model.EditSettings
import dev.highlights.core.model.HeardRoles
import dev.highlights.core.model.HeardRoles.Cue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class HeardRolesTest : FunSpec({
    val sonar = "SteelSeries Sonar - Microphone (SteelSer"
    fun streams(vararg titles: String?) = titles.mapIndexed { i, t -> AudioStream(i + 1, i, "aac", 2, 48000, t) }

    /**
     * Quatre secondes de pistes stéréo entrelacées : « jeu » (deux côtés différents), « micro » (parle la moitié du temps,
     * souffle à −115 dB sinon), « chat » (parle la moitié du temps, zéro sinon), « bavard » (parle sans cesse), « muet ».
     */
    fun samples(vararg kinds: String): FloatArray {
        val n = HeardRoles.RATE * 4
        val noise = Random(7)
        val out = FloatArray(n * kinds.size * 2)
        for (f in 0 until n) kinds.forEachIndexed { k, kind ->
            val voice = (0.1 * sin(2 * PI * 220 * f / HeardRoles.RATE)).toFloat()
            val speaking = f / (HeardRoles.RATE / 2) % 2 == 0
            val at = (f * kinds.size + k) * 2
            val (l, r) = when (kind) {
                "jeu" -> (0.02 * sin(2 * PI * 440 * f / HeardRoles.RATE)).toFloat() to (0.02 * sin(2 * PI * 620 * f / HeardRoles.RATE)).toFloat()
                "micro" -> (if (speaking) voice else (noise.nextFloat() - 0.5f) * 6e-6f).let { it to it }
                "chat" -> (if (speaking) voice else 0f).let { it to it }
                "bavard" -> voice to voice
                else -> 0f to 0f
            }
            out[at] = l; out[at + 1] = r
        }
        return out
    }

    test("un passage : jeu en stéréo, micro qui garde un souffle, chat à zéro, voix sans pause") {
        HeardRoles.cues(samples("chat", "jeu", "micro", "bavard", "muet"), 5) shouldBe
            listOf(Cue.ZERO, Cue.STEREO, Cue.RESIDUE, Cue.VOICE, Cue.ZERO)
    }

    test("noms permutés d'un bout à l'autre (partie du 13/12 02:55) : les rôles entendus") {
        val heard = List(10) { HeardRoles.cues(samples("micro", "jeu", "chat"), 3) }
        HeardRoles.decode(listOf(GAME, CHAT, MIC), heard).distinct() shouldBe listOf(listOf(MIC, GAME, CHAT))
    }

    test("noms justes : rien ne change, même si un passage montre de la stéréo dans le chat") {
        val named = listOf(GAME, CHAT, MIC)
        val good = listOf(Cue.STEREO, Cue.ZERO, Cue.RESIDUE)
        val music = listOf(Cue.UNKNOWN, Cue.STEREO, Cue.RESIDUE)
        val path = HeardRoles.decode(named, List(8) { good } + listOf(music) + List(8) { good })
        path.distinct() shouldBe listOf(named)
        HeardRoles.spans(named, path.mapIndexed { i, r -> (i * 40).seconds to r }, 12.minutes).all { it.isEmpty() } shouldBe true
    }

    test("rien d'audible : les noms restent") {
        val silent = List(20) { HeardRoles.cues(samples("bavard", "bavard"), 2) }
        HeardRoles.decode(listOf(MIC, CHAT), silent).distinct() shouldBe listOf(listOf(MIC, CHAT))
    }

    test("sans piste de jeu (26/12) : micro et chat inversés sont remis à l'endroit") {
        val heard = List(6) { HeardRoles.cues(samples("chat", "micro"), 2) }
        HeardRoles.decode(listOf(MIC, CHAT), heard).last() shouldBe listOf(CHAT, MIC)
    }

    test("les pistes échangent leur contenu en cours de capture") {
        val named = listOf(GAME, MIC, CHAT)
        val before = listOf(Cue.STEREO, Cue.RESIDUE, Cue.ZERO)
        val after = listOf(Cue.RESIDUE, Cue.ZERO, Cue.STEREO)
        val path = HeardRoles.decode(named, List(5) { before } + List(5) { after })
        path.take(5).distinct() shouldBe listOf(named)
        path.drop(5).distinct() shouldBe listOf(listOf(MIC, CHAT, GAME))
    }

    test("seules les pistes de Sonar sont mises en doute") {
        HeardRoles.doubtful(streams("Gaming", "Chat", sonar)) shouldBe listOf(GAME, CHAT, MIC)
        HeardRoles.doubtful(streams(sonar, "Chat")) shouldBe listOf(MIC, CHAT)
        HeardRoles.doubtful(streams("Gaming")).shouldBeNull()
        HeardRoles.doubtful(streams(null, null, null)).shouldBeNull()
        HeardRoles.doubtful(streams("Desktop Audio", "Mic/Aux")).shouldBeNull()
        HeardRoles.doubtful(streams("Sonar - Gaming", null)).shouldBeNull()
        HeardRoles.doubtful(streams("Default Mix", sonar).map { if (it.audioIndex == 0) it.copy(source = AudioSourceKind.SYSTEM) else it }).shouldBeNull()
    }

    /** « Gaming » porte le jeu pendant 20 min puis le micro ; « Chat » l'inverse ; le micro nommé porte toujours le chat. */
    fun swapped(): List<AudioStream> {
        val named = listOf(GAME, CHAT, MIC)
        val spans = HeardRoles.spans(named, listOf(Duration.ZERO to listOf(GAME, MIC, CHAT), 20.minutes to listOf(MIC, GAME, CHAT)), 70.minutes)
        return streams("Gaming", "Chat", sonar).mapIndexed { i, s -> s.copy(spans = spans[i]) }
    }

    test("rôle à un instant : la piste qui le tient alors ; sans instant, celle qui le tient le plus longtemps") {
        val tracks = AudioTracks.of(swapped())
        tracks.indexOf(GAME, 5.minutes) shouldBe 0
        tracks.indexOf(GAME, 20.minutes) shouldBe 1
        tracks.indexOf(MIC, 5.minutes) shouldBe 1
        tracks.indexOf(MIC, 69.minutes) shouldBe 0
        tracks.indexOf(GAME) shouldBe 1
        tracks.indexOf(CHAT) shouldBe 2
        tracks.mixIndices() shouldBe listOf(0, 1, 2)
        EditSettings(audio = AudioSelection.GAME).audioIndices(tracks, 5.minutes) shouldBe listOf(0)
        EditSettings(audio = AudioSelection.GAME).audioIndices(tracks) shouldBe listOf(1)
    }

    test("lecture d'un rôle : une piste directe s'il ne bouge pas, sinon ses pistes raccordées dans le temps lu") {
        val tracks = AudioTracks.of(swapped())
        tracks.mapping(CHAT, "ebur128") shouldBe listOf("-map", "0:a:2", "-af", "ebur128")
        val mic = tracks.mapping(MIC, "silencedetect", from = 1.minutes)!!
        mic.takeLast(2) shouldBe listOf("-map", "[role]")
        mic[1] shouldContain "[0:a:1]volume=0:enable='not(gte(t,-60.000)*lt(t,1140.000))'"
        mic[1] shouldContain "[0:a:0]volume=0:enable='not(gte(t,1140.000)*lt(t,4140.000))'"
        mic[1] shouldContain "amix=inputs=2:normalize=0:duration=longest,silencedetect[role]"
        AudioTracks.of(streams(null)).mapping(MIC).shouldBeNull()
        AudioTracks.of(streams(null, null, null)).mapping(AudioRole.MIC) shouldBe listOf("-map", "0:a:2")
    }

    test("pistes imposées par le profil : elles gardent le dernier mot") {
        AudioTracks.of(swapped(), AudioLayout(game = 2)).indexOf(GAME, 5.minutes) shouldBe 2
    }
})
