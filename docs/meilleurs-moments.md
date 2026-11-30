# Meilleurs moments : le montage « story »

Comment les meilleurs moments sont remontés façon vidéo YouTube. Retour au [README](../README.md).

## Montage « story » (façon vidéo YouTube)

Style par défaut des profils livrés (`edit.style: story`, ou `--style story|simple` sur `process` et `export`). Les
meilleurs moments ne sont plus posés bout à bout : chacun est remonté comme le ferait un monteur YouTube.

- **Jump cuts** : dans chaque moment, les passages creux (ni voix, ni rire, ni kill, score bas) de plus de 1,5 s sont
  retirés, avec 300 ms de marge de chaque côté ; l'attente avant l'action est rognée. Une phrase n'est jamais coupée.
- **Cadrage alterné** : un plan sur deux après un jump cut est 8 % plus serré, le saut se lit comme un changement de caméra.
- **Accroche** : 3 s du meilleur moment ouvrent la vidéo, avant de reprendre dans l'ordre.
- **Punch-in** sur les rires et les cris, **secousse** de l'image sur les kills et le pic de chaque moment.
- **Transitions** : coupe franche soulignée d'un flash blanc et d'un whoosh ; impact sourd sous chaque secousse.
  Plusieurs variantes générées par FFmpeg servent à tour de rôle ; un dossier de sons (`story.sfx.whooshDir` /
  `impactDir`) les remplace, chaque son à son tour, dans un ordre mélangé mais stable d'un export à l'autre.
- **Ralenti** sur le pic des moments forts (le meilleur, les séries de kills) : l'image ralentit, le son du jeu garde
  sa vitesse puis s'efface.
