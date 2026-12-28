package dev.highlights.core

import dev.highlights.core.analysis.DetectorParams
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.profile.ProfileRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.Serializable
import kotlin.io.path.Path
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

class ProfileRepositoryTest : FunSpec({
    @Serializable
    data class FakeParams(val stream: Int = 0, val optional: Boolean = false)

    fun repoWith(vararg files: Pair<String, String>): ProfileRepository {
        val dir = tempdir().toPath()
        files.forEach { (name, content) -> dir.resolve(name).writeText(content) }
        return ProfileRepository.loadDirectory(dir)
    }

    val default = "default.yaml" to """
        id: default
        detectors:
          - id: game-audio
            type: audio-loudness
            params: { stream: 0 }
    """.trimIndent()

    val lol = "lol.yaml" to """
        id: lol
        match: { pathContains: ["League of Legends"], priority: 10 }
        window: { size: 3s, hop: 1500ms }
        detectors:
          - id: mic
            type: audio-loudness
            weight: 0.3
            params: { stream: 1, optional: true }
        selection:
          threshold: 0.7
          target: { topN: 5 }
        edit:
          formats: ["16:9", "9:16"]
    """.trimIndent()

    test("chargement YAML avec durées lisibles et paramètres libres") {
        val repo = repoWith(default, lol)
        val p = repo.byId("lol")
        p.window.size shouldBe 3.seconds
        p.selection.threshold shouldBe 0.7
        p.selection.target.topN shouldBe 5
        p.edit.formats shouldBe listOf(OutputFormat.LANDSCAPE, OutputFormat.VERTICAL)
        p.detectors.single().detectorParams().decode(FakeParams.serializer()) { FakeParams() } shouldBe FakeParams(1, true)
        DetectorParams.EMPTY.decode(FakeParams.serializer()) { FakeParams(7) } shouldBe FakeParams(7)
    }

    test("résolution par chemin, sinon profil par défaut, ou profil forcé") {
        val repo = repoWith(default, lol)
        repo.resolve(Path("C:/Videos/Outplayed/League of Legends/game.mp4")).id shouldBe "lol"
        repo.resolve(Path("C:/Videos/Outplayed/league of legends/game.mp4")).id shouldBe "lol"
        repo.resolve(Path("C:/Videos/other/game.mp4")).id shouldBe "default"
        repo.resolve(Path("C:/Videos/other/game.mp4"), forcedId = "lol").id shouldBe "lol"
    }

    test("couleurs boostées : réglables dans le profil, bornées comme l'étalonnage") {
        val repo = repoWith("boost.yaml" to "id: boost\ndetectors: []\nmontage: { colors: { enabled: true, saturation: 1.4 } }")
        val colors = repo.byId("boost").montage.colors
        colors.grade().saturation shouldBe 1.4
        colors.grade().vibrance shouldBe 0.5
        colors.copy(enabled = false).grade().isNeutral shouldBe true
        shouldThrow<ConfigException> { repoWith("bad.yaml" to "id: bad\ndetectors: []\nmontage: { colors: { saturation: 5 } }") }
    }

    test("erreur explicite sur une clé inconnue") {
        val e = shouldThrow<ConfigException> {
            repoWith("bad.yaml" to "id: bad\ndetectors: []\nthreshold: 0.5")
        }
        e.message shouldContain "bad.yaml"
    }

    test("erreur explicite sur une durée invalide") {
        val e = shouldThrow<ConfigException> {
            repoWith("bad.yaml" to "id: bad\ndetectors: []\nwindow: { size: deux secondes }")
        }
        e.message shouldContain "Durée invalide"
    }

    test("un BOM UTF-8 en tête de fichier est toléré") {
        repoWith("bom.yaml" to "﻿id: bom\ndetectors: []").byId("bom").id shouldBe "bom"
    }

    test("fallbackFor désigne un autre détecteur du profil, qui n'est pas lui-même de secours") {
        val ok = repoWith(
            "p.yaml" to """
                id: p
                detectors:
                  - { id: events, type: outplayed-events }
                  - { id: feed, type: killfeed, fallbackFor: events }
            """.trimIndent(),
        )
        ok.byId("p").detectors.last().fallbackFor shouldBe "events"

        shouldThrow<ConfigException> {
            repoWith("p.yaml" to "id: p\ndetectors:\n  - { id: feed, type: killfeed, fallbackFor: absent }")
        }.message shouldContain "absent"
        shouldThrow<ConfigException> {
            repoWith("p.yaml" to "id: p\ndetectors:\n  - { id: a, fallbackFor: b }\n  - { id: b, fallbackFor: c }\n  - { id: c }")
        }.message shouldContain "lui-même détecteur de secours"
    }

    test("dependsOn désigne d'autres détecteurs du profil, qui ne dépendent de personne") {
        val ok = repoWith(
            "p.yaml" to """
                id: p
                detectors:
                  - { id: events, type: outplayed-events }
                  - { id: feed, type: killfeed, fallbackFor: events }
                  - { id: ammo, type: ammo-counter, dependsOn: [events, feed] }
            """.trimIndent(),
        )
        ok.byId("p").detectors.last().dependsOn shouldBe listOf("events", "feed")
        shouldThrow<ConfigException> {
            repoWith("p.yaml" to "id: p\ndetectors:\n  - { id: ammo, dependsOn: [absent] }")
        }.message shouldContain "absent"
        shouldThrow<ConfigException> {
            repoWith("p.yaml" to "id: p\ndetectors:\n  - { id: a, dependsOn: [b] }\n  - { id: b, dependsOn: [c] }\n  - { id: c }")
        }.message shouldContain "dépend lui-même"
    }

    test("les profils du dépôt sont valides") {
        val repo = ProfileRepository.loadDirectory(Path("../config/profiles"))
        repo.all().map { it.id }.toSet() shouldBe setOf("apex", "default", "lol", "valorant", "cs2", "wardogs", "fortnite", "marathon")
    }

    test("marathon : une capture dont le chemin dit « Marathon » prend le profil Marathon, kills lus à l'écran") {
        val repo = ProfileRepository.loadDirectory(Path("../config/profiles"))
        repo.resolve(Path("D:/Vidéo/Recordings/MARATHON 2026-12-11 21-20-26.mp4"), null).id shouldBe "marathon"
        val events = repo.byId("marathon").detectors.single { it.id == "game-events" }
        events.type shouldBe "ocr-log"
        events.eventBoosts.keys shouldBe setOf("kill")
    }

    test("lol : kills et morts viennent des événements Outplayed de la capture") {
        val lol = ProfileRepository.loadDirectory(Path("../config/profiles")).byId("lol")
        val events = lol.detectors.single { it.id == "game-events" }
        events.type shouldBe "outplayed-events"
        events.weight shouldBe 0.0
        events.eventBoosts.keys shouldBe setOf("kill")
    }

    test("une capture de Counter-Strike 2 prend le profil cs2") {
        val repo = ProfileRepository.loadDirectory(Path("../config/profiles"))
        repo.resolve(Path("D:/Vidéo/CS2- 33 Kills On Dust 2.mp4")).id shouldBe "cs2"
        repo.resolve(Path("D:/Captures/Counter-Strike 2/partie.mp4")).id shouldBe "cs2"
    }

    test("apex : une capture dont le chemin dit « Apex » prend le profil Apex, notifications empilées suivies") {
        val repo = ProfileRepository.loadDirectory(Path("../config/profiles"))
        repo.resolve(Path("D:/Vidéo/Apex 53 kills octane.mp4"), null).id shouldBe "apex"
        repo.resolve(Path("D:/Vidéo/APEX LEGENDS 2026-11-18 21-04-11.mp4"), null).id shouldBe "apex"
        val events = repo.byId("apex").detectors.single { it.id == "game-events" }
        events.type shouldBe "ocr-log"
        events.eventBoosts.keys shouldBe setOf("kill")
    }
})
