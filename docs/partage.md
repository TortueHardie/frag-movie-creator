# Formats, habillage et publication

Plateformes, ouverture et fin, préréglages, webcam, miniature, YouTube. Retour au [README](../README.md).

## Plateformes (TikTok, Shorts, Reels, YouTube)

Le choix **Plateforme** (sous « Formats de sortie », et dans le dialogue du montage kills ; `--platform` en ligne de
commande pour `export`, `process` et `montage`) adapte l'export à là où la vidéo sera publiée :

| | Format | Durée max | Zone sûre (haut / bas / gauche / droite) |
|---|---|---|---|
| `tiktok` | 9:16 | 10 min | 10 % / 22 % / 5 % / 14 % |
| `shorts` (YouTube Shorts) | 9:16 | 3 min | 8 % / 20 % / 4 % / 12 % |
| `reels` (Instagram) | 9:16 | 3 min | 10 % / 22 % / 5 % / 12 % |
| `youtube` | source | — | — |

- **Format** imposé (les cases cochées ne comptent plus), **volume** ramené à -14 LUFS (les plateformes normalisent :
  plus fort, la vidéo est baissée ; plus faible, elle paraît terne), **débit** plafonné à 16 Mb/s et 60 images par
  seconde au plus pour les formats verticaux.
- **Zone sûre** : les parts de l'image que l'interface de l'appli recouvre (onglets en haut, légende et musique en bas,
  boutons à droite). Les textes du montage (DOUBLÉ, TRIPLÉ…, sous-titres et libellés du montage story) sont centrés dans
  la largeur utile et gardés entre les marges du haut et du bas. Les éléments du HUD replacés en 9:16 (`vertical.hud`
  du profil) gardent la place que le profil leur donne.
- **HUD fixe pendant les zooms** : en 9:16, le HUD recollé (`vertical.hud` : bandeau VALORANT, killfeed WARDOGS) reste
  fixe par-dessus le punch-in, le zoom d'approche, la secousse et le flou de mouvement ; seule l'image du jeu zoome.
  Les couleurs du montage, le flash, les textes et le compteur de kills restent par-dessus. Montage kills, montage
  story et clips. VALORANT : le bandeau du haut et le bloc du bas (vie, armure, capacités, munitions) sont replacés
  entiers, le bloc dans la zone sûre des applications verticales ; le recadrage 9:16 s'arrête au-dessus de lui.
- **Durée** : en montage kills, la durée maximale de la plateforme devient un plafond de plus ; un montage highlights
  trop long est refusé avant le rendu, avec la durée à atteindre.
- Le nom du fichier porte la plateforme : `valorant_2026-09-27_killmontage_tiktok_9x16.mp4`.
- Valeurs relevées sur les applications, qui changent avec elles : toutes se surchargent dans `app.yaml` (`platforms:`),
  où l'on peut aussi en ajouter (ex. clips Twitch en 16:9).

```powershell
& $app montage output\sessions\partie.session.json --music D:\Musique --platform tiktok
& $app export output\sessions\partie.session.json --platform shorts
```

## Ouverture et fin (logo, pseudo)

Une courte carte ouvre et ferme chaque vidéo — highlights simples, story et montages kills — avec le logo et le pseudo
du joueur sur un fond au choix. Désactivée par défaut.

- **Où la régler** : section `intro:` d'`app.yaml` (tous les jeux) ou d'un profil (ce jeu-là, prioritaire) ; dans
  l'application, **Ouverture et fin** dans les réglages, bouton **Personnaliser…** (logo, pseudo, fond, aperçu en 16:9
  et 9:16). Les réglages faits dans l'application sont gardés dans `~/.highlights/intro.json` et remplacent alors ceux
  des fichiers pour les exports lancés depuis l'application.
