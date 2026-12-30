package dev.highlights.ui

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import kotlin.io.path.Path
import kotlin.io.path.writeText

class MusicPrefsTest : FunSpec({
    test("les kills sur ce qu'on entend sont proposés d'office, et le refus est retenu") {
        val file = tempdir().toPath().resolve("music.json")
        MusicPrefsStore(file).songPins() shouldBe true
        MusicPrefsStore(file).rememberSongPins(false)
        MusicPrefsStore(file).songPins() shouldBe false
    }

    test("« Couper les voix » est retenu d'un montage à l'autre, sans toucher aux musiques") {
        val file = tempdir().toPath().resolve("music.json")
        val store = MusicPrefsStore(file)
        store.muteVoices() shouldBe false
        store.remember(Path("intro.mp3"), fromStart = true)
        store.rememberMuteVoices(true)
        val again = MusicPrefsStore(file)
        again.muteVoices() shouldBe true
        again.fromStart(Path("intro.mp3")) shouldBe true
    }

    test("un fichier d'avant ce choix se lit : voix gardées") {
        val file = tempdir().toPath().resolve("music.json")
        file.writeText("""{"fromStart":["intro.mp3"]}""")
        MusicPrefsStore(file).muteVoices() shouldBe false
        MusicPrefsStore(file).fromStart(Path("intro.mp3")) shouldBe true
    }
})
