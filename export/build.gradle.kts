plugins {
    id("highlights.kotlin-library")
}

dependencies {
    api(project(":core"))
    api(project(":editing"))
    // Empreinte des voix du chat (sous-titres : une couleur par ami), déjà livré pour YAMNet (analysis-ml).
    implementation(libs.onnxruntime)
}
