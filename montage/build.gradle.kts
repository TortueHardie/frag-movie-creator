plugins {
    id("highlights.kotlin-library")
}

dependencies {
    api(project(":core"))
    api(project(":editing"))
    api(project(":export"))
    // Séparation des morceaux en pistes ([SongSplitter]), déjà livré pour YAMNet (analysis-ml).
    implementation(libs.onnxruntime)

    testImplementation(project(":ffmpeg"))
    testImplementation(testFixtures(project(":ffmpeg")))
}
