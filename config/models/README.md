# Modèles

`yamnet.onnx` : YAMNet (Google, AudioSet, licence Apache 2.0), converti depuis les poids officiels
`https://storage.googleapis.com/audioset/yamnet.h5` et le code de `tensorflow/models/research/audioset/yamnet`.
Entrée : patchs log-mel `[N, 96, 64]` (0,96 s, 16 kHz) ; sortie : 521 scores de classes (sigmoïde).
Le spectrogramme est calculé en Kotlin (`dev.highlights.ml.LogMelStream`), validé contre la référence TensorFlow.

`yamnet_class_map.csv` : noms des 521 classes (index, identifiant AudioSet, nom).

Sous-titres (whisper.cpp, ignorés par git ; l'application télécharge ceux des deux paquets, empreintes dans
`pipeline/…/ModelPacks.kt`) : `ggml-large-v3-turbo-q5_0.bin` (~574 Mo) et
`ggml-large-v3-q5_0.bin` (~1,1 Go, plus juste sur les noms, pris en premier par le profil VALORANT) depuis
`https://huggingface.co/ggerganov/whisper.cpp` ; `ggml-silero-v5.1.2.bin` (~1 Mo, détection de la voix pour
`whisper-cli`) depuis `https://huggingface.co/ggml-org/whisper-vad`.

Écoute des morceaux (ignoré par git, hors installeur, téléchargé par l'application) : `htdemucs-core.onnx` (~102 Mo), réseau
« htdemucs » de Demucs (Meta, licence MIT) exporté par `outils/exporter-demucs.py`, sans ses transformées de Fourier, faites
en Kotlin (`SongSplitter`).

Sous-titres choisis et colorés (ignorés par git, hors installeur, téléchargés par l'application) :
`Qwen2.5-7B-Instruct-Q4_K_M.gguf` (~4,7 Go, Qwen 2.5 7B Instruct, licence Apache 2.0) depuis
`https://huggingface.co/bartowski/Qwen2.5-7B-Instruct-GGUF`, lu par `llama-completion` de llama.cpp (licence MIT) pour
choisir les répliques ; `wespeaker-voxceleb-resnet34-LM.onnx` (~26 Mo, WeSpeaker ResNet34 VoxCeleb, licence CC BY 4.0)
depuis `https://huggingface.co/Wespeaker/wespeaker-voxceleb-resnet34-LM` (`voxceleb_resnet34_LM.onnx` renommé), empreinte
des voix pour une couleur par ami.