- **Fond** : `blur` (une image de la vidéo floutée et assombrie : le meilleur moment en ouverture, le dernier plan en
  fin), `color` (`color: "#RRGGBB"`) ou `image` (`image: chemin`, recadrée pour remplir l'écran).
- **Durées** : ouverture 1 s, fin 1,5 s par défaut (`introLength`, `outroLength`, de 0,5 à 5 s).
- **Animation** (`animation`, fenêtre « Personnaliser… », `--intro-animation`) :
  - `rise` (par défaut) : le logo apparaît en montant légèrement (0,35 s), le pseudo « pop » juste après ; l'ouverture
    sort du noir et coupe franc sur la vidéo, la fin entre et sort par le noir ;
  - `flash` : logo et pseudo posés d'emblée, flash blanc à chaque coupe entre une carte et la vidéo ;
  - `zoom` : logo et pseudo posés, le fond avance lentement (8 % sur la carte) ;
  - `none` : rien d'animé, cartes fixes et coupes franches.
- **Son de la fin** : la musique (montage kills, highlights story avec musique) continue sous la carte de fin et s'y
  éteint en fondu (tenue un tiers de la carte) au lieu de s'arrêter avec la dernière image. Sans musique (highlights
  simples), la fin est muette.
- **Montage kills** : l'ouverture dure un nombre entier de temps de la musique (1 s demandée → 2 temps à 120 BPM) et
  joue l'amorce de la musique, ce qui précède le passage choisi, en montée de volume ; le premier plan arrive sur un
  temps et chaque kill reste sur le sien (vidéo et son reculent ensemble d'autant). Si la musique démarre trop tôt
  pour avoir une amorce, du silence la précède.
- **Plateformes** : logo et pseudo restent dans la zone sûre ; le pseudo prend une police qui a tous ses caractères
  (comme les autres textes incrustés). Les cartes comptent dans la durée maximale de la plateforme.
- **Ligne de commande** : `--intro` / `--no-intro` sur `export`, `process` et `montage` (sans l'option : `intro.enabled`),
  `--intro-animation rise|flash|zoom|none` (sans l'option : `intro.animation`).

```yaml
intro:
  enabled: true
  logo: images/logo.png        # relatif au fichier de configuration
  name: ZeroX
  background: blur             # blur, color ou image
  color: "#101820"             # fond uni, et fond de secours
  introLength: 1s              # 0,5 à 5 s
  outroLength: 1500ms
  animation: rise              # rise, flash, zoom ou none
  intro: true                  # carte d'ouverture
  outro: true                  # carte de fin
```

## Préréglages d'export (TikTok, YouTube court, vidéo complète)

Un préréglage choisit d'un clic **ce qu'on fabrique**, pour les highlights comme pour le montage kills : puces en haut
de la barre d'export et de la fenêtre de montage, `--preset <id>` en ligne de commande (`export`, `process`, `montage`,
`search --montage`). Ils sont dans `config/export-presets.yaml` (YAML strict, comme les styles) : on peut les modifier,
en ajouter ou en retirer.

| | Plateforme / format | Durée | Highlights | Style du montage kills | Miniature |
|---|---|---|---|---|---|
| `tiktok` (TikTok) | `tiktok` (9:16) | 30 s au plus | story | `tiktok` | oui |
| `shorts` (YouTube court) | `shorts` (9:16) | 60 s au plus | story | `cinematique` | oui |
| `complet` (vidéo complète) | format de la capture (21:9 reste 21:9) | 3 min au plus | story | `cinematique` | oui |

- **Durée** : un maximum. Durée cible des highlights (les moments sont resélectionnés aussitôt dans l'application, comme
  quand on tape la durée ; les jump cuts du style story la raccourcissent, sans compensation : 30 s visées ont donné
  23 s sur une partie WARDOGS) et durée maximale du montage kills (la durée adaptée au nombre de kills reste un plafond).
- **Format de la vidéo complète** : celui de la capture, sans bandes noires (une capture 21:9 donne une vidéo 21:9 ;
  YouTube l'affiche telle quelle). Pour un 16:9 imposé : `-f 16:9` ou la case du format, qui passent devant.
  `export` repart des moments déjà choisis dans la session : la durée du préréglage n'y change rien.
- **Personnalisé** : aucun préréglage, les réglages restent tels qu'ils sont.
- **Ce qu'on choisit à la main passe devant** : un réglage changé sous un préréglage (plateforme, formats, durée, style,
  miniature) est noté (« 1 réglage modifié à la main ») et ne bouge plus quand on change de préréglage ; « Revenir au
  préréglage » l'oublie. En ligne de commande, `--platform`, `-f`, `--max`, `--duration`, `--style`, `--thumbnail`
  passent devant `--preset` ; un format choisi (`-f`) écarte la plateforme du préréglage, qui imposerait le sien.
- Montage kills : le style du préréglage passe devant le style par défaut de `montage-styles.yaml` ; les cases d'un
  style modifiées à la main restent.
- La case **Miniature YouTube** (sous les puces) est posée par le préréglage et se change à la main.
- Un préréglage qui vise une plateforme ou un style inconnus est refusé au choix, avec la liste de ceux qui existent.

```powershell
& $app montage output\sessions\partie.session.json --music D:\Musique --preset tiktok
& $app process D:\Vidéo\partie.mp4 --preset complet
& $app search --min-kills 2 --montage D:\Musique --preset shorts
```

## Webcam en incrustation

La vidéo du joueur, enregistrée à côté de la partie, posée sur le montage : highlights simples, montage story et montage
kills.

- **9:16** : bandeau de webcam en haut, sur toute la largeur (30 % de la hauteur), un liseré blanc de 4 px dessous ; le
  jeu, recadré plus large, occupe le reste dessous. Le HUD recollé, le point visé par les zooms et la zone sûre des textes (DOUBLÉ, sous-titres,
  compteur de kills) descendent avec lui : rien ne passe sous la webcam.
- **16:9 et format source** : incrustation dans un coin, 24 % de la largeur, coins arrondis et liseré blanc ; le jeu
  reste entier. Le coin est celui que le HUD du jeu laisse libre, choisi dans chaque profil : haut gauche pour WARDOGS
  (la mini-carte est en bas à gauche), Apex, Fortnite, Marathon et League of Legends ; bas gauche pour VALORANT, CS2 et les
  autres jeux.
- **Les effets ne touchent que le jeu** : zoom, punch-in, secousse, flous, whip pan, flash, couleurs boostées et
  étalonnage. La webcam suit la chronologie du plan (au ralenti avec lui, figée avec lui) mais reste fixe et nette.
- **Trouver la webcam** : un fichier choisi, ou « auto » : second flux vidéo de la capture (OBS peut enregistrer jeu et
  webcam dans le même fichier), sinon une vidéo du même dossier dont le nom parle de webcam (`webcam`, `facecam`,
  `cam`…) et dont l'enregistrement recouvre le plus la partie. Plusieurs captures : chacune la sienne ; un même long
  fichier de webcam peut servir à toute la soirée.
- **Synchronisation** : l'heure de début des deux enregistrements (métadonnées ou nom daté), puis le son : les attaques
  du son de la webcam sont comparées à celles du micro de la capture sur une minute, ± 5 s autour du calage par l'heure
  (un clap au début de l'enregistrement aide). Le décalage n'est retenu que si la ressemblance est nette ; sinon l'heure
  seule, ou début contre début. Le **décalage** réglé à la main (`--webcam-offset`, champ de l'application) s'ajoute,
  positif si la webcam est en retard sur le jeu.
- Une capture sans webcam trouvée : ses plans montrent le jeu en plein cadre (pas de bandeau vide en 9:16), et le
  résultat le signale.
- Application : section **Webcam** du panneau des réglages (pas de webcam / la trouver automatiquement / choisir une
  vidéo, décalage) et bouton **Aperçu de la disposition** (9:16 et 16:9 côte à côte, avec le calage trouvé). Le choix
  vaut pour l'export et le montage kills.
- Profil (`edit.webcam`) : `band` (hauteur du bandeau), `corner` (`top-left`, `top-right`, `bottom-left`,
  `bottom-right`), `size`, `margin`, `aspect` (rapport de l'incrustation du coin), `crop` (partie de l'image de la
  webcam à garder, ex. le visage), `border` / `borderColor` (liseré en pixels de sortie, 4 par défaut, 0 = aucun), `radius` (arrondi des coins du 16:9,
  en part de la hauteur de l'incrustation, 0,12 par défaut, 0 = coins droits), `offset`, `audioSync`.
- Vérifié sur des vidéos synthétiques seulement (aucune vraie webcam enregistrée au 19/11/2026).

```powershell
& $app montage output\sessions\partie.session.json --music D:\Musique --webcam auto --platform tiktok
& $app export output\sessions\partie.session.json -f 16:9 --webcam D:\Vidéo\facecam.mp4 --webcam-offset -0.4s
& $app preview D:\Vidéo\partie.mp4 --at 21:00 -f 9:16,16:9 --webcam auto   # régler la disposition
```

## Miniature YouTube

Chaque export lancé depuis l'application écrit aussi une miniature PNG prête pour YouTube, à côté de la vidéo
(`<nom>_miniature.png`, `_miniature_2.png`… : jamais d'écrasement) : 1280x720 pour une vidéo en largeur, 1080x1920
pour une vidéo verticale. La fenêtre de publication la montre, avec « Copier le chemin » (YouTube Studio la demande à
part), ou « Créer la miniature » pour une vidéo exportée avant.

- **Le moment** : le plus fort de la vidéo d'après son rapport JSON (kills du groupe, +3 pour un ace, +2 pour un clutch,
  +0,3 par tir à la tête, +0,5 pour le kill posé sur la drop), comme l'accroche du titre.
- **L'instant** : 10 images par seconde de 0,4 s avant à 1,2 s après le kill, au centre de l'écran, notées par leur
  netteté (variance du laplacien : une image filée par un flick tombe), un peu plus après le kill (la notification de
  kill est à l'écran) et moins dans le noir (luminosité moyenne ramenée à 80 ; écran noir écarté). Entre moments de
  même force (sur une soirée de Wardogs, tous les kills sont seuls), c'est l'image la plus lisible qui l'emporte.
- **L'image** vient de la capture d'origine en pleine résolution : recadrée au format, resserrée sur le réticule.
- **L'habillage** : `vivid` (défaut : couleurs boostées comme les kill montages de TikTok, texte jaune), `sober`
  (couleurs à peine relevées, petit texte blanc), `big` (texte aussi large que l'image, lisible en petite vignette). Texte :
  ACE, CLUTCH, la série (TRIPLÉ…), sinon le nombre de kills de la vidéo, dans la langue de l'interface (`video.*`).

```powershell
& $app montage partie.session.json -m D:\Musique\son.mp3 --thumbnail               # miniature (vive) à côté du montage
& $app export partie.session.json --thumbnail-style vivid                            # habillage au choix
& $app thumbnail output\wardogs_2026-09-22_killmontage_9x16.mp4 --thumbnail-style big   # vidéo déjà exportée
```

Une vidéo dont les captures ont été déplacées depuis l'export n'a plus d'image : la miniature est refusée avec un
message qui le dit.

## Publier sur YouTube

Après un export, le bouton **YouTube** à côté de chaque vidéo prépare la publication : titre, description et tags
pré-remplis d'après la vidéo, tout modifiable (« Texte proposé » y revient).

**Envoi manuel assisté (par défaut, rien à configurer)** : chaque texte a son bouton **Copier**, et « Ouvrir YouTube »
ouvre la page d'envoi dans le navigateur (où tu es déjà connecté) en montrant la vidéo dans l'Explorateur. On la glisse
dans la page, on colle les textes, on choisit la visibilité : environ 30 secondes, sans quota ni verrouillage en privé.

```powershell
& $app publish output\valorant_2026-09-27_killmontage_9x16.mp4 --open     # textes à coller, page d'envoi ouverte
& $app publish output\valorant_2026-09-27_killmontage_9x16.mp4 --title "Mon ace" --tags "fps,valorant"
```

**Envoi direct par l'API (optionnel, désactivé)** : `publish.youtube.api: true` dans `app.yaml`. La fenêtre propose
alors aussi visibilité (privée par défaut), mise en ligne programmée, catégorie, langue, « conçue pour les enfants » et
notification des abonnés, et envoie la vidéo elle-même :

```powershell
& $app publish output\valorant_2026-09-27_killmontage_9x16.mp4 --dry-run          # ce qui partirait, sans rien envoyer
& $app publish output\valorant_2026-09-27_killmontage_9x16.mp4 --privacy unlisted
& $app publish output\partie_highlights.mp4 --publish-at "2026-10-01 18:00"
& $app publish --login        # (re)connecter le compte ;  --logout pour l'oublier
```

- **Texte proposé** : tiré du rapport JSON écrit avec la vidéo. Montage kills : « TRIPLÉ — 19 kills en 57 s |
  VALORANT » (accroche : ace, clutch, sinon le plus gros multi-kill à partir du triplé), description avec kills,
  headshots, multi-kills, date de la partie, musique, puis `#VALORANT #Shorts` (#Shorts pour une vidéo verticale de 3
  minutes au plus). Highlights : « Meilleurs moments VALORANT du 27/09/2026 ». Les tags : le jeu, plus
  `publish.youtube.tags` (anglais par défaut), plus deux tags dans la langue de l'interface. Textes écrits dans la langue de l'interface (« TRIPLE KILL — 19 kills in 57s | VALORANT » en
  anglais) ; `publish.youtube.language` (vide par défaut) impose la langue déclarée à YouTube. Modèles réglables dans
  `app.yaml` (`titleTemplate`, `descriptionTemplate`, champs `{game}` `{date}` `{hook}` `{kills}` `{headshots}`
  `{detail}` `{moments}` `{duration}` `{music}` `{hashtags}` `{title}` ; les anciens noms `{jeu}` `{accroche}`
  `{duree}` `{musique}` `{titre}` restent acceptés).
- **Mise en place de l'API, une fois** : YouTube n'accepte les envois directs que d'une application déclarée chez Google.
  1. [console.cloud.google.com](https://console.cloud.google.com) : créer un projet, puis activer « YouTube Data API
     v3 » (API et services › Bibliothèque).
  2. Écran de consentement OAuth : type « Externe », s'ajouter comme utilisateur test.
  3. Identifiants › Créer › ID client OAuth › « Application de bureau », puis télécharger le JSON.
  4. Déposer ce `client_secret_….json` dans le dossier de configuration (à côté d'`app.yaml`), ou indiquer son chemin
     dans `publish.youtube.clientSecretFile`.

  Au premier envoi, le navigateur s'ouvre sur la page de Google ; le jeton est ensuite gardé dans
  `~/.highlights/youtube-token.json`. Il ne permet que d'envoyer des vidéos (portée `youtube.upload`), jusqu'à
  « Se déconnecter » ou au retrait de l'accès dans le compte Google.
- **Limites de Google** : le quota gratuit d'un projet permet environ 6 envois par jour. Surtout, tant que le projet
  n'a pas passé l'audit de YouTube, **les vidéos envoyées par l'API sont verrouillées en privé**, quelle que soit la
  visibilité demandée : c'est une règle de YouTube pour les projets non audités, pas un réglage de Highlights. Pour un
  usage personnel, on envoie en privé puis on change la visibilité dans YouTube Studio (lien « Studio » après
  l'envoi) — ou on demande l'audit dans la console Google Cloud.
- Le `client_secret_….json` déposé dans `config/` est ignoré par git et exclu de l'installeur.
- **Envoi reprenable** : par morceaux de 8 Mo ; une coupure réseau ou une erreur passagère reprend là où l'envoi en
  était, au lieu de tout renvoyer.