- **Libellés** « DOUBLÉ », « TRIPLÉ », « QUADRUPLÉ », « ACE » (dans la langue de l'interface : DOUBLE KILL… en anglais) au kill
  qui prolonge une série (kills à moins de 5 s).
- **Musique de fond** facultative (`story.music.file` ou `--music`) : baissée sous la voix, coupée net sur le pic de
  chaque moment puis relancée en fondu.
- **Sous-titres de la voix** : le micro est transcrit en local par whisper.cpp (`whisper-cli` ou filtre `whisper` de FFmpeg), deux à
  quatre mots à la fois, en gros, qui apparaissent d'un coup de zoom. Les mots forts (« GG », « ACE », jurons…,
  `story.captions.emphasis`) passent en jaune, une phrase criée en rouge et plus grosse. Seul ce qui recouvre une prise de parole détectée
  est gardé (whisper invente du texte sur le silence). La transcription est mise en cache : un nouvel export des mêmes
  moments ne la refait pas.
  **Installer les sous-titres** : `whisper-cli` (whisper.cpp b5454, build processeur) est livré avec l'application ; les
  modèles, trop lourds pour l'installeur, se téléchargent d'un clic dans les réglages (section « Sous-titres »), ou quand
  un export story en aurait besoin (la question propose de télécharger puis exporter, d'exporter sans, ou de ne plus
  demander : `~/.highlights/models.json`). Deux paquets : **Sous-titres justes** (~1,1 Go :
  [`ggml-large-v3-q5_0.bin`](https://huggingface.co/ggerganov/whisper.cpp), la détection de la voix
  [`ggml-silero-v5.1.2.bin`](https://huggingface.co/ggml-org/whisper-vad) et les voix des amis, voir plus bas) et
  **Que les meilleures répliques** (~4,7 Go : le modèle de langue et `llama-completion`, voir plus bas). Le téléchargement
  passe par la file des traitements (annulable), reprend où il s'était arrêté, vérifie l'empreinte SHA-256 de chaque
  fichier (épinglée dans `ModelPacks`) et écrit dans `config/models/` et `config/llama/` (installée :
  `%APPDATA%\Highlights\config`). Sans modèle, le montage sort sans sous-titres. Des fichiers déposés à la main au même
  endroit marchent toujours (par exemple [`ggml-large-v3-turbo-q5_0.bin`](https://huggingface.co/ggerganov/whisper.cpp),
  ~574 Mo, que les profils prennent en premier s'il est là).
  **Transcription avec `whisper-cli`** : un autre `whisper-cli` se dépose dans `config/whisper/` (ou `whisper.cli`
  d'`app.yaml`) et passe devant celui livré ; le PATH vient après. Il remplace le filtre de
  FFmpeg. Il prend le vocabulaire du jeu en amorce (`story.captions.vocabulary` : agents, cartes, armes de VALORANT ;
  `whisper.names` d'`app.yaml` pour les pseudos de tes amis), cherche en faisceau (`beamSize`, 5) et ne lit que la voix
  avec le modèle Silero (`story.captions.vadModel`). Les profils prennent turbo s'il est là, sinon large-v3 (VALORANT :
  large-v3 d'abord ; `fallbackModels`). Les moments proches d'une capture sont lus d'un bloc, avec 8 s de contexte de chaque côté
  (`story.captions.context`). Mesuré sur une capture de 37 s (micro + Discord) : « Il y a Cypher » au lieu de
  « Il y a Sefer » (large-v3 avec l'amorce), 0,5 à 0,9 × la durée de l'audio sur le processeur
  (le filtre de FFmpeg passe par le GPU : 0,04 ×). Ce programme tourne sur le processeur : plus lent, d'où le cache.
  Programme absent ou en échec : filtre de FFmpeg ; `story.captions.engine: ffmpeg` l'impose. Les formes que whisper
  écrit encore de travers se corrigent dans le texte, quel que soit le moteur (`story.captions.spelling`,
  `Cypher: [Seyfer, Sefer]`).
  Les **coéquipiers** sont sous-titrés aussi quand la capture a leur voix sur une piste à elle (rôle `chat` : Discord,
  chat de SteelSeries Sonar, enregistrés à part par FTHRClips ou OBS), en bleu clair (`story.captions.friendColor`) ;
  une phrase dite pendant une phrase du joueur s'affiche au-dessus d'elle. Cette piste ne porte que des voix : la
  parole y est lue à son niveau (au-dessus de −45 dBFS, trous de moins de 400 ms comblés), ce qui écarte ce que whisper
  inventerait sur le silence. `story.captions.friends: false` les coupe.
  **Façon YouTube (montage story)** : plus toute la conversation, seulement les répliques qui font rire ou qui comptent
  (blagues, réactions, annonces qui paient, phrases liées à un kill ou une mort), chacune **mot à mot**, au moment où le
  mot est dit, jamais coupée en morceaux ni mélangée avec la phrase d'un autre (fini « - Bien joué. - Mort. - Bien
  joué les »). Le choix est fait **sur la machine** par un modèle de langue (llama.cpp b12647, build Vulkan,
  `llama-completion.exe` téléchargé avec le paquet dans `config/llama/`, ou `llama.cli` d'`app.yaml` ; modèle
  [`Qwen2.5-7B-Instruct-Q4_K_M.gguf`](https://huggingface.co/bartowski/Qwen2.5-7B-Instruct-GGUF), ~4,7 Go, dans
  `config/models/`, `story.captions.pick`) qui lit la transcription avec les kills et les morts : rien n'est envoyé en
  ligne. Au plus une réplique par 12 s de vidéo (`pick.every`), choix gardé en cache. Sans programme ou sans modèle, une
  règle simple choisit (phrase criée, mot fort, phrase dite à moins de 4 s d'un kill). **Une couleur par ami** : les
  phrases de la piste du chat sont reconnues à la voix ([`wespeaker-voxceleb-resnet34-LM.onnx`](https://huggingface.co/Wespeaker/wespeaker-voxceleb-resnet34-LM),
  ~26 Mo, `story.captions.speakers`), regroupées sur toute la vidéo, et chaque ami garde sa couleur (bleu clair, vert,
  rose, violet ; le plus bavard d'abord) ; le joueur reste en blanc. Les mots sont datés par `whisper-cli` (JSON
  complet), sans sa détection de la voix (ses instants par mot seraient décalés) : les phrases dites sur le silence
  sont écartées par la parole détectée. Le rapport JSON de l'export liste les répliques candidates, celles gardées
  et pourquoi (`captions`). `story.captions.wordByWord: false` rend l'ancien affichage par morceaux (toujours celui du
  montage des réactions).
  Une capture **sans piste micro séparée** (une seule piste « tout le son », comme les vidéos VALORANT téléchargées)
  n'est sous-titrée que là où l'analyse a trouvé la voix du joueur : whisper y transcrit sinon l'annonceur et les
  personnages du jeu (« Enemies spotted », « Spike down », « One enemy remains »). Sans détecteur qui isole cette voix
  sur la piste unique, pas de sous-titres. `story.captions.withoutMic: true` force la transcription du son complet,
  `false` l'interdit. Sur le son complet, les répliques du jeu (`story.captions.ignore`, liste du profil VALORANT) sont
  écartées avec toute leur phrase, et un texte redit d'un moment à l'autre aussi.
  Partout : les descriptions de sons (« \*Bruit de feu\* »), les textes sans lettre (« ... », « 501 ») et un même texte
  redit en moins de 10 s (boucle de whisper) sautent. Un sous-titre s'efface avec la voix détectée (fin de la parole
  + 250 ms), 3 s au plus ; un morceau devenu trop court pour être lu est fusionné avec le précédent quand ils se
  suivent (« du » + « bâtiment. ») ; une phrase trop large pour l'image passe sur deux lignes à la taille normale,
  coupées à l'espace le plus proche du milieu ; un segment de whisper étiré sur plus de 8 s est ramené à la
  parole qu'il recouvre (« Essaye de ping » : 14 s → 2 s) au lieu d'être jeté.
- Son adouci à chaque coupe, fondu au noir final, normalisation EBU R128.

```powershell
& $app export output\sessions\partie.session.json --style story --music D:\Musique\fond.mp3 -f source,9:16
```
