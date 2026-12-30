package dev.highlights.montage

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.testing.TestMedia
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Faux réseau : la voix reçoit la gauche, la batterie la droite, par morceaux d'une demi-seconde. */
private class FakeSplitter(val onStep: (Int) -> Unit = {}) : PartSplitter {
    override fun split(song: Stereo, onStep: (Double) -> Unit, emit: (Map<SongPart, Stereo>) -> Unit) {
        var step = 0
        for (from in 0 until song.size step SongParts.RATE / 2) {
            onStep(from.toDouble() / song.size)
            this.onStep(step++)
            val to = minOf(from + SongParts.RATE / 2, song.size)
            val left = song.left.copyOfRange(from, to)
            val right = song.right.copyOfRange(from, to)
            val none = FloatArray(to - from)
            emit(mapOf(SongPart.VOCALS to Stereo(left, left), SongPart.DRUMS to Stereo(right, right), SongPart.BASS to Stereo(none, none), SongPart.OTHER to Stereo(none, none)))
        }
    }
}

class SongSeparationTest : FunSpec({
    suspend fun song(dir: Path): Path = dir.resolve("Chanson.wav").also {
        TestMedia.requireFfmpeg().run(FfmpegCommand(listOf("-y", "-f", "lavfi", "-i", "aevalsrc=0.5*sin(440*2*PI*t)|0.25*sin(220*2*PI*t):s=44100:d=3", "$it"), "morceau d'essai"))
    }

    test("la transformée et son inverse rendent le son de départ") {
        val mix = FloatArray(2 * SongSplitter.SEGMENT) { i -> (sin(2 * PI * i * 0.01) * 0.5 + sin(i * i * 1e-7) * 0.2).toFloat() }
        val back = FloatArray(mix.size)
        SongSplitter.Spectrum.addTo(SongSplitter.Spectrum.of(mix), back, 0)
        // Aux bords, Demucs laisse tomber les fenêtres incomplètes : le réseau les a apprises ainsi.
        for (side in 0..1) for (i in 4096 until SongSplitter.SEGMENT - 4096) {
            abs(back[side * SongSplitter.SEGMENT + i] - mix[side * SongSplitter.SEGMENT + i]).toDouble() shouldBeLessThan 2e-3
        }
    }

    test("les paroles se coupent dans les silences, et les passages sans voix ne sont pas transcrits") {
        // Voix de 0 à 7 s et de 8 à 14 s, puis 20 s de silence.
        val voice = ShortArray(16000 * 34) { i -> if (i < 16000 * 7 || i in 16000 * 8 until 16000 * 14) (8000 * sin(i * 0.2)).toInt().toShort() else 0 }
        val pieces = SongSeparation.pieces(voice)
        (pieces[0].second / 16000.0 in 7.0..8.0) shouldBe true
        (pieces.last().second <= 16000 * 26) shouldBe true
        SongSeparation.pieces(ShortArray(16000 * 30)).shouldBeEmpty()
        SongSeparation.pieces(ShortArray(100)).shouldBeEmpty()
    }

    test("les mots d'un passage reprennent leur place dans le morceau") {
        val json = """{"transcription":[{"text":" go","tokens":[{"text":" go","p":0.9,"offsets":{"from":100,"to":300}}]}]}"""
        val file = tempdir().toPath().resolve("words.json")
        java.nio.file.Files.writeString(file, """{"transcription":${SongSeparation.shifted(json.toByteArray(), 12.5)}}""")
        SongPartsStore.words(file) shouldBe listOf(listOf(SungWord("go", 12.6, 12.8, 0.9)))
    }

    test("un morceau est séparé une seule fois, et ses pistes se relisent").config(enabled = TestMedia.available) {
        val dir = tempdir().toPath()
        val music = song(dir)
        val store = SongPartsStore(dir.resolve("pistes"))
        var opened = 0
        val separation = SongSeparation(TestMedia.requireFfmpeg(), store) { opened++; FakeSplitter() }
        separation.needed(music, model = null, lyrics = null) shouldBe false
        separation.needed(music, dir, lyrics = null) shouldBe true
        repeat(2) { separation.prepare(music, dir, lyrics = null) {} }
        opened shouldBe 1
        val parts = store.load(TestMedia.requireFfmpeg(), music)!!
        parts.tracks.getValue(SongPart.VOCALS).size shouldBe 3 * SongParts.RATE
        parts.tracks.getValue(SongPart.VOCALS).max().toDouble().let { abs(it - 0.5) shouldBeLessThan 0.01 }
        parts.tracks.getValue(SongPart.DRUMS).max().toDouble().let { abs(it - 0.25) shouldBeLessThan 0.01 }
        store.dir.listDirectoryEntries() shouldBe listOf(store.folderOf(music))
    }

    test("annulée ou ratée, la séparation ne laisse pas de morceau à moitié séparé").config(enabled = TestMedia.available) {
        val dir = tempdir().toPath()
        val music = song(dir)
        val store = SongPartsStore(dir.resolve("pistes"))
        val stopped = SongSeparation(TestMedia.requireFfmpeg(), store) { FakeSplitter { if (it == 2) throw CancellationException("stop") } }
        shouldThrow<CancellationException> { stopped.prepare(music, dir, lyrics = null) {} }
        store.dir.listDirectoryEntries().shouldBeEmpty()
        // Annulée : à refaire. Ratée : le montage continue sans, et on n'insiste pas.
        stopped.needed(music, dir, lyrics = null) shouldBe true
        val broken = SongSeparation(TestMedia.requireFfmpeg(), store) { error("modèle abîmé") }
        broken.prepare(music, dir, lyrics = null) {}
        broken.needed(music, dir, lyrics = null) shouldBe false
        store.folderOf(music).exists() shouldBe false
    }
})
