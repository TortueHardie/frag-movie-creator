package dev.highlights.pipeline

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.model.AudioRole
import dev.highlights.core.model.AudioTracks
import dev.highlights.montage.MicLevels
import dev.highlights.testing.TestMedia
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.comparables.shouldBeBetween
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

class RoleListenerIT : FunSpec({
    /**
     * Neuf minutes et demie de trois pistes : jeu en stéréo, micro qui parle 1 s sur 4 sur un souffle à −110 dB, chat qui parle 1 s
     * sur 4 (décalé) sur du zéro. À 200 s, « Gaming » et « Chat » échangent jeu et micro. [titles] : noms des pistes.
     */
    suspend fun capture(file: Path, titles: List<String>) {
        val game = "aevalsrc='0.02*sin(440*2*PI*t)|0.02*sin(610*2*PI*t)':s=48000:d=570"
        val mic = "aevalsrc='if(lt(mod(t,4),1),0.1*sin(220*2*PI*t),0.000006*(random(0)-0.5))':s=48000:d=570,aformat=channel_layouts=stereo"
        val chat = "aevalsrc='if(lt(mod(t+2,4),1),0.2*sin(330*2*PI*t),0)':s=48000:d=570,aformat=channel_layouts=stereo"
        val first = "volume=0:enable='gte(t,200)'"
        val second = "volume=0:enable='lt(t,200)'"
        TestMedia.requireFfmpeg().run(FfmpegCommand(listOf(
            "-y", "-f", "lavfi", "-i", "color=black:s=64x36:r=5:d=570", "-filter_complex",
            "$game,asplit=2[g1][g2];$mic,asplit=2[m1][m2];$chat[c];" +
                "[g1]$first[ga];[m2]$second[mb];[ga][mb]amix=inputs=2:normalize=0[a];" +
                "[m1]$first[ma];[g2]$second[gb];[ma][gb]amix=inputs=2:normalize=0[b]",
            "-map", "0:v", "-map", "[a]", "-map", "[b]", "-map", "[c]", "-c:v", "libx264", "-preset", "ultrafast", "-c:a", "pcm_f32le",
        ) + titles.flatMapIndexed { i, t -> listOf("-metadata:s:a:$i", "title=$t") } + file.toString(), "pistes mal nommées"))
    }

    test("pistes de Sonar mal nommées et échangées en route : rôles retrouvés, micro lu en entier").config(enabledIf = { TestMedia.available }) {
        val ffmpeg = TestMedia.requireFfmpeg()
        val file = tempdir().toPath().resolve("partie.mkv")
        capture(file, listOf("Gaming", "Chat", "SteelSeries Sonar - Microphone"))
        val media = RoleListener(ffmpeg).listen(ffmpeg.probe(file))
        val tracks = AudioTracks.of(media.audio)
        tracks.indexOf(AudioRole.GAME, 100.seconds) shouldBe 0
        tracks.indexOf(AudioRole.GAME, 400.seconds) shouldBe 1
        tracks.indexOf(AudioRole.MIC, 100.seconds) shouldBe 1
        tracks.indexOf(AudioRole.MIC, 400.seconds) shouldBe 0
        tracks.indexOf(AudioRole.CHAT) shouldBe 2
        media.audio[0].spans[0].range.end.shouldBeBetween(193.seconds, 206.seconds)

        // Le micro lu d'un bout à l'autre : ses paroles (−23 dB) et ses silences des deux côtés de l'échange, jamais le jeu.
        val levels = MicLevels.measure(ffmpeg, media, dev.highlights.core.model.AudioLayout())!!
        for (minute in listOf(100, 400)) {
            levels.db[minute * 10 + 5] shouldBeGreaterThan -30.0
            levels.db[minute * 10 + 25] shouldBeLessThan -80.0
        }

        // Mêmes pistes sous des noms d'OBS : rien n'est mis en doute, la capture sort telle quelle.
        val plain = ffmpeg.probe(file).let { m -> m.copy(audio = m.audio.zip(listOf("Desktop Audio", "Discord", "Mic/Aux")) { s, t -> s.copy(title = t) }) }
        RoleListener(ffmpeg).listen(plain) shouldBe plain
    }
})
