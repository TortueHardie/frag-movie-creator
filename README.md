# Highlights

Highlights transforme tes captures de jeu (Outplayed, OBS, ShadowPlay, FTHR Clips, Medal) en vidéos prêtes à poster,
sans montage à la main. Application Windows gratuite et libre.

## Ce que ça fait

1. **Trouve les meilleurs moments** d'une partie : kills, morts, cris, rires, pics d'action.
2. **Monte trois sortes de vidéos** à partir de ces moments :
   - **Meilleurs moments** : façon YouTube, avec jump cuts, accroche, zooms, sous-titres de ta voix et musique ;
   - **Montage kills** : tous tes kills calés sur une musique (temps, drop, ralentis), façon TikTok ;
   - **Montage réactions** : tes meilleures réactions au micro.
3. **Exporte** en 16:9 et/ou 9:16 (TikTok, Shorts, Reels, YouTube), avec miniature, et peut envoyer sur YouTube.

Tout tourne sur ton PC : rien n'est envoyé nulle part.

## Jeux pris en charge

| Jeu | Comment les kills sont trouvés |
|---|---|
| VALORANT | Outplayed, sinon lecture du killfeed à l'image |
| Counter-Strike 2 | Lecture du killfeed à l'image |
| Fortnite | Compteur d'éliminations du HUD |
| Apex Legends | Notifications de kill lues à l'écran |
| Wardogs | Journal des gains et icônes du HUD |
| Marathon | Mises à terre lues à l'écran (jeu en français ou en anglais) |
| League of Legends | Kills et morts d'Outplayed ; son du jeu, voix et rires |
| Autre jeu | Son du jeu, voix et rires ; l'assistant « Nouveau jeu » apprend ses kills à partir de quelques exemples |

## Installer

Dans [la dernière release](../../releases/latest), télécharge au choix :

- **`Highlights-<version>.msi`** : double-clic, sans droits administrateur ;
- **`Highlights-<version>-portable.zip`** : à décompresser, puis lancer `Highlights\Highlights.exe`.

Tout est inclus (Java, FFmpeg, modèles, profils de jeu). Windows peut afficher « Windows a protégé votre ordinateur » :
clique sur « Informations complémentaires » puis « Exécuter quand même » (l'installeur n'est pas signé).

| | Minimum | Recommandé |
|---|---|---|
| Système | Windows 10 64 bits | Windows 11 64 bits |
| Mémoire | 8 Go | 16 Go |
| Carte graphique | facultative (export plus lent) | NVIDIA, AMD ou Intel récente |

L'application se met à jour toute seule : elle propose la nouvelle version au démarrage.

## Premiers pas

1. Au premier lancement, un assistant trouve ton logiciel d'enregistrement et ton dossier de captures.
2. Choisis une partie (ou glisse une vidéo dans la fenêtre) et clique sur **Analyser**.
3. Choisis **Montage kills**, **Montage réactions** ou **Meilleurs moments**, et suis les étapes.
4. La vidéo arrive dans `Vidéos\Highlights`.

Astuce : **Réglages → Surveiller un dossier** analyse chaque nouvelle partie dès qu'elle est enregistrée, et peut même
monter ta soirée toute seule.

## Un problème ?

Menu **?** → **Signaler un problème**. Highlights prépare un ZIP (journaux et diagnostic, sans vidéo ni donnée
personnelle) et ouvre un ticket GitHub prérempli : il ne reste qu'à y joindre le fichier.

## Documentation détaillée

| Sujet | Page |
|---|---|
| Installation, mise à jour, compatibilité des machines | [docs/installation.md](docs/installation.md) |
| Écrans de l'application, statistiques, recherche, récap de soirée | [docs/application.md](docs/application.md) |
| Meilleurs moments (montage « story », sous-titres) | [docs/meilleurs-moments.md](docs/meilleurs-moments.md) |
| Montage kills (musique, effets, corrections, goûts appris) | [docs/montage-kills.md](docs/montage-kills.md) |
| Plateformes, ouverture et fin, webcam, miniature, YouTube | [docs/partage.md](docs/partage.md) |
| Détection des moments, jeu par jeu | [docs/detection.md](docs/detection.md) |
| Ligne de commande, fichiers produits, configuration | [docs/ligne-de-commande.md](docs/ligne-de-commande.md) |
| Développement : construire, tester, publier, architecture | [docs/developpement.md](docs/developpement.md) |

## Ligne de commande

Tout ce que fait l'application se fait aussi en ligne de commande :

```powershell
.\gradlew.bat :app-cli:installDist
$app = ".\app-cli\build\install\app\bin\app.bat"

& $app process partie.mp4                         # analyse + meilleurs moments
& $app montage output\sessions\partie.session.json --music D:\Musique\son.mp3   # montage kills
& $app doctor                                     # vérifie FFmpeg, encodeurs, profils
```

Toutes les commandes et options : [docs/ligne-de-commande.md](docs/ligne-de-commande.md).

## Développer

Prérequis : JDK 21 et FFmpeg (`winget install Gyan.FFmpeg`).

```powershell
.\gradlew.bat test            # tests
.\gradlew.bat :app-ui:run     # lance l'application avec la config du projet
.\gradlew.bat :app-ui:packageMsi   # construit l'installeur (WiX 3 requis)
```

Le reste (vérité terrain, publication d'une version, architecture) : [docs/developpement.md](docs/developpement.md).

## Licence

Logiciel libre sous **GNU GPL version 3 ou ultérieure** ([`LICENSE`](LICENSE)). Les composants livrés et leurs
licences : [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
