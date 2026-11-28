package dev.highlights.core

import dev.highlights.core.config.ConfigYaml
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.io.path.Path

/**
 * La configuration livrée doit se charger telle quelle : une section qui ne contient que des commentaires
 * (« llama: » suivi d'une ligne commentée) se lit vide et faisait échouer tout le chargement au lancement.
 */
class ShippedConfigTest : FunSpec({
    test("config/app.yaml livrée se charge") {
        val config = ConfigYaml.load(Path("../config/app.yaml").toAbsolutePath().normalize())
        config.app.llama.cli shouldBe null
        config.app.whisper.cli shouldBe null
    }
})
