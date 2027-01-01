# Montage kills

Tous les kills calés sur une musique : planification, effets, corrections, apprentissage. Retour au [README](../README.md).

## Montage « tous les kills » (style TikTok)

Dans l'application : bouton **Montage kills** au-dessus de la liste des moments (après une analyse avec un profil qui
détecte les kills). Une fenêtre s'ouvre sur le **parcours du montage**, en cinq étapes, avec un fil d'Ariane en haut
(on revient librement en arrière ou sur une étape déjà vue, rien n'est perdu) :
1. **Quoi** : « C'est pour où ? » (TikTok, YouTube Shorts, Vidéo complète ou « À ma façon »), « Avec quoi ? » (vos
   kills, vos réactions au micro, que des one taps), les formats (une plateforme impose le sien), le style, et vos
   parties avec leurs kills en vignettes.
2. **Musique** : un morceau ou un dossier où l'application choisit ; le morceau avec sa forme d'onde, sa drop (« Écouter
   la drop » ouvre l'outil de la drop ici même) et la partie prise dans le montage ; « Commencer au début du morceau » ;
   la durée (« Selon mes kills », ou 30 s, 1 min, 3 min, ou une durée tapée).
3. **Sur la musique** : l'éditeur, dans la même fenêtre (voir « Montage sur la musique » plus bas) : **3a** les repères,
   **3b** les plans. En 3b, glisser un kill sur un autre les échange ; le lâcher loin de tout repère y déplace son plan
   (ou y ajoute un plan, pour un kill de la liste) ; « Un autre kill ici » écarte le kill et le repère prend le suivant ;
   « Retirer ce plan » retire le plan et son repère ; « + » entre deux plans ajoute un passage sans kill (vitrine) ;
   « Passage de la partie, longueur… » ouvre le calage (couper ici, sections). L'ancienne frise « Voir le plan… »
   n'existe plus : tout se fait ici.
4. **Finitions** : le son (tout le jeu ou autour des kills, équilibre, réactions au micro, « whoosh » sur les
   transitions), les textes (compteur de kills, « Doublé / Triplé », score des rounds), les cartes de début et de fin,
   les effets (densité, zoom, flash, couleurs, flou) et « Plus de réglages ». Ce qui change le montage est marqué ⟳ :
   le plan est refait, repères gardés.
5. **Aperçu** : « Regarder l'aperçu » (360p, en quelques secondes) ou « 3 idées de l'appli » (variantes, qui remplacent
   vos repères), ce que vous allez avoir (durée, plans, kills dans l'ordre, celui de la drop en rouge), la **miniature**
   et **Créer le montage**. Rien n'est rendu avant.

« Tout en auto ⏭ » (étapes 1 et 2) saute les étapes 3 et 4 : placement automatique, droit à l'aperçu.
Montée en puissance, rythme rapide (et par partie), whip pan, ouverture vitrine et ralenti ne sont plus des cases de
l'application : les repères les remplacent (transition ici, vitrine ici, ralenti ici) ; les styles et la ligne de
commande les gardent pour le placement automatique.

En ligne de commande :

```powershell
& $app montage output\sessions\partie.session.json --music D:\Musique\son.mp3 --max 60s --format 9:16,source
& $app montage output\sessions\partie.session.json --music D:\Musique\TikTok --max 60s   # musique choisie dans le dossier
& $app montage output\sessions\partie.session.json --music D:\Musique\son.mp3 --style tiktok
```

- **Défauts** (choisis par l'utilisateur le 18/11) : style Cinématique, couleurs boostées (`--colors natural` pour les
  couper), ouverture vitrine (`--no-showcase`), whip pans muets (`--whoosh` ou un `--whoosh-dir` pour le souffle),
  rythme rapide sur les parties rapides de la musique (voir « Rythme rapide »).
- **Styles** (`config/montage-styles.yaml`) : un jeu de réglages choisi d'un coup, en haut de la fenêtre de montage
  (puces « Aucun », « Edit TikTok », « Propre », « One taps », « Cinématique ») ou par `--style <id>` ; les cases
  détaillées sont repliées sous « Réglages avancés ». Livrés : `tiktok` (rythme rapide, couleurs boostées, flou, zoom
  d'approche), `propre` (effets sobres, raccords sur la pose et whip pans, ni flash, ni zoom, ni texte), `onetaps`,
  `cinematique` (ouverture vitrine, ralentis et rampes, montée jusqu'à la drop). Un style ne dit que ce qu'il change,
  le reste vient du profil ; une case modifiée à la main (ou une option de la ligne de commande) passe devant lui et
  reste en place quand on change de style, jusqu'à « Revenir au style ». `default:` dans le fichier choisit le style
  pris sans rien demander (`--style none` : profil seul). On peut modifier, retirer ou ajouter des styles ; un style
  sans traduction s'affiche avec son `displayName` et sa `description`.

- **Bibliothèque musicale** : `--music` accepte un dossier (sous-dossiers compris), et le dialogue du montage a un mode
  « Choisir dans un dossier » (dossier retenu d'un montage à l'autre). Le montage est alors planifié sur chaque musique,
  et celle qui obtient la meilleure note (la note du montage : kills sur des temps
  accentués, durée visée tenue, drop à portée, pas de trou) l'emporte ; la note est multipliée par la part des groupes
  de kills que la musique montre, pour qu'une musique trop courte ne gagne pas en en perdant. Planifier ne coûte presque
  rien face au rendu : seules les analyses sont longues, et chaque musique n'est analysée qu'une fois (gardée dans
  `<workDir>/cache/music`, refaite si le fichier change). `app music <dossier>` les fait d'avance. Chaque musique garde
  son réglage « depuis le début » ; `--from-start` l'impose à toutes. Les musiques essayées et leur note sont dans le
  rapport JSON (`musicCandidates`) et affichées par la commande. Pour ne pas ressortir toujours la même, une musique
  des 3 derniers montages (choisie ou imposée, `output/sessions/music-history.json`) perd 0,03 de note : les musiques
  qui collent presque aussi bien tournent, jamais une qui ferait perdre des kills (un groupe perdu coûte plus).
- **Inspections gardées** : le recalage de chaque kill sur le tir, son flick et la pose de l'arme autour de chaque
  groupe (quelques secondes de source décodées par kill, des minutes pour une soirée) sont gardés dans
  `<workDir>/cache/kills`, un fichier par capture, refaits si la capture ou un réglage change. Un nouveau montage des
  mêmes parties (autre musique, autre durée) ne décode que les kills jamais vus. La pose de l'arme n'est lue que pour
  les groupes qui peuvent entrer dans le montage (pas plus de groupes de chaque sorte que de temps dans la durée
  maximale), la visée et le repère d'arme d'un même décodage, avant et après le kill d'une seule lecture. Mesuré sur
  15 parties (245 kills, montage de 30 s en 9:16 et source) : 9 min 20 avant, 5 min 10 au premier montage, 3 min aux
  suivants, le rendu restant ; plan identique au bit près.

- **Durée adaptée au nombre de kills** (`length`) : le montage dure ce qu'il faut pour montrer ses kills — 2,5 s par
  clip (`perClip`), 1 s de plus par kill supplémentaire d'un multi-kill (`perExtraKill`), la réaction gardée après le
  dernier kill et le temps du ralenti des plans forts, au moins 12 s (`min`). La durée maximale (`--max`, case « Durée
  maximale ») n'est plus qu'un plafond : quatre kills ne sont plus étirés sur une minute de musique. Raccourcir ne
  coûte rien à l'écran : si la durée visée ferait perdre un clip, le début d'un multi-kill, la fin d'une réaction ou le
  ralenti d'un flick, elle s'allonge jusqu'à les retrouver. `--fill` (ou la case « Durée adaptée au nombre de kills »
  décochée) rend l'ancien comportement : occuper toute la durée maximale.
- **Musique** : analysée entièrement (`app music son.mp3` pour voir le résultat) : tempo et temps (suivi à ~12 ms, sans
  dérive), mesures, **sections** (délimitées par timbre et volume, alignées sur les mesures) avec leur intensité, et la
  **drop** (plus gros saut d'intensité). Chaque section reçoit aussi un **rôle** — intro, montée, drop, breakdown, corps
  de morceau, outro — qui dit ce qu'elle *fait* et pas seulement à quel point elle joue fort. La section qui mène à la
  drop en est la montée par construction : un riser perd souvent ses basses en gagnant ses aigus, si bien que son volume
  peut même baisser. Ailleurs, il faut l'entendre monter (+2,5 dB entre son premier et son dernier tiers).
- **Coupes qui accélèrent dans une montée** (`cuts.accelerateBuildUp`) : les plans partent du double de leur longueur
  nominale et sont divisés par deux à mi-parcours, puis aux trois quarts — toujours en puissances de deux, donc toujours
  sur les mesures. Le montage préfère aussi s'ouvrir sur une intro ou une montée, pour avoir la rampe qui mène à la drop.
- **Coupes dictées par la musique** : la longueur des plans dépend de la section (courts dans les parties intenses, longs
  dans les calmes, toujours des mesures entières), les frontières de sections sont des coupes, et le montage est placé
  sur la fenêtre de la musique la plus intéressante (montée puis drop vers 40 %), quitte à commencer au milieu du
  morceau. La drop garde une vraie montée avant elle (`cuts.dropLead`, 6 s, au plus 40 % du montage) : un passage qui
  s'ouvre presque sur la drop n'est pris qu'à défaut, même si l'intro calme qui y mène fait baisser l'intensité moyenne.
  Chaque coupe tombe une image avant son temps (`cuts.preBeatFrames`) — l'œil met quelques images à enregistrer un
  nouveau plan — sans déplacer le kill.
- **Choix et ordre des clips** : deux plans voisins ne viennent pas du même moment de la même partie (`varietyGap`), et
  `minScore` permet d'écarter les groupes de kills trop faibles quitte à raccourcir le montage (0 = tout garder ; les
  trois meilleurs sont gardés quoi qu'il arrive). Les meilleurs groupes restants terminent naturellement le montage.
- **Peu de kills trouvés** (`minKills`, 3 par défaut, 0 : jamais) : le montage se fait quand même, mais un
  avertissement le dit (« Seulement 2 kills trouvés dans ces parties : vérifiez l'analyse »), sur la console, dans le
  rapport JSON (`notices`) et sous le résultat dans l'application. Le plus souvent, c'est la détection des kills qui a
  manqué (une partie VALORANT de 44 kills en donnait un). Pas d'avertissement pour des moments choisis dans la recherche.
- **Clips taillés pour la musique** : chaque clip est étendu ou coupé pour remplir exactement son plan ; le dernier kill
  tombe sur le temps le plus accentué du plan, le meilleur groupe (multi-kill, ace) exactement sur la drop — en ordre
  chronologique aussi : le passage de la musique est alors choisi pour que la drop tombe sur lui (ou sur un groupe qui
  le vaut) sans changer l'ordre ni perdre de groupe ; les multi-kills
  et, avec `--reactions`, les réactions (voix, rires) fusionnent des plans voisins ; l'image est gelée si la vidéo manque. Quand il y a peu de
  kills, les plans s'allongent plutôt que de laisser de la musique inutilisée.
- **Chaque kill sur un temps** : dans un multi-kill, la lecture entre deux kills est accélérée ou ralentie de ±15 % au
  plus (speed ramp, `--no-ramp` pour désactiver) pour que chaque kill tombe sur un temps ; dans une suite de plans de
  même longueur, le kill tombe toujours au même endroit du plan (élan). Les kills intermédiaires visent la **frappe** la
  plus marquée à portée, pas seulement le temps le plus proche : un contretemps aussi fort que les temps qui l'entourent
  (caisse claire, clap) compte comme une frappe, un charleston non (`speedRamp.onHits`).
- **Kill recalé sur le tir** (`shotAlign`) : l'instant d'un kill vient d'une notification dont le retard sur le tir
  varie d'un kill à l'autre (`killOffset` n'en corrige que la moyenne). Avant le montage, le son du jeu est lu autour de
  chaque kill (300 ms avant, 50 ms après : le tir qui tue précède toujours sa notification) et le kill est recalé sur l'attaque la plus nette : c'est le tir qu'on entend
  tomber sur le temps. Sans attaque nette (`minRiseDb`), l'instant annoncé est gardé.
- **Kills spectaculaires** (`killStyle`) : tir à la tête (événement `headshot` d'Outplayed), **flick** (la vue balaie
  l'écran puis s'arrête sur la cible, mesuré sur une demi-seconde d'image autour du kill) et kills enchaînés à moins
  d'une seconde ajoutent un bonus au rang d'un groupe : un one-tap en flick passe devant un double kill ordinaire et
  décroche la drop. Un flick est aussi un plan fort : il reçoit le ralenti, sinon il passe trop vite pour être vu.
- **Whip pan dans le sens du flick** (`whip`) : la mesure du flick donne aussi son sens (gauche, droite, haut, bas).
  Une coupe qui suit un plan fini sur un flick, ou qui précède un plan qui s'ouvre sur un flick, devient un whip pan :
  le plan sortant file dans le sens où la vue tournait, flouté par la vitesse, et le suivant arrive en continuant le
  même mouvement (200 ms en tout, `duration` ; flou `blur`). Le whip remplace le flash sur cette coupe ; sans flick de
  part et d'autre, la coupe reste franche. Désactivable par une case de la fenêtre de montage ou `--no-whip`.
  Un souffle (whoosh, celui des highlights story) culmine sur la coupe (`whoosh`, volume 0,5 ; 0, `--no-whoosh` ou la
  case « Souffle sur les whip pans » : whip pan muet). Il suit la musique dans `audio.balance` (±6 dB par cran), pour
  rester sous elle. Un dossier de sons (`whip.sounds`, ou `--whoosh-dir DOSSIER`) remplace les souffles générés,
  chacun à son tour dans un ordre mélangé mais toujours le même, comme `story.sfx.whooshDir`. Le rapport JSON indique
  pour chaque plan si sa coupe d'entrée est un whip pan (`whip`) et le souffle entendu (`whoosh` : fichier ou
  « généré N »).
- **Flou de mouvement** (`motionBlur`), mesuré sur les montages de référence (flou sur 48 à 93 % des coupes, une ou
  deux images à 30 img/s) :
  - Mélange d'images (`blend`, désactivé par défaut) : chaque image mélange celles des 17 ms précédentes. Dans un FPS
    la caméra bouge presque toujours un peu : il dédoublait légèrement presque chaque image (-17 % de netteté sur un
    montage, jugé moins net). Les vecteurs le remplacent, et ne floutent qu'au-delà de 10 pixels de glissement par
    image (-10 % de netteté à 4 pixels).
  - Flou par vecteurs de mouvement (`vectors`) : avant le rendu, chaque plan est décodé en tout petit et la rotation
    de la caméra mesurée image par image (dans un FPS, tout le décor glisse d'un bloc). Chaque image est alors floutée
    dans le sens du glissement, sur la longueur parcourue entre deux images (plafond `maxLength`, 8 % de la largeur) :
    une traînée continue pendant les flicks, comme une vraie caméra, ralentis et rampes compris. Calculer les images
    intermédiaires (`minterpolate`) donnait le même effet en 180 fois le temps réel ; la mesure coûte ici environ 40 s
    sur un montage d'une minute. Montage de référence : 13 % d'images floues, contre 13 à 17 % pour les références
    (6 % sans les vecteurs).
  - Coupes : 50 ms de flou radial de part et d'autre de chaque coupe franche (`cuts`, `cutDuration`), le plus fort sur
    la coupe, l'image et sept copies agrandies jusqu'à 8 % (`cutZoom`). Pas sur les coupes en whip pan, déjà floutées.
    Sur un montage de 36 coupes : 31 floutées au lieu de 11.
  - Lisibilité du kill : de 0,1 s avant à 0,25 s après chaque kill, la traînée est réduite au quart (`clearBefore`,
    `clearAfter`, `clearStrength`) et aucune coupe n'y est floutée ; le flou d'une coupe ne prend pas plus de 8 % du
    plan de chaque côté (`cutShare`). La rotation de la caméra n'est mesurée que sur le décor (au-dessus de l'arme) :
    mains d'une capacité ou écran de mort passaient pour un mouvement. Sur un montage au rythme rapide de 74 kills
    (R2D2), les images floues juste après le kill passent de 40 % à 18 %, et de 19 % à 10 % sur tout le montage.
  - La longueur de chaque plan ne bouge pas d'une image : les kills restent sur leurs temps. Activé par défaut ; case
    « Flou de mouvement » de la fenêtre de montage, ou `--no-motion-blur`.
- **Couleurs boostées** (`colors`) : le jeu « ressort » comme dans les kill montages de TikTok, couleurs vives et noirs
  francs. Vibrance d'abord (elle pousse les couleurs ternes sans brûler le rouge d'un skin), puis saturation, contraste
  et luminosité, sur chaque plan avant flashs et textes. Mesuré sur quatre montages VALORANT de référence : 12 à 38 %
  de pixels très saturés et 3 à 8 % de noirs, contre 7,5 % et 1,7 % sans étalonnage ; les valeurs par défaut
  (`vibrance` 0,5, `saturation` 1,2, `contrast` 1,12, `brightness` -0,02) donnent 38 % et 5,6 %. `vignette` et `lut`
  (fichier .cube) en plus si on veut. Désactivé par défaut (`enabled: true` dans le profil pour l'avoir toujours) ;
  case « Couleurs boostées » de la fenêtre de montage, ou `--colors boost` / `--colors natural`.
  Réglées plan par plan (`adapt`, `ClipTones`) : une image déjà sombre au kill reçoit moins de contraste et des noirs
  relevés, une image déjà vive moins de saturation et de vibrance (un quart du renfort au minimum). Le même renfort
  partout bouchait les ombres de VALORANT (13 à 17 % de pixels sombres en moyenne, jusqu'à 27 % sur un plan) et rendait
  ses murs orange fluo. `adapt: false` rend le même renfort partout.
  Puis accordées aux plans voisins (`match`, 0,8 par défaut ; 0 : chaque plan seul) : la lumière (tons moyens, `gamma`)
  et la force des couleurs de chaque plan vont vers la moyenne des trois plans d'avant et d'après, les plus proches
  comptant le plus. La teinte ne bouge pas : un skin garde sa couleur, une carte orange reste orange à côté d'une verte.
- **Ennemi visible au kill** (`picture`, activé pour VALORANT) : le contour rouge de l'ennemi autour du réticule, juste
  avant et juste après le kill (`PictureInspector`). Un kill bien visible gagne jusqu'à 0,4 kill de rang
  (`killStyle.pictureBonus`), un kill dans une fumée ou derrière un mur en perd autant : il n'ouvre plus le montage et ne
  tombe plus sur la drop. Un kill où l'ennemi ne se voit pas du tout, ou dont le rouge n'apparaît que dans une ou deux images
  sur cinq (une flamme, une fumée), est écarté tant qu'il en reste 10 autres
  (`dropHiddenAbove`) ; il reste dans la liste de l'éditeur, et un kill gardé, épinglé ou posé à la main n'est jamais
  écarté. Le rouge compte selon sa distance au réticule (la flamme de l'arme, un viseur rouge ou un mur orangé remplissaient
  la zone sans que l'ennemi y soit) et l'image la plus parlante l'emporte (l'effet d'un skin cache la cible dès qu'elle
  tombe). Mesuré sur 181 kills de dix enregistrements classés à l'œil, réglé sur cinq (69 kills bien visibles ou cachés) et
  vérifié sur les cinq autres (72) : un kill bien visible y passe devant un kill caché 96 fois sur 100 (86 avant) ; 1 caché
  sur 27 noté bien visible (4 avant), 3 bien visibles sur 45 notés invisibles (6 avant). Restent trompeurs : une flamme qui
  passe une image près du réticule, un effet rouge plein cadre. N'en garder que le rouge présent sur plusieurs images a été
  essayé : cela perdait plus de vrais kills. Réglage daltonien : `hue` (jaune vers 60,
  violet vers 290). Coupé pour les montages des morts et des réactions.
- **Raccords sur la pose de l'arme** (`matchCut`) : la même pose de l'arme de part et d'autre d'une coupe, l'arme reste
  en place et seul le décor change. Deux poses selon le jeu (`pose`) :
  - `aim` (défaut, WARDOGS) : la visée. Le plan sortant s'arrête avant que le joueur ne baisse son arme, l'entrant
    commence quand il a déjà épaulé, le viseur reste au centre. La visée dure tant que le centre de l'écran (`region`)
    ressemble à ce qu'il était juste avant le kill (`minSimilarity`), sur ses pixels immobiles (`stillShare`), et que
    l'arme descend au centre, symétrique (`minSymmetry`) : un kill à la hanche, une arme inclinée ne comptent pas.
  - `rest` (VALORANT) : l'arme au repos, à la hanche. Au kill, elle tremble sous le recul : le plan commence et finit
    dans le repos le plus proche, là où la zone de l'arme ressemble à son image médiane. Le repos doit ressembler au
    moment du tir (sinon l'arme n'était pas en main : capacité, changement d'arme).

  Arme en main (`weapon`, facultatif) : un repère du HUD qui n'apparaît qu'avec une arme à feu (VALORANT : l'icône du
  chargeur, `config/templates/valorant/ammo_icon.png`). Une image sans lui ne compte pas dans la pose : une capacité
  ou un couteau tenus au même endroit qu'une arme ne se raccordent plus.

  Les deux poses doivent se ressembler (`minPoseMatch` : même arme tenue de la même façon ; -1 en visée, où le viseur au
  centre suffit). Les portions déplacées sont ralenties (jusqu'à ×0,3, `minSpeed`) ou un peu accélérées pour garder
  la durée de leur slot : les kills restent sur leur temps. Sans ralenti, elles ne changent pas plus de vitesse qu'une
  rampe (±15 %) ; sans ralenti ni rampes, seuls restent les raccords qui ne changent aucune vitesse. La pose est mesurée avant la planification : les
  groupes d'importance voisine échangent leurs places pour mettre côte à côte ceux qui se raccordent (hors drop et
  accroche ; un échange à la fois, ou deux quand aucun n'aide seul), et un kill peut changer de temps dans son plan pour qu'il reste moins à ralentir, si la note du montage
  n'y perd pas plus que les raccords gagnés ne valent. Une coupe raccordée n'a ni flash ni whip. Le journal donne, coupe
  par coupe, les fenêtres de pose, la ressemblance des poses et la vitesse appliquée. Désactivable par une case de la
  fenêtre de montage ou `--no-match-cut`.
- **Kills dans leur round** (`killStyle`, avec les morts d'Outplayed) : un kill suivi de sa propre mort dans les 3 s
  recule (`deathPenalty`) ; le groupe qui finit un round de 5 kills monte nettement (**ace**, `aceBonus`) ; celui qui
  finit un round survécu sur au moins deux kills monte aussi (**clutch**, `clutchBonus`). Le jeu ne donne ni les rounds
  ni le nombre d'alliés en vie : une mort clôt le round du joueur, un silence de plus de 40 s aussi (`roundGap`, plus
  court que la phase d'achat), et le clutch reste une approximation. En VALORANT, le clutch est celui que le jeu annonce
  (Outplayed) ; sans Outplayed, il est **réel** : les morts des deux équipes sont lues dans le killfeed (détecteur
  `killfeed-teams` : la moitié droite de chaque ligne a la couleur de l'équipe de la victime, sarcelle pour celle du
  joueur, rouge pour l'adversaire). Le joueur, resté seul de son équipe face à au moins un adversaire, gagne le round
  en les éliminant (`TeamRounds`) : un 1 contre 1 gagné compte (`clutchMinEnemies: 2` pour suivre le bandeau « CLUTCH »
  du jeu, qui n'apparaît qu'à partir d'un 1 contre 2). Un round
  gagné au spike (désamorcé, explosé) ne se voit pas dans le killfeed : le bandeau « CLUTCH » de fin de round, lu au
  centre de l'écran (gabarit du mot, `templates/valorant/banner_clutch.png`), le rattrape. Gris pour les deux équipes,
  il est rattaché comme un clutch annoncé : au groupe du joueur dont le dernier kill le précède sans mort entre les
  deux (le clutch d'un coéquipier, joueur mort, n'est pas le sien). Un 1 contre 1 gagné au spike reste manqué (pas de
  bandeau). Les rounds sont séparés
  par l'élimination d'une équipe, un silence de 40 s, et surtout le retour des cinq barres de vie alliées pleines en haut
  de l'écran (`round-start`) : dans une vidéo montée, phases d'achat coupées, deux rounds se suivent à 10 s. Mesuré sur
  deux parties en 854x480 (`output/revue/clutch-reel/`, vérité `verite/valorant/`) : morts alliées précision 0,92,
  rappel 0,97 (67 sur 69, le joueur compris) ; clutchs : 2 trouvés pour 2 réels (deux 1 contre 1, aucun 1 contre 2
  dans ces parties), aucun inventé, ni à partir des clutchs de coéquipiers. En haute définition (22/11, trois clips
  Outplayed réels 2580x1080 et 1720x720, plus leurs copies agrandies en 3440x1440) : 5 morts alliées sur 5 et 10 morts
  adverses sur 11, aucune fausse ; pas de partie entière en 1080p ou 1440p sur le disque, clutchs et débuts de round
  non vérifiés à ces définitions (`output/revue/valorant-hd/`). Deux réglages en viennent, mesurés aussi en 480p : la
  durée de vie des lignes (`lineLife`, voir le killfeed dans [Détection](detection.md)) et une tolérance verticale de 20 px de référence au
  lieu de 12 (`matchTolerance` : pendant un flash, le centre lu d'une ligne remonte de 6 px puis revient). Sur
  « Valorant- 44 kills » : morts alliées 69 sur 69 au lieu de 67, toujours 6 fausses ; 9 morts adverses de plus,
  toutes de vraies lignes vérifiées à l'image. Partie entière 3440x1440 du 22/11 (Sunset, vérité relevée à l'image,
  `verite/valorant/FTHR_*.yaml`, `output/revue/valorant-hd/partie-1440p/`) : les murs orange et bruns du décor passaient
  pour du rouge adverse, la bande d'une ligne adverse s'y fondait et n'avait plus la hauteur d'une ligne. Une bande de
  hauteur impossible est désormais relue au rouge « franc » (`enemyStrict` : bleu proche du vert ; les murs, même
  éclairés, ont 25 à 40 de bleu de moins que les bandes) ; la lecture habituelle ne change pas (l'écran vert de la mort
  du joueur teinte les bandes rouges : appliqué partout, ce rouge franc datait 3 morts adverses 2 s trop tard en 480p).
  L'incrustation « Erreur de tir » (option d'affichage du jeu, que des joueurs gardent) passe sous la quatrième ligne :
  son trait blanc et son libellé coupaient la bande de la victime en deux ; une ligne de pixels presque toute blanche
  prise entre deux lignes de la même équipe compte avec elles (`textRows`, 4 px de référence). Sans incrustation, rien
  ne change. Partie 1440p : morts adverses 28 → 34 sur 35, morts alliées 39 sur 42 ; fausses 14 → 10 (décor : dôme d'une
  capacité, mur rose). En 480p, deux morts adverses datées 0,2 et 0,8 s plus tôt, au moment exact où leur ligne
  apparaît (vérifié à l'image) ; sur les clips HD, mêmes événements. Une mort sépare toujours deux kills rapprochés en
  deux clips. Sans aucune mort annoncée (`deathEvent` vide, ou jeu sans Outplayed ni killfeed lu), rien de tout ça ne
  s'applique.
  Désactivable par une case de la fenêtre de montage ou `--no-rounds`.
- **Kills à la capacité écartés** (`skipAbilityKills`, activé dans le profil VALORANT) : un kill fait avec une molly,
  une flèche, un drone… ne montre ni le tir ni la cible sous le réticule. Il est reconnu à ce que le compteur de
  munitions (détecteur `ammo-counter`) ne voit **aucune balle** de 1 s avant le kill à 0,3 s après ; un couteau aussi.
  Sans compteur lu, rien n'est écarté (le son seul se trompait sur 1 kill au fusil sur 61). Mesuré sur 61 kills au fusil
  de deux parties 854x480 : aucun écarté ; aucune de ces parties n'a de kill à la capacité du joueur, ce qui est
  vraiment reconnu reste donc à mesurer. Remesuré le 30/12 sur 14 parties 3440x1440, killfeed relu à l'image : les 13 kills à
  la capacité reconnus, mais 14 kills à l'arme écartés à tort, presque tous avec une mitrailleuse au skin turquoise et clair
  derrière le compteur ; après correction, 12 des 14 sont gardés (restent un kill échangé contre la mort et un tir de sniper). Les kills restent dans la session, les statistiques et la recherche, mais un
  montage parti de la recherche les écarte aussi ; un kill forcé ou épinglé dans la frise est monté quand même. Un multi-kill garde son
  importance et ses autres kills. Case « Écarter les kills à la capacité » de la fenêtre de montage (profils qui lisent
  le compteur), `--ability-kills` pour les garder, `--skip-ability-kills` pour les écarter.
- **Variantes** (`variants`) : une douzaine de plans sont calculés (échelle de la grille, place de la drop) et seul le
  mieux noté est rendu, à condition de garder presque tous les clips du plan de base et de le battre nettement.
- **Drop et accroche** : le plus beau groupe tombe sur la drop, le deuxième ouvre le montage (`--no-hook` pour s'en
  passer), là où le spectateur décide de rester. L'ordre est celui du joueur (`KeyShots`) : plusieurs one taps à la tête
  d'affilée, plusieurs tirs à la tête propres (3 balles au plus), un one tap à la tête, un tir à la tête propre, plusieurs
  tirs à la tête moins propres, un autre tir à la tête, un double kill sans tir à la tête, le reste. Un flick franc fait gagner un niveau. L'ace, le clutch et
  la taille du combat ne départagent que deux kills du même niveau, avant le nombre
  de balles : le plan ne les montre pas. Un ennemi mal visible
  (sous 0,8 sur 1, `picture`) ou une mort du joueur aussitôt après passe derrière tout le reste ; un tir à la tête
  lointain, derrière ceux qu'on voit bien. Dans un jeu où ni les tirs à la tête ni les balles ne sont connus, le rang
  décide comme avant. Le plan le plus long d'avant la drop, quand il dépasse nettement les autres (1,5 fois), prend le plus
  beau kill suivant : on le regarde autant que la drop. En ordre chronologique, le passage de la musique est choisi pour
  qu'un des trois plus beaux kills tombe sur la drop, sinon un tir à la tête bien visible, sinon le mieux classé, sans
  perdre de groupe ; l'ouverture, elle, reste le premier kill de la partie.
- **Musique depuis le début** (`cuts.fromStart`, `--from-start`, case de la fenêtre de montage retenue pour chaque
  musique dans `~/.highlights/music.json`) : le montage part du premier temps de la musique au lieu du passage le plus
  intense autour de la drop. Pour les musiques qu'on reconnaît à leur intro. Une musique peut avoir plusieurs drops
  (Spitfire : 0:23 et 4:15) : la drop retenue est alors la plus forte de celles qui tombent dans le montage.
- **Une emphase par plan** (`effectDensity`, `--effects sober|balanced|heavy`) : au rythme normal, un plan reçoit un
  ralenti *ou* un zoom, jamais les deux. Le ralenti va aux plans forts — drop, multi-kill visible à l'écran, accroche —
  et les autres prennent le zoom. `sober` ne garde que le ralenti de la drop, `heavy` remet tout partout.
- **Compteur de kills** (désactivé par défaut ; « Compteur de kills à l'écran » du dialogue, `--kill-counter clip|montage`,
  `text.killCounter` d'un profil) : « 1… 2… 3… » à chaque kill, tenu jusqu'au suivant, puis ACE (doré, sous le nombre)
  sur le dernier kill d'un groupe qui finit un ace. `clip` : compté dans chaque plan (un multi-kill fait 1, 2, 3) ;
  `montage` : cumul sur tout le montage, le total restant affiché d'un plan à l'autre. En 9:16, en haut à droite à
  côté du kill feed recollé (à gauche si le HUD recollé du profil occupe ce coin), dans la zone sûre de la plateforme.
- **Bandeau du score des rounds** (VALORANT, désactivé par défaut ; case « Bandeau du score des rounds » du dialogue,
  `--round-score`, `text.roundScore` d'un profil) : un petit cartouche « ROUND 13 » au-dessus de « 7 – 5 » (équipe du
  joueur en sarcelle, adversaire en rouge), tenu tout le plan. C'est le score au moment du kill, donc du round que le
  kill joue : le HUD ne passe au score suivant que quelques secondes après le kill qui gagne le round. Le score est lu
  dans la barre du haut du jeu par le détecteur `round-score` (avec ou sans Outplayed, qui ne le transmet pas) : chaque
  nombre de 0 à 30 est composé à partir des chiffres (`templates/valorant/score/`) et comparé à toute la zone de chaque
  côté du chrono, puis les deux côtés sont décodés ensemble (Viterbi : un round à la fois, d'un seul côté), ce qui
  corrige les lectures ratées sur un ciel clair, un flash ou l'écran de fin. Il émet un `round-won` ou `round-lost` par
  round. Mesuré sur deux parties 854x480 (`output/revue/bandeau-score/`) : 98 à 99 % des images lues d'un côté disent le
  score décodé, 48 changements de score sur 48 justes (vérifiés à l'œil avant et après chacun), aucun faux, fins 13-10
  et 12-13 comme les tableaux de fin ; mêmes résultats avec une image toutes les 2 s. 2 img/s en décodage logiciel (images clés si elles tombent chaque seconde).
  En haute définition (22/11, trois clips Outplayed réels 2580x1080 et 1720x720 en 21:9, et leurs copies agrandies en
  3440x1440) : score de départ (3-3, 1-3, 2-3) et changement de score après l'ACE justes partout, aucun faux. Sur une
  partie entière 3440x1440 (22/11, de 9-4 à 13-10), les nombres de deux chiffres étaient mal lus (« 10 » pris pour
  « 13 », « 11 » pour « 17 ») et le décodage enchaînait les rounds fantômes : 21 faux changements. L'écart entre les
  deux chiffres varie d'un pixel selon le « 1 » et la réduction : 3, 4 et 5 px sont essayés (`gapSlack`). Après : 23
  changements sur 23 (score de départ compris), aucun faux ; zones réelles 480p et 1440p dans les tests (`RoundScoreTest`). Le décodage
  peut aussi sauter d'un coup vers n'importe quel score (`jumpCost`), sans compter de round : un replay regardé après
  la partie (29/11 : 13-3 puis 8-0 et 2-0) passait sinon pour un retour à 0-0 suivi de 10 rounds gagnés ; 16
  changements sur 16 après. En 9:16, centré en haut sous la barre du HUD recollée, à 10 % du haut au moins et dans
  la zone sûre, entre le compteur de kills (coin) et les libellés DOUBLÉ/TRIPLÉ (25 %) ; dans les autres formats, posé
  sur le chrono du jeu. Rien pour une capture sans score lu ni pour l'ouverture vitrine.
- **Effets** (désactivables : `--no-zoom`, `--no-flash`, `--no-slowmo`, `--no-text`) : zoom punch, ralenti ×0,5 sur le
  kill (seulement s'il tient dans le plan), textes « DOUBLÉ / TRIPLÉ », fondu au noir final. Le ralenti s'installe par
  paliers avant le kill et le plein régime revient exactement sur un temps, au lieu d'un changement de vitesse net ;
  sur le kill de la drop seulement (`slowMotion.interpolateDrop`), de vraies images intermédiaires sont calculées au lieu
  de répéter celles de la source : à demi-vitesse, une capture à 60 img/s n'en a que 30 différentes par seconde. Environ
  30 s de rendu en plus par format, rien en aperçu ni pour une capture à 120 img/s ; `slowMotion.interpolate` le fait
  sur tous les ralentis (bien plus lent). Le flash blanc ne tombe qu'aux coupes fortes — nouvelle section, drop, multi-kill
  (`--flash-every-cut` pour toutes) ; `zoom.onEveryKill: false` réserve le zoom au kill calé sur le temps.
- **Son** : musique au premier plan ; le jeu remonte sur les kills. C'est l'écran qui compte : le micro reste au niveau
  du jeu, sans rien décider du montage. Avec `--reactions` (`montage.reactions`, case « Mettre en avant les
  réactions » du dialogue), voix et rires sont montés, la musique baisse pendant qu'on les entend et le plan dure
  jusqu'à la fin de la phrase. Pendant un ralenti, le son du jeu n'est **pas** étiré avec l'image (le timbre d'un tir s'y
  déliterait) : il joue à sa vitesse puis s'efface, la musique porte la fin du plan (`audio.slowMotion` : `natural` par
  défaut, sinon `stretch` ou `mute`). Tous ces changements de volume montent et descendent en fondu (`audio.duckAttack`,
  `audio.duckRelease`), sinon la marche s'entend plus que ce qu'elle met en avant ; le son d'un kill (ou d'une phrase,
  avec `--reactions`) déborde un peu sur le plan suivant (`audio.bleed`). L'équilibre jeu / musique se règle dans le dialogue du montage
  (`audio.balance`, `--balance`, de -1 à 1 : ±6 dB par cran, jeu et musique en sens opposés). En mode « kills
  seulement » (`audio.game: kills`, `--game-audio kills`), on n'entend du jeu que le son du kill — tir, notification —
  et la musique baisse dessous pour le laisser passer (`audio.musicUnderKill`).
  « Couper les voix » (`audio.muteVoices`, `--no-voices`) ne garde que la piste du jeu : ni micro, ni chat vocal. Le choix est
  retenu pour les montages suivants, celui de la soirée compris. Elle est
  retrouvée à l'écoute autour de chaque plan (`GameSound`), pas à son nom : dans les parties VALORANT enregistrées par
  FTHRClips avec SteelSeries Sonar, le jeu est sur « Gaming », « Chat » ou « Microphone » selon la partie, et change même de
  piste en cours de route. Le jeu est en vraie stéréo, les voix en mono : la piste stéréo est gardée, et
  remontée si elle a été enregistrée trop bas (tirs vers −30 dB dans ces parties : on n'entendait que la musique). Une capture à piste
  unique garde ses voix, mêlées au jeu, et une capture sans piste du jeu ne laisse que la musique : les deux sont dites
  avec le résultat. L'option s'exclut avec « Garder mes réactions » et ne touche pas au montage des réactions.
  Deux réglages de volume : la musique est ramenée au même niveau d'un morceau à l'autre avant le mixage
  (`audio.levelMusic`, `MusicLevel` ; les 20 musiques de test vont de −3,9 à −18,6 LUFS), puis le montage fini est mis à
  `loudnessLufs` en mesurant le vrai rendu (`LoudnessMaster` : gain et limiteur, sur un son sans perte). Avant, les six
  montages de décembre sortaient à −12,0 / −12,6 LUFS au lieu de −14 ; mesuré depuis : −14,1, crête −3,5 dB.
- **Note du montage** : chaque rapport porte une note qui mesure ce que le moteur prétend faire — kills sur un temps,
  temps accentués, sobriété des effets, variété des clips, durée occupée, plans plus courts dans les sections intenses,
  absence d'image gelée, et trois mesures des temps morts : délai avant le premier kill (sans reproche jusqu'à 2 s,
  nul à 6 s), plus long passage sans kill (4 s, puis nul à 10 s) et part de chaque plan passée hors de l'action (loin
  de tout kill et de toute réaction gardée). Deux de plus depuis le 28/12 : ennemi visible aux kills (`image`) et
  contraste entre plans longs et plans rapides (`relief`). Ces mesures pèsent aussi dans le choix entre les variantes du plan. Elle
  ne dit pas si un montage est beau ; elle sert à comparer deux versions du moteur sans les
  regarder l'une après l'autre. Un critère qu'on ne peut pas mesurer sur un montage donné (`-` à l'affichage) sort de la
  moyenne au lieu d'y entrer à 1.

  ```powershell
  & $app score output\a\partie_killmontage.json output\b\partie_killmontage.json
  ```

- Réglages détaillés : section `montage:` d'un profil (voir `core/.../model/Montage.kt`), notamment `cuts:` (durées
  visées par intensité `low`/`mid`/`high`, `maxBeats`, `minLead`/`minTail`, `dropPosition`, `dropLead`).

### Corriger le plan : écarter, forcer, épingler un kill

Quand le planificateur se trompe sur un kill (un faux kill, le mauvais sur la drop, un beau kill écarté), on corrige le
plan au lieu de tout relancer à l'aveugle.

- **Dans l'application** : depuis le 20/11, l'étape 3b du parcours (voir plus haut) ; la frise décrite ici n'existe plus.
  Elle montrait la musique (volume de
  chaque temps, sections, drop) et les plans placés dessus, une vignette par groupe de kills, chaque kill en trait ; les
  groupes que le plan écarte sont listés dessous. Clic sur un plan : l'écarter ; clic sur un trait : ouvrir le
  **calage du kill à l'image** (voir plus bas, et de là l'écarter seul) ; clic sur un groupe écarté : le forcer dans le montage ; glisser un groupe sur la drop : l'y épingler ; un
  nouveau clic annule. Glisser un groupe (placé ou écarté) sur **n'importe quel temps** de la frise l'y épingle : un
  trait blanc et l'instant montrent le temps visé pendant le glisser, le plan est recalculé au lâcher et le kill tombe
  sur ce temps (la tête ronde marque l'épingle). Chaque épingle est rappelée sous la frise ; un clic dessus la retire et
  replanifie. Une épingle impossible (deux groupes sur le même temps, moment de la musique hors du montage) est dite en
  rouge, le dernier plan reste affiché. Chaque correction (écarter, forcer, drop, épingle, calage, tout annuler)
  recalcule le plan aussitôt, sans réanalyser (inspection des kills en cache : quelques secondes) ; **Replanifier**
  reste pour relancer à la main. « Créer le montage » rend le plan corrigé.
- **En ligne de commande** : `--plan` affiche le plan sans rendre, avec la désignation de chaque kill
  (`capture@instant`, à une seconde près) ; `--exclude`, `--force` (répétables), `--drop` et `--pin capture@instant=0:42`
  (le kill tombe sur le temps du morceau le plus proche) le corrigent.

  ```powershell
  & $app montage partie.session.json --music son.mp3 --plan
  & $app montage partie.session.json --music son.mp3 --exclude partie.mp4@40:00.6 --drop partie.mp4@38:36.3
  ```

**Caler un kill à l'image.** La détection (Outplayed, killfeed, compteur de munitions, son du tir) se trompe parfois de
quelques images, et le temps détecté d'une musique peut lui-même être un peu décalé. Clic sur le trait d'un kill dans
la frise : toutes les images de la capture une demi-seconde avant et après le kill (instants exacts lus par FFmpeg,
`showinfo`), l'image choisie entière et en grand, ← → pour avancer d'une image, Entrée pour appliquer.
L'image choisie devient l'instant qui tombe sur le temps (`MontageConstraints.anchors`, refusé à plus d'une seconde de la
détection). « Kill par rapport au temps » pose le kill une ou plusieurs images après (+) ou avant (−) son temps quand
c'est le temps qui est décalé (`beatShifts`, ±250 ms au plus) : les coupes restent sur les temps, chaque plan garde sa
longueur. Le plan est recalculé aussitôt ; un kill calé à la main a un trait orange, un kill déplacé par un décalage
appris un trait blanc. En ligne de commande : `--anchor capture@instant=3:12.483` et `--beat-shift capture@instant=+17ms`
(répétables ; la désignation reste l'instant détecté, celui que `--plan` affiche).

**Kill ici, à l'écoute.** Le même panneau a aussi l'ergonomie de l'outil de la drop : le son du jeu ±2 s autour de la
détection (forme d'onde, images de la bande en repères, détection en gris, hors de ±1 s assombri), un curseur qu'on place
d'un clic ou d'un glisser, par image (← →) ou par 10 ms (Maj+← →), ou en tapant l'instant (`m:ss.mmm`).
**Écouter** (Espace) et **Depuis 1 s avant** (R, arrêt 1 s après le curseur) jouent l'image et le son de la capture dans
le panneau (lecteur intégré) ; **Marquer ici** (M) pose le curseur sur l'image montrée ; **Kill ici** (Entrée) pose le
calage (même contrainte `anchors` que le choix d'une image, donc même apprentissage par source) et recalcule le plan.

**Repères.** Le même curseur pose d'autres repères sur la capture (« Repères : » sous la forme d'onde), chacun
contrainte du plan, recalculé aussitôt, visible sous la frise (« Repères (clic : retirer) ») :
- **Le plan commence ici** / **Le plan finit ici** (« Couper ici ») : bornes du plan du kill dans la capture. Le plan garde
  sa longueur : la partie d'avant ou d'après le kill est ralentie ou accélérée pour remplir sa place, ×2 au plus ; une zone
  trop courte est refusée avec un message qui dit combien il faut (jamais de coupe silencieuse). Pas de coupe dans
  l'attente ni de passage vitrine autour d'un plan qui a des repères.
- **Début de section ici**, puis **Fin ici : section sans kill** : passage jamais montré (un temps mort, un menu) ; un kill
  détecté dedans est écarté, et un plan qui le recouvrirait commence après ou finit avant.
- **Fin ici : section à garder entière** : un plan qui en montrerait une partie la montre toute (sa borne va au bord de
  la section, partie accélérée ×2 au plus).

En ligne de commande : `--cut capture@instant=31:40.2..31:42.9` (« =31:40.2.. » ou « =..31:42.9 » pour un seul bord),
`--skip capture@1:02.5..1:10`, `--keep capture@1:02.5..1:04` (répétables). Les coupes posées s'enregistrent
(`<sortie>\sessions\kill-cuts.json`) : à partir de 8 coupes concordantes d'un profil (écart médian ≤ 0,3 s), la longueur
préférée avant et après le kill oriente la place du kill dans ses plans (`app gouts` la montre, `app gouts --reset-cuts` et
le bouton « Oublier les longueurs apprises » l'oublient).

  ```powershell
  & $app montage partie.session.json --music son.mp3 --anchor partie.mp4@31:41.392=31:41.309 --beat-shift partie.mp4@31:41.392=+17ms
  ```

**Calages appris.** Chaque montage rendu avec des kills calés note, par kill, sa source de détection (« détecteur/recalage » :
`game-events/ammo-counter`, `killfeed/kill-confirm`, `…/shot-sound`, `…/event`), l'écart choisi, la musique et le temps
(`<sortie>\sessions\kill-timing.json` ; un kill recalé remplace sa correction précédente). Deux choses s'apprennent
(montage.learnTaste) : le retard d'une source par profil (8 calages au moins, écart à la médiane ≤ 40 ms, médiane ≥ 10 ms,
bornée à ±200 ms) appliqué aux kills de cette source ; et le décalage des temps d'un morceau (3 calages concordants à
30 ms près, borné à ±120 ms) appliqué à tous ses plans. Un kill calé à la main n'est jamais déplacé par ce qui est appris.
Écran « Ton style » (« Voir le détail ») : carte « Calage des kills » et « Oublier les calages appris » ; `app gouts` les liste,
`app gouts --reset-timing` les oublie (fichier mis de côté, pas effacé).

**Montage sur la musique.** L'étape 3 du parcours du montage (la même fenêtre). Le premier calcul regarde chaque kill :
l'écran montre l'étape en cours (« kill 95/216 »), le pourcentage, le temps écoulé et restant, et **Annuler** arrête tout.
Quand c'est fini, « ✓ Prêt en … » s'affiche à côté des boutons d'écoute ; fenêtre en arrière-plan, son titre donne le
pourcentage et son bouton clignote dans la barre des tâches. Mesuré le 30/12 sur 216 kills de 14 parties VALORANT : 2 min 13 la
première fois, 3 à 5 s ensuite (les kills déjà regardés sont gardés). Au-delà de 40 plans, la vidéo est rendue par
groupes de plans puis assemblée sans perte : la mémoire prise ne dépend plus du nombre de kills. Deux temps :
1. **3a, où mettre les kills** : une frise qui suit la musique (la tête de lecture reste en place, le morceau défile
   dessous), avec le morceau entier au-dessus pour s'y déplacer. L'onde est en deux couleurs : les graves en foncé, pour
   voir la grosse caisse. Trois lignes : **Kills**, **Coupes**, **Vitrine** (passages sans kill). L'algorithme propose des
   repères au départ, tirés du placement automatique (pastilles foncées ; pleines une fois touchées). Pour les changer :
   - **taper en rythme** : Espace pour écouter, puis **K** à chaque kill voulu et **C** à chaque coupe voulue. K ajoute
     des kills sans toucher à ceux qui sont là (taper sur un kill déjà posé le garde, sans doublon) ; C remplace les coupes et transitions que la prise recouvre, de la
     première tapée à la dernière. Une prise s'annule d'un coup. Les deux peuvent se taper dans la même écoute. À 50 % ou 75 %, le son
     ralentit (plus grave) pour les passages rapides ;
   - **à la souris** : cliquer sur une ligne ajoute, glisser déplace, clic droit retire ; glisser sur la ligne Vitrine
     trace une plage (autant qu'on veut) ;
   - **au clavier** : ← → décalent le repère choisi (ou la tête de lecture), Suppr le retire, Ctrl+Z et Ctrl+Y annulent
     et rétablissent. Molette : un temps (Maj : quatre) ; Ctrl + molette : zoom.

   Les kills se calent sur la **batterie** entendue (par défaut), le temps, la moitié, le quart, ou rien (« Caler sur » ;
   Alt : à l'instant exact). Sur la batterie, un kill tapé tombe sur la frappe visée, cherchée surtout juste avant la
   touche (on tape 16 à 28 ms en retard, 80 au plus) ; sans frappe à portée, il reste où il est. C'est ce qu'il faut aux
   rythmes que la grille ne suit pas : « DRIP » frappe en 3-3-2 (6,39 / 6,76 / 7,14 / 7,39 s). Un morceau dont les
   instruments ne sont pas séparés se cale sur le temps. Une coupe
   tapée au clavier se cale pareil ; une coupe et une plage de vitrine posées à la souris vont où on les met, même entre
   deux temps, avec un léger aimant tout près d'un temps.
   Une coupe demandée passe toujours avant celles de l'application, même entre deux kills à moins d'un temps. Deux coupes
   sans kill entre elles donnent un passage sans kill ; une coupe à l'instant même d'un kill ouvre le plan sur ce kill.
   Une plage de vitrine laisse deux temps avant et après chaque kill : ce qu'il en restera est en plein, le reste en pâle,
   et une plage qui n'apparaîtra pas du tout est en pointillés, avec un avertissement. Un kill choisi peut
   passer **au ralenti**, une coupe devenir une **transition** (whip pan) ; des kills rapprochés donnent un multi-kill
   tout seuls. Avec plus de repères que de kills, les repères en trop (ceux où la musique frappe le moins) sont
   entourés : ils deviennent des **plans de vitrine**, ou restent vides (**Les laisser vides**). **Tout remettre en auto**
   revient à la proposition. En ligne de commande : `--mark kill@0:31.200` (et `multi@`, `cut@`, `slow@`,
   `transition@`), `--showcase-at 0:22.900..0:24.810` (répétable), `--extra-marks showcase|empty`.
2. **Placer les plans →** : l'algorithme choisit **quel kill va sur quel repère** (`IntentLayout`) : les multi-kills
   sur les repères « multi-kill », puis là où des repères voisins ont le même écart que leurs kills dans la partie
   (à ±15 % de vitesse près : chaque kill tombe alors exactement sur son repère), puis sur les repères rapprochés
   (à un temps ou moins ; une longue rafale s'ouvre sur
   un multi-kill, qui prend un repère par kill et montre tous ses kills, puis continue en kills seuls ; sans assez de
   place avant elle, elle n'a que des kills seuls), les meilleurs kills sur la drop et
   les repères qui frappent le plus. Puis il construit les plans autour (`KillLayout`) : chaque kill exactement sur son
   repère, un début de plan à chaque coupe, la vitrine sur sa plage et sur les repères en trop, des ralentis et des
   transitions **seulement** là où sont leurs repères. Deux kills à moins d'un temps : un plan court pour le second
   (la coupe 50 ms avant lui), ou un seul plan s'ils viennent de la même capture et que leur écart réel correspond à
   150 ms près. Jamais d'erreur.
   **3b, les plans** : la même frise, avec l'image de chaque plan sous l'onde et un trait orange à l'instant de ses kills.
   **Glisser un plan** sur un autre les échange ; un kill de la liste du bas glissé sur un plan prend sa place ; clic
   droit retire le plan ; **Un autre kill ici** écarte le kill et le repère prend le meilleur suivant
   (`--put 3=capture@7:00.000` en ligne de commande) ; « + » sur une coupe ajoute un passage sans kill. Annuler s'arrête
   à l'entrée en 3b ; les onglets 3a et 3b passent de l'une à l'autre. L'ancienne pose de kills nommés reste en ligne de
   commande : `--kill-at capture@kill=0:31.200`.
Le réarrangement des plans à la main (bornes, ordre, longueur) est la prochaine étape.

**Apprendre d'où vous posez vos kills.** Chaque **Placer les plans** enregistre la proposition automatique et vos
repères finaux (`<sortie>/sessions/kill-layout.json`) : repères « kill » déplacés (d'où vers où), ajoutés, retirés,
coupes, ralentis, transitions et vitrine, et le contexte musical de chaque instant (temps le plus proche et écart en ms, contretemps, attaque de note, force du temps,
section, avant ou après la drop, kills dans la mesure). Après au moins 3 montages qui concordent (chaque goût vérifié
« une de côté » : appris sans un montage, prédit-il ce montage ?), la proposition automatique de l'étape 1 suit :
l'écart préféré au temps (entre 10 et 120 ms, dispersion ≤ 30 ms), la préférence pour les temps qui frappent, et la
densité (plus serré ou plus espacé, ×0,7 à ×1,5 sur la durée visée par kill). Jamais par-dessus un kill posé à la
main. Les kills retirés et ajoutés nourrissent les goûts par sorte de kill (multi-kill, tête, one tap…). Contretemps
et kills après la drop sont montrés, pas encore appliqués. **Goûts appris** le dit en clair (« Vous posez vos kills
~25 ms après le temps : appliqué ») ; **Oublier…** (ou `app gouts --reset-layout`) met le fichier de côté. Démo à goût
caché (`LayoutTasteTest`) : un goût net ou flou (le temps fort 6 fois sur 10, ±15 ms) est appliqué dès le 3e montage ;
sans goût ou au hasard, rien ne s'applique.

**Kill sur ce moment de la musique.** Pour réarranger les kills sur la musique : clic sur le trait d'un kill dans la
frise, puis **Sur la musique…** : l'outil d'écoute du morceau (le même que pour la drop : forme d'onde, son, curseur
qu'on glisse en écoutant, `m:ss.mmm`, ±10 ms, ±1 temps, « Depuis 2 s avant »), le curseur là où le kill tombe
aujourd'hui. **Poser le kill ici** (Entrée) l'épingle à cet instant du morceau : il y tombe **exactement**, même entre
deux temps (le temps le plus proche porte son plan, le kill est décalé de l'écart, les coupes restent sur les temps) ;
les autres kills sont replacés autour. **Revenir au placement auto** retire l'épingle (comme un clic sur sa puce). En
ligne de commande : `--pin partie.mp4@52:38.600=0:44.335`. Deux kills au même instant (au même temps) : refusé, comme
avant. Chaque montage rendu note où vous posez vos kills (`<sortie>\sessions\kill-pins.json` : écart au temps, force du
temps et de ceux de son plan) ; à partir de 8 kills, deux choses s'apprennent, chacune seulement si la validation « une
de côté » la confirme : un **écart régulier au temps** (« juste avant le temps », dispersion ≤ 30 ms, 10 à 120 ms),
appliqué aux morceaux sans écart à eux, et une **préférence pour les temps qui frappent**, qui oriente le placement
automatique. « Goûts appris » (carte « Calage des kills ») et `app gouts` les montrent ; `app gouts --reset-pins` les
oublie.

**Poser la drop à l'oreille.** La drop détectée peut tomber à côté de celle qu'on entend (« Rome Is Burning » : détectée
à 0:31.474, alors que la basse entre après un silence à 0:30.523, deux temps plus tôt). Clic sur la marque **DROP** de la
frise : la forme d'onde du morceau entier et celle des 6 s autour du curseur (temps détectés en repères, drop détectée en
gris), le son du morceau, un curseur qu'on place d'un clic ou d'un glisser, au clavier (← → 10 ms, Maj+← → un temps) ou
en tapant l'instant (`m:ss.mmm`). **Écouter** (Espace) joue depuis le curseur, **Depuis 2 s avant** (R) rejoue la montée
et la drop, **Marquer ici** (M) pose le curseur sur ce qu'on entend pendant l'écoute, **La drop est ici** (Entrée) la
retient pour ce morceau (`<sortie>\sessions\music-drops.json`, clé nom + taille comme le ressenti) et recalcule le plan.
Elle remplace la drop détectée à tous les montages suivants sur ce morceau, « depuis le début » compris ; la marque
devient « DROP (posée à la main) ». L'instant devient un temps : le temps détecté le plus proche y est amené et ses
voisins suivent en s'atténuant sur 8 temps (la grille est recalée là, pas ailleurs), puis une section commence sur lui :
le kill de la drop et les coupes autour restent ensemble sur ce qu'on entend. **Revenir à la détection** l'oublie.
Écran « Ton style » (« Voir le détail ») : carte « Drops posées à la main », une ligne par morceau avec **Oublier**. En ligne de commande :
`--drop-at 0:30.523` (retenue comme dans l'application ; `--drop-at auto` l'oublie), `app gouts` les liste,
`app gouts --reset-drops` les oublie toutes (fichier mis de côté).

  ```powershell
  & $app montage partie.session.json --music "Rome Is Burning.mp3" --drop-at 0:30.523
  ```

**Drops apprises.** Chaque drop posée garde où la détection la mettait, où vous l'avez posée et les mesures de chaque
temps du morceau (`<sortie>\sessions\drop-learning.json`, une par morceau). Deux choses s'apprennent (montage.learnTaste),
pour les morceaux dont vous n'avez jamais posé la drop :
- un **écart régulier** de la détection (par exemple toujours deux temps trop tard) : appliqué à partir de 5 morceaux
  dont 80 % ont exactement le même écart en temps, le reste en ms à 30 ms près (borné à 4 mesures et ±120 ms) ;
- un **choix de la drop réappris** : une note par temps (montée du volume, creux juste avant, attaque, saillance, début
  de section et son intensité, premier temps de mesure, drop de la règle actuelle), dont les poids sont réappris pour
  rendre vos drops les plus probables. Il ne sert qu'à partir de 6 morceaux, et seulement s'il retrouve, en validation
  « une de côté » (appris sans le morceau, testé dessus), plus de vos drops que la règle actuelle.

Une drop posée à la main n'est jamais remplacée par ce qui est appris ; une drop apprise est marquée « DROP (apprise) »
dans la frise. Écran « Ton style » (« Voir le détail ») : nombre de drops posées, écart moyen, état des deux apprentissages et
**Oublier ce qui est appris des drops** (fichier mis de côté, les drops posées restent) ; `app gouts` les montre,
`app gouts --reset-drop-learning` les oublie.

- Un kill exclu sort de son groupe (un triplé devient un doublé) ; un groupe forcé prend la place du moins bon groupe
  que rien n'impose ; épinglé sur la drop, il y tombe (en ordre chronologique, les moins bons groupes joués avant lui
  cèdent leur place). Une correction impossible (kill introuvable, plus de place, pas de drop dans le passage retenu,
  temps hors du montage) arrête le plan avec un message qui nomme le kill : jamais un montage qui l'ignore en silence.

## Monter sur la musique : les notes qui ressortent

La grille des temps vient de la pulsation du morceau (la grosse caisse). Mais ce qu'on entend, ce sont les notes qui
ressortent : dans l'intro de « Rome Is Burning », le piano joue une phrase de 8 temps dont deux notes jaillissent (un mi
au temps 0, un fa au temps 6, jusqu'à +33 dB), au milieu de petites notes régulières. Le moteur les repère sur n'importe
quel morceau, sans réglage par musique :

- Saillance de chaque temps (`MusicAnalysis.salience`) : la montée du volume à l'attaque comparée à celle des temps
  voisins (8 de part et d'autre), et le niveau du temps face au plus fort alentour. Sur une drop à grosse caisse
  régulière, aucun temps ne ressort (0 % sur deux morceaux) ; sur « Rome Is Burning », toute la phrase du piano.
  Le journal l'affiche (« Moments qui ressortent (notes + changements de son) : intro 5+2/18 … »).
- Changements de son : un temps dont le spectre s'écarte de celui d'avant au moins trois fois plus que d'habitude
  alentour, durablement (pas un bruit d'un seul temps, ni le retour à la normale après lui). Un instrument qui entre, une
  voix, une coupure avant la drop. 9 à 50 par morceau sur six morceaux, presque tous à l'intérieur des sections. Ils
  comptent comme les notes : coupe calée juste avant, kill dessus.
- Le rapport du montage dit pour chaque plan si son kill tombe sur un de ces moments (`onMusicMoment`). Au rythme rapide,
  sur une minute : 9 moments sur 10 reçoivent un kill (« Fortunate Son »), 16 sur 19 (« Rome Is Burning »), 25 sur 38
  (« R2D2 »).
- Ouverture vitrine (`showcase`, désactivée par défaut ; case « Ouverture vitrine » ou `--showcase`) : comme les kill
  montages de référence, le montage s'ouvre sur des plans sans kill (8 s au plus, `length`, deux temps chacun,
  `shotBeats`), sur les temps de musique qui précèdent : le joueur qui avance, l'arme en main. Chaque passage est pris
  juste avant le plan d'un kill du montage (1 s avant ce qu'il montre), au moins 5 s après le kill ou la mort d'avant
  (`afterEvent`). Sa place est réservée dans la durée maximale. Rien si la musique est prise depuis son début. Le critère
  « ouverture » de la note baisse d'autant : le premier kill arrive plus tard, c'est voulu.
- Plans longs coupés dans l'attente (`cuts.jumpCuts`, activé par défaut) : un plan d'au moins 8 temps (`jumpMinBeats`)
  est coupé sur le temps le plus marqué de son attente, à deux temps au moins du kill et des bords. Attente avant le
  kill : la première partie est la même partie 4 s plus tôt (`jumpBack`) ; après le kill : la fin est 4 s plus tard (le
  joueur qui repart). Kills, coupes et longueurs ne bougent pas. Jamais sur la drop, un raccord, un plan ralenti ou
  d'un temps, ni si le saut ferait voir un autre kill ou la mort du joueur (passage calme autour du groupe, morts
  connues seulement). Le rapport le dit pour chaque plan (`jumpCut`).
- Contretemps syncopés (`cuts.offbeatKills`, activé par défaut) : un contretemps qui frappe au moins 1,2 fois plus fort
  que les deux temps qui l'entourent peut recevoir le kill du plan, s'il est mieux noté que le temps retenu (sans le
  bonus du premier temps de mesure) ; les coupes restent sur les temps, et la drop sur le sien. Sur 17 musiques, de tels
  contretemps font 0 à 5 % des temps, 11 % sur « Big Dawgs » (hip-hop à 90 BPM) : 9 kills sur 19 y passent au
  contretemps (accent 0,45 → 0,58), 2 sur 30 sur « Spitfire », aucun sur « Rome Is Burning ». Le rapport le dit pour
  chaque plan (`offbeat`).
- Cadence : la longueur des plans vient de l'intensité de chaque section, en continu (de `cuts.low` pour la plus calme à
  `cuts.high` pour la plus intense ; au rythme rapide, de `fast.calm` 1,6 s à `fast.cut` 0,4 s). Les notes ne font que
  placer les coupes : chaque coupe se cale juste avant la note la plus marquante à une demi-longueur de plan, et le kill
  tombe dessus ; sans note à portée, la coupe régulière.
- Un plan ne s'allonge que pour montrer ses kills : le ralenti n'a de place réservée que sur le plan de la drop, et n'est
  gardé ailleurs que s'il tient. Les multi-kills étalés (deux kills à plus de 1,5 s, `montage.splitGap`) deviennent
  plusieurs plans, chacun sur la musique ; le groupe reste entier pour le classement, les aces et les clutchs.
- Le temps du kill d'ancrage préfère les notes qui ressortent, et les rampes qui recalent les autres kills aussi.
- Mesuré sur « Rome Is Burning » (17 parties, une minute depuis le début) : au rythme rapide, un kill tous les 2 temps
  dans l'intro (sur le piano), un par temps dans la drop, contre un toutes les 3,8 s dans la drop avant ; au rythme
  normal, la drop passe d'un kill toutes les 2,9 s à un toutes les 1,6 s.

## Kills posés sur ce qu'on entend : morceaux séparés en pistes

Un morceau séparé en voix, batterie, basse et reste dit bien mieux où un kill a du sens que le morceau entier. C'est
facultatif : l'étape « Musique » du montage (et les réglages) propose un téléchargement d'environ 0,1 Go ; une fois fait,
la case « Poser les kills sur ce qu'on entend » apparaît, cochée, et l'application retient si on la décoche.

L'application sépare le morceau elle-même au premier montage qui s'en sert, sur le processeur, et rien n'est envoyé nulle part.
Mesuré sur un morceau de 93 s : environ 30 s de séparation. Les paroles s'y ajoutent si les « Sous-titres justes » sont
téléchargés, et prennent plus de temps que la séparation. Le résultat reste dans
`<sortie>/sessions/song-parts/<titre>-<taille>/` : les montages suivants ne refont rien. Un morceau de plus de 12 minutes n'est
pas séparé. Sans le téléchargement, ou si la séparation échoue, le montage se fait exactement comme avant.

Pour un morceau séparé, le montage automatique (et le premier des aperçus) garde le passage, la durée et la vitrine
d'ouverture du plan habituel, mais ses kills tombent sur ces repères ; « Sur la musique » les propose aussi à l'étape 1 :

- chaque partie du morceau a le son qui la mène : batterie, claps, voix ou mélodie (sans paroles lues, une voix
  bien plus forte que la mélodie mène aussi : ses attaques portent les kills) ;
- une drop tombe sur la grosse frappe, pas sur le petit coup d'élan qui la précède ; une brève coupure dans les 15 s qui
  suivent une drop n'en est pas une autre, mais une coupure de deux temps en est une si tout repart nettement plus fort ;
- une drop est l'endroit où la basse revient avec la batterie, près de leur plus fort ; il peut y en avoir plusieurs, et une
  drop posée à la main en est toujours une ;
- les 15 secondes après une drop, un kill toutes les 0,42 s au moins ; ailleurs 0,7 s, et 1,6 s dans une partie calme, arrondis
  à 1, 2, 4 ou 8 temps ;
- un morceau sans paroles n'a presque rien avant sa première drop ;
- aucun kill proposé là où rien ne s'entend.

Ces kills viennent en vagues plutôt qu'au même débit partout, comme dans les montages refaits à la main (« DRIP », 31/12) :

- **calme** : quand la batterie portait la partie puis se tait 4 à 20 s, aucun kill jusqu'à son retour. Une intro de moins de
  10 s sans batterie reste vide aussi ; une longue garde ses kills. Seulement si le calme fait moins d'un cinquième du
  montage : dans un court, on ne verrait que lui ;
- **rafale** : un kill par demi-temps pendant les quatre mesures qui montent vers un calme, puis pendant les deux premières
  mesures de la drop. Elle ne prend que les kills en trop, une fois tous les autres repères servis : avec peu de kills, rien
  ne change. Au-dessus de 150 BPM, un kill par temps.

Sur « DRIP » avec les mêmes parties, 0:30 à 0:40,5 passe de 10 à 21 kills (29 dans le montage fait à la main) et le calme de
0:41 à 0:56 de 14 à aucun.

Les meilleurs kills vont aux repères les plus forts (drops, retours de la batterie, entrées, puis refrains, batterie…). Avec
plus de repères que de kills, les plus faibles s'en vont d'abord, sans laisser de grand vide ; avant des claps, le calme cède
presque tous ses kills aux claps. Plus de 5 secondes sans kill
deviennent des plans de partie. Un passage qui a deux fois moins de repères que le plan habituel n'a de kills garde ce plan.

La case décochée, `--no-song-pins` ou `montage.songPins: false` dans un profil reviennent au placement habituel. Les repères ne servent pas aux
montages qui ont leur propre rythme (rapide, onetaps, réactions, morts, chronologique), ni dès qu'un kill est épinglé, décalé
ou coupé à la main.

## Rythme rapide : un kill par temps

**Par défaut, seulement sur les parties rapides de la musique** (`montage.fastParts`, case « Rythme rapide sur les
parties rapides » de « Réglages avancés », `--no-fast-parts` pour l'éviter) : la drop et ce qui suit, si cette partie est
intense (`minIntensity` 0,7 ; « Rome Is Burning » : 0,95 après la drop), quel que soit le tempo. Avant, l'intro et la
montée gardent le rythme du style (Cinématique : plans longs, ralentis) ; après, un kill par temps (deux à 160 BPM et
plus), sans ralenti ni rampe, zoom d'approche vers le réticule. Le rythme rapide part de la drop elle-même (choix de
l'utilisateur du 18/11) : le meilleur groupe y tombe, en plan rapide, sans ralenti (un multi-kill s'étend juste avant
la drop pour y finir). Si une musique passe au rythme rapide sans que vous le vouliez, `--no-fast-parts` ou la case
l'évitent.

**Le rythme suit la musique après la drop** : chaque partie calme qui suit (breakdown, couplet plus doux, outro) revient
au rythme du style, et le rythme rapide reprend quand la musique redevient intense. Les sections de l'analyse font au
moins quatre mesures ; une coupure plus courte au milieu d'une partie intense (la basse de « Big Dawgs » qui s'arrête
deux mesures à 0:20) est repérée à part : une suite d'au moins `calmBars` (2) mesures dont le volume est à `calmDb`
(7 dB) ou plus sous le niveau fort du morceau devient une section calme, au rythme du style. Mesuré sur les 19 musiques
de test : seule cette coupure de « Big Dawgs » descend aussi bas (9,2 dB) ; ailleurs, deux mesures d'une partie intense
ne descendent jamais à plus de 5,8 dB. Avec beaucoup de kills, le montage peut finir avant le retour au calme : 45 kills
d'un plan d'un temps tiennent en 25 s après la drop, et la première partie calme de « Rome Is Burning » arrive 61 s
après la sienne.

**Un kill seul n'est pas tenu plus de 8 s** (`cuts.maxShot`) : dans un passage calme avec peu de kills, un plan montait à
32 ou 44 temps (15 à 16 s sur un kill). Un multi-kill ou une réaction gardée entière peut dépasser. Le kill tenu avant une partie
rapide est l'un des mieux classés ; un faux « ace » (cinq kills sur plusieurs rounds) y passait toujours, les débuts de round lus
à l'image coupent maintenant les rounds.

**Des respirations dans les parties rapides** : le dernier plan de chaque phrase de `phraseBars` (4) mesures est tenu
une mesure entière, avec les effets du style (ralenti compris) ; un meilleur kill y va. Toutes les 8 mesures sur une musique
ressentie rapide, `phraseBars: 0` pour un kill par temps sans pause. Et le seuil d'une partie rapide suit le morceau :
0,12 sous sa partie la plus intense (`nearTop`) si celle-ci n'atteint pas 0,7, pour qu'un morceau doux ait aussi la sienne.

**Garde-fou : peu de kills.** Un plan d'un temps par kill raccourcit le montage d'autant : 3 kills faisaient 1,5 s. Si le
montage au rythme rapide dure moins que `montage.length.min` (12 s), il est refait entièrement au rythme du style.
Au-dessus, le rythme rapide reste, même s'il raccourcit le montage : 10 kills WARDOGS en font 17 à 26 s, et c'est la
version préférée (18/11).

### Ressenti de chaque musique

Aucune mesure du contenu ne sépare seule les musiques qu'on ressent rapides des calmes (mesuré sur 19 musiques). Le
montage apprend donc de vos réponses. Sous le résultat d'un montage kills, une question : « Rythme rapide sur
<musique> ? » **👍 Bien**, **👎 Trop rapide** ou **👎 Pas assez rapide**. En ligne de commande : `app musique-ressenti
MUSIQUE fast|calm|auto` (`auto` efface), et `app musique-ressenti` seul liste les ressentis et ce que le modèle en a
appris. La fin d'un `app montage` rappelle la commande.

- **calm** : jamais de rythme rapide sur cette musique.
- **fast** : rapide dès la drop, aussi dans les parties moyennes qui suivent (intensité à partir de
  `montage.fastParts.fastIntensity`, 0,45 au lieu de 0,7).
- **auto** : la règle par défaut.
- « Bien » confirme ce que le montage a fait : rapide s'il avait des plans rapides, calme sinon.

Les ressentis sont gardés dans `<sortie>\sessions\music-feel.json`, par nom de fichier et taille : une musique copiée
ailleurs garde le sien, une autre version (autre taille) non. Chaque réponse garde aussi les mesures de la musique
(attaques par seconde, toutes bandes puis basses, médiums, aigus ; volume ; part percussive ; tempo), d'où un modèle
appris (régression logistique) qui devine le ressenti des musiques sans réponse. Il ne sert qu'à partir de 8 musiques,
dont 3 de chaque sorte, et seulement s'il classe bien au moins 80 % des musiques qu'il n'a pas vues (validation croisée
« une de côté »). Sinon, la règle par défaut, avec un penchant dès la première réponse : chaque « pas assez rapide » de
plus que de « trop rapide » baisse le seuil des parties rapides de 0,03 sur les musiques jamais notées, et l'inverse
(0,12 au plus, `MusicFeels.lean`). Le jeu de départ connu le 18/11 (rapides : « Rome Is Burning » après la
drop, « R2D2 », « Spitfire », « Doom Eternal », « Big Dawgs » ; calme : « Lose Yourself ») n'est pas versé dans vos
réponses. Il sert de données de test : avec 6 musiques dont une seule calme, le modèle en classe 4 sur 6 en validation
croisée et reste inactif.

Dans une bibliothèque de musiques, un style au rythme rapide partout (`fast: true`, plans d'un temps) préfère les
musiques ressenties rapides (+0,03 sur la note du choix) et évite les calmes (−0,03). Les autres styles n'avancent
rien : le ressenti y règle seulement les parties rapides.

Plus de seuil de tempo (choix de l'utilisateur du 18/11, après des montages côte à côte avec et sans lui) : le seuil des
120 BPM gardait au rythme du style des musiques lentes mais intenses (« Doom Eternal » 103 BPM, « Big Dawgs » 90).
Aucune mesure du contenu (attaques par seconde, part percussive, volume) ne séparait mieux les musiques ressenties
rapides des calmes. Une ancienne configuration qui pose `montage.fastParts.minBpm` se charge encore ; le réglage est
ignoré.
Le rythme rapide forcé (ci-dessous) rend tout le montage rapide.

Case « Rythme rapide » du dialogue du montage kills, `montage --fast` ou `search --montage … --fast` : un kill sur
chaque temps de la musique, sur chaque coup de grosse caisse d'une techno, comme les edits TikTok de référence (plans de
0,37 à 0,67 s en médiane). Tous les kills, chacun son plan (même dans un multi-kill), sans ralenti ni rampe (ils n'ont pas
la place), ni whip pan (200 ms d'image qui file dans un plan de 0,37 s : jugé illisible) ; zoom, flash, flou et couleurs restent. Le kill tombe sur le temps qui ouvre son plan, la
coupe le précède de 0,2 s, et il reste au moins 0,15 s pour voir l'ennemi tomber (`montage.fast` : `minLead`,
`minTail`) : un temps par plan jusqu'à 171 BPM, deux au-delà. Durée visée : 0,4 s par kill (`perClip`).
Zoom d'approche (`fast.zoomApproach` 0,25, sur `fast.zoomApproachLead` 0,2 s ; `zoom.approach` hors rythme rapide, 0 par
défaut) : l'image se resserre vers le réticule pendant les 0,2 s qui précèdent chaque kill, puis retombe avec le punch.
En 21:9, l'ennemi n'est souvent que quelques pixels au fond d'un couloir : il grossit d'un quart au moment du tir.

- Mesuré sur R2D2 (161 BPM) avec deux parties : 45 kills en 19,6 s, 42 plans d'un temps (0,37 s), contre des plans de
  quatre temps (1,5 s, un kill toutes les 1,5 s) au rythme normal. Le marqueur de kill reste lisible à l'image.
- Votre mort n'est pas montrée après un kill (tous les rythmes, morts connues seulement) :
  - moins de 0,6 s après (`skipDeathWithin`), le kill est écarté du montage, sauf si vous l'avez choisi, forcé, épinglé ou
    placé à la main ; il reste dans les statistiques et la recherche ;
  - plus tard, le kill tombe plus loin dans son plan et ce qui reste avant la mort est ralenti au besoin (×0,3 au plus) pour
    finir sur la coupe. Un kill payé trop vite pour remplir le plan de la drop laisse la drop au suivant, sauf si vous l'y
    épinglez. Une fin de plan posée à la main l'emporte.
- Un plan d'un temps ne montre qu'un kill où l'ennemi se voit bien (jeux où la lisibilité se mesure, `montage.picture` : VALORANT).
  Une cible minuscule, dans la fumée ou dans le noir va sur un plan plus long, ou sur deux temps réunis ; faute de place, le
  kill sort du montage, sauf si vous l'avez gardé. Sur des repères (les vôtres ou ceux du morceau écouté), elle échange sa place
  avec un kill bien visible, jamais avec l'ouverture ni un kill mis à la main ; sur les repères du morceau écouté, s'il n'y a pas
  d'échange possible, elle sort du montage avec le repère le plus faible. Pas dans un montage chronologique, où l'ordre décide.
- Dans un dossier de musiques, celles qui gardent des plans d'un temps passent devant (`fast.musicPace`).
- `montage.fast.enabled: true` dans le profil pour l'avoir par défaut.

## Tempo : musiques lues au double

Le tempo est lu par autocorrélation des attaques, avec une préférence pour 120 BPM. Une musique lente aux croches
très régulières peut alors se lire sur ses croches : « Lose Yourself » sortait à 171 BPM pour 86, et passait au rythme
rapide après sa drop. Au-dessus de 140 BPM lus, l'analyse ramène le tempo à la noire quand deux choses se voient à la
fois (`MusicAnalyzer.halvesTempo`) :
- **rien ne bat entre deux temps lus**, dans aucune bande (basses < 220 Hz, médiums < 2,2 kHz, aigus) :
  l'autocorrélation de chaque bande au demi-temps lu reste ≤ −0,1. Une vraie musique rapide a quelque chose entre ses
  temps (charleston, caisse claire, basse) ;
- **la noire est presque aussi nette que le temps lu** (autocorrélation à deux temps lus ≥ 0,85 × celle du temps lu).

Mesuré sur les 19 musiques différentes de `D:\Musique` et de `music sample`. Le « réel » n'est noté que s'il est
établi : tempo publié par plusieurs sources, ou dit par l'utilisateur. Une mesure maison de la battue (grosse caisse et
caisse claire séparées, puis leur alternance) a été essayée : elle se trompait sur des musiques connues (« Fortunate
Son », « R2D2 »), donc elle ne sert pas de référence.

| Musique | Lu avant | Lu après | Réel | Source du réel | Entre deux temps / noire (lu > 140) |
|---|---|---|---|---|---|
| Eminem - Lose Yourself | 171,4 | **85,7** | 86 | piste de batterie de Karaoke-Version (85,7) ; plusieurs bases de données donnent 171, le même doublement | −0,26 / 0,96 → ramené |
| Creedence - Fortunate Son | 132,6 | 132,6 | 132 | analyses publiées (Université de Waterloo 132,7 ; AcousticBrainz 132-133) | — |
| Two Door Cinema Club - Undercover Martyn | 159,9 | 159,9 | 161 | audiokeychain (une seule source) | 0,32 / 0,78 |
| R2D2 | 161,4 | 161,4 | rapide | dit par l'utilisateur ; aucun BPM publié trouvé | 0,02 / 0,73 |
| GO2 - Spitfire | 157,0 | 157,0 | rapide | dit par l'utilisateur ; eurobeat (genre à 150-160) ; aucun BPM publié trouvé | 0,45 / 0,87 |
| Apashe - Rome Is Burning | 126,1 | 126,1 | rapide après la drop | dit par l'utilisateur ; aucun BPM publié trouvé | — |
| Apashe - Menace | 155,0 | 155,0 | non établi | aucun BPM publié trouvé ; rap sur trap, peut-être 77 (à écouter) | 0,12 / 1,12 |
| life kinda sucks | 187,6 | 187,6 | non établi | aucun BPM publié trouvé ; peut-être 94 (à écouter) | 0,24 / 0,72 |
| Meg & Dia - Monster (DotEXE Dubstep Remix) | 140,0 | 140,0 | non établi | dubstep, d'habitude publié à 140 et ressenti à 70 | — (139,7 à la grille de l'autocorrélation, sous 140) |
| BACK2BACK | 124,0 | 124,0 | non établi | — | — |
| HEAVENLY JUMPSTYLE (Slowed) | 111,2 | 111,2 | non établi | jumpstyle (~150) ralenti, cohérent | — |
| Hanumankind - Big Dawgs | 90,4 | 90,4 | non établi | aucun BPM publié trouvé | — |
| KEYGEN CHURCH - Tenebre Rosso Sangue | 88,1 | 88,1 | non établi | aucun BPM publié trouvé | — |
| MokuMoku - You Are Not Invited | 110,2 | 110,2 | non établi | aucun BPM publié trouvé | — |
| Nightcore - Snake Eyes | 131,4 | 131,4 | non établi | — | — |
| RUBIKDICE - MONTAGEM PEGADORA | 110,4 | 110,4 | non établi | aucun BPM publié trouvé | — |
| STORM I | 123,0 | 123,0 | non établi | — | — |
| Time Is Ticking | 101,7 | 101,7 | non établi | — | — |
| Doom Eternal - The Only Thing They Fear Is You | 103,0 | 103,0 | non établi | aucun BPM publié trouvé | — |

Deux boucles synthétiques des tests (grosse caisse à chaque temps, charleston entre) restent à 150 et 170 BPM
(entre deux temps : 0,61 et 0,80). Une seule musique est ramenée : le critère tient sur un seul exemple, d'où des
seuils loin des musiques gardées. Une musique rapide sans rien entre ses temps et à la noire très nette, une boucle de
grosse caisse seule par exemple, serait ramenée à tort.

### Musiques lues quatre temps pour trois

Un rythme syncopé (frappes à 3-3-2) peut se lire à 4/3 de son tempo : « DRIP » de BABYMONSTER sortait à 159 BPM pour
120. Le placement automatique tenait (il suit les frappes des pistes), mais « Caler sur » visait une grille fausse, et
des kills posés à la main tombaient à côté de la musique (31/12). L'analyse compare donc deux grilles régulières, au
tempo lu et à ses trois quarts, sur les attaques non lissées (`MusicAnalyzer.threeForFour`) ; si la seconde prend au
moins 1,1 fois plus de frappes, elle est gardée. Mesuré sur les 21 musiques de `D:\Musique` :

| Musique | Lu avant | Lu après | Grille à 3/4 / grille lue |
|---|---|---|---|
| Nightcore - Snake Eyes | 131,4 | **99,9** | 1,64 |
| BABYMONSTER - DRIP | 158,8 | **120,7** | 1,55 |
| MokuMoku - You Are Not Invited | 110,2 | **82,5** | 1,22 |
| Apashe - Menace | 155,0 | 155,0 | 0,97 |
| Time Is Ticking | 101,7 | 101,7 | 0,87 |
| les 16 autres | | inchangé | 0,76 au plus |

Le 120,7 de « DRIP » est la moyenne du morceau : les temps suivis sont à 120 pile, mais passent deux fois du temps au
contretemps, ce qui en ajoute un. Les 53 kills posés à la main ce jour-là, recalés au demi-temps sur la nouvelle
grille, tombent à 13 ms des frappes en moyenne (32 ms avant).

Note du montage par défaut (WARDOGS, deux parties, ~10 kills), avant et après :

| Musique | BPM | Durée | Plans (rapides) | Note | sync | accent | durée remplie | creux | action |
|---|---|---|---|---|---|---|---|---|---|
| Lose Yourself avant | 171,4 | 22 s | 25 (10) | 0,837 | 1,00 | 0,51 | 0,40 | 1,00 | 0,97 |
| Lose Yourself après | 85,7 | 43 s | 20 (0) | 0,862 | 1,00 | 0,54 | 0,94 | 0,85 | 0,88 |
| Rome Is Burning avant / après | 126,1 | 16 s | 22 (13) | 0,833 / 0,833 | identiques | | | | |
| R2D2 avant / après | 161,4 | 16 s | 25 (13) | 0,813 / 0,813 | identiques | | | | |

Les plans restent calés sur les temps (sync 1,00). « Lose Yourself » n'a plus de partie rapide, et le montage remplit
sa durée cible (43 s contre 22). Il perd un peu en creux et en action : des plans plus longs à 86 BPM.
`MusicAnalyzer.VERSION` passe à 4 : les analyses gardées des bibliothèques de musiques sont refaites.

## Montage des morts

`montage --fails` (en ligne de commande seulement : retiré de l'application, jugé sans usage) monte les morts du
joueur au lieu de ses kills, sur la musique, avec le même moteur : un plan par mort, la mort sur un temps.

- Chaque plan montre les 3 secondes qui précèdent la mort, une image figée (0,7 s, son du jeu coupé, la musique
  continue) et un petit texte. Le ralenti qui finit sur la mort est réservé aux plus fortes, une sur trois (au moins
  une) : d'abord les échanges (le joueur venait de tuer), puis la mort sur la drop, puis les morts en plein combat
  (intensité du moment), puis le plan d'ouverture (`montage.fails.slowShare`, 1 = toutes) : OUPS, RIP, AÏE, GAME OVER, BIEN ESSAYÉ, RATÉ (`video.fail.*`,
  dans la langue de l'interface, ou `montage.fails.labels` du profil). Le texte d'une mort est tiré d'une empreinte de
  la mort (capture et instant) : le même montage garde les mêmes textes, et deux morts voisines n'ont jamais le même.
- Les morts sont les `death` du killfeed ou d'Outplayed. Dans Wardogs, « à terre » ne compte que si
  `montage.killStyle.downedAsDeath` est activé ; sinon une partie de Wardogs n'a pas de mort, et le montage le dit.
- Une mort juste après un kill (un échange) reste : elle est drôle aussi. Rounds, tirs à la tête, one taps et raccords
  sur la pose de l'arme ne servent pas ici.
- Fichiers : `<jeu>_<date>_fails.mp4`, à côté de son rapport (le texte de chaque mort y est : `failText`).

```powershell
& $app montage "Valorant- 44 kills.session.json" Valorant_game.session.json -m D:\Musique\R2D2.mp3 --fails -f 9:16
```

## Vidéo des réactions

« Montage réactions » sur la partie ouverte, ou `app reactions` : un vrai montage de la partie, sous-titré, sans
aucun effet à l'écran, avec ou sans musique (choix du joueur, 01/12 : avant, le montage kills le calait sur un
morceau, musique obligatoire). Deux formes :

- **Best-of de mes réactions** (défaut) : chaque réaction gardée avec ce qui la provoque (`preRoll` 3,5 s avant, `postRoll`
  2,5 s après sa fin), bout à bout dans l'ordre de la partie ; des réactions proches font une seule scène et le creux
  qui les sépare part en jump cut. Trop long pour la durée choisie : les moins fortes sortent (`ReactionVideo.fit`) ; sans
  réactions ni durée choisies (`app reactions` sans `--max`), 3 min au plus (`montage.reactionMontage.bestOfMax`).
- **La partie entière, montée** (`--full`) : du premier événement du jeu au dernier (10 s de marge : sélection d'agent et
  écran de fin coupés), sans les passages hors jeu (replay…), puis les temps morts retirés en jump cuts. Seules la
  voix du joueur et les événements qui comptent (kills, morts, tirs à la tête, aides, réactions) retiennent une coupe :
  les tirs entendus, eux, gardaient tout. Mesuré sur la partie VALORANT du 29/11 (29 min de jeu, le joueur parle la
  moitié du temps) : 21 min 49 en 59 plans.

Rendu par l'export story (`HighlightPipeline.reactionVideo`, `pipeline/ReactionVideo.kt`) avec accroche, punch-in,
secousse, flash, bruitages, libellés, ralenti et cadrage alterné coupés ; coupes franches. Toutes les répliques sont
sous-titrées, mot à mot, une couleur par ami (`CaptionPick.all` : pas de choix par le modèle de langue). La voix lue au
micro (`MicLevels.voice`) retient les coupes même sans détecteur de voix dans le profil. Musique : aucune par défaut ;
choisie, elle est mise à son niveau d'après la sonie mesurée (`ebur128`) du morceau et de la voix du joueur : 12 LU sous
la voix, 8 dB de moins quand il parle (`ReactionVideo.musicVolumes`). Avec les volumes fixes du style story, BACK2BACK
(−3,9 LUFS) passait 6 LU au-dessus du micro (−22,3 LUFS) entre les phrases. Fichiers `<jeu>_<date>_reactions.mp4` ou
`…_reactions_full.mp4`.

- Sous-titres de la partie entière : un passage de 27 min transcrit d'un bloc. Avec le texte d'avant en contexte,
  whisper partait en boucle (« Il a plus de balles d'armes. » 700 fois, une par seconde, à la place de douze minutes
  de conversation) : au-delà de 2 min (`WhisperCli.LONG`), `whisper-cli -mc 0` (vérifié sur les 5 min concernées :
  114 phrases différentes). Une phrase redite en moins de 10 s est écartée même si la précédente l'était déjà
  (`Captions.withoutRepeats`). L'annonceur du jeu arrive aussi par la piste « Chat » de SteelSeries Sonar : la liste
  `captions.ignore` du profil s'applique désormais aussi aux amis. whisper-cli tourne sur le processeur, à peu près en
  temps réel par piste (micro puis chat) ; son avancement (`-pp`) fait bouger la barre.
- Miniature : la réaction la plus forte montrée, avec la phrase du joueur à cet instant en texte (cinq mots au plus,
  `ReactionVideo.thumbnailMoments`). Celle des highlights, choisie par les kills, tombait sur une image calme sans texte.
- Musique sous des centaines de prises de parole : l'expression de volume de FFmpeg est un maximum en arbre équilibré
  (`StoryRenderBuilder.maxOfAll`) ; une chaîne de `max()` est refusée dès une centaine de termes.

Dans l'application : **Quoi** (pour où, la forme de la vidéo, les parties : celles sans micro séparé sont dites tout de
suite), **Tes réactions** (best-of seulement : chaque réaction trouvée, sa force en dB, sa sorte, ce qui la précède,
« Écouter » ; cochées d'office les plus fortes ; « Espacer les réactions »), **Son et finitions** (pas de musique ou un
morceau, cartes de début et de fin), **Aperçu** (durée, moments, plans, temps morts retirés : `planReactionVideo`, sans
rendu). `app reactions SESSION… [--full] [--music FICHIER] [--max 3m] [--no-reaction-spacing] [-f] [--platform] [--plan]`.

```powershell
& $app reactions "VALORANT 2026-11-29 23-09-00.session.json" --full -f 16:9
```

### Ancien montage des réactions sur la musique

`montage --reaction-montage` garde l'ancien moteur (CLI seulement) : un plan par réaction, son début sur un temps d'un
morceau, avec les mêmes réactions :

- Il faut une piste micro séparée (Outplayed en écrit trois : mix, jeu, micro ; OBS sait le faire). Sans elle, le
  montage refuse plutôt que d'inventer des réactions (`error.montage.noMicTrack`). Dans `D:\Vidéo`, seules les captures
  WARDOGS en ont une ; les vidéos VALORANT, CS2, Apex et Fortnite n'ont qu'une piste.
- Les réactions viennent de la piste micro, décodée en entier (4 s pour 45 min) : les éclats de voix 10 dB au-dessus
  de la voix habituelle du joueur dans la partie (médiane des passages où il parle), plus les rires et cris reconnus par
  YAMNet. YAMNet seul n'en trouvait presque pas (un rire en 2 h 30 de WARDOGS : le joueur rit peu fort) ; les éclats en
  donnent 53, que whisper confirme : au-dessus de +20 dB ce sont des réactions (« oh la pute, ah fait chier », « waouh,
  putain ! », « c'est pas le moment ! »), entre +12 et +17 dB souvent de la conversation ou des annonces.
- Classement par la force de la réaction : montée au-dessus de la voix habituelle, durée, rire reconnu, et un kill, une
  mort ou une aide moins de 5 s avant (`montage.reactionMontage.causeBonus`). Deux réactions à moins de 8 s : la plus
  forte seule ; case « Espacer les réactions » décochée, `--no-reaction-spacing` ou `spacing: 0s` dans le profil :
  aucun écart minimal, deux réactions proches peuvent faire deux plans.
- Micro mixé par-dessus la piste du jeu (×2, +6 dB), musique en fond sonore (35 % de son volume, 12 % quand le joueur parle : mesurée 9 LU sous la voix sur tout le montage, 14 LU pendant les réactions ; `musicVolume`, `musicUnderVoice`), plan prolongé jusqu'à la fin
  de la phrase, et ce qui est dit en sous-titres (whisper, modèle de `edit.story.captions`, une phrase criée en rouge).
  Ni ralenti ni image figée (même si le profil active le montage des morts) : l'image continue pendant la réaction. Pas de plans d'un temps sur les parties rapides de la musique.
- Réglages : `montage.reactionMontage` du profil (`rise`, `preRoll`, `postRoll`, `perClip`, `spacing`, `micGain`,
  `musicUnderVoice`, `captions`…). Fichiers : `<jeu>_<date>_reactions.mp4` ; le rapport liste toutes les réactions
  trouvées (`reactions`, avec `used` pour celles montées).

```powershell
& $app montage WARDOGS_09-22-2026_22-55-31-983.session.json WARDOGS_09-23-2026_20-4-19-983.session.json -m D:\Musique\R2D2.mp3 --reaction-montage -f 9:16
```

## Montage onetaps

Case « Onetaps » du dialogue du montage kills, `montage --onetaps` ou `search --onetaps --montage` : que les kills
d'une balle à la tête, un plan chacun, enchaînés au rythme de la musique comme les edits TikTok. Les réglages du
montage kills restent ceux du profil, sauf ce que `montage.oneTaps` impose : un kill par plan, ni ralenti ni accroche,
et un kill par temps de musique. Dans un plan d'un temps (0,57 s à 105 BPM), le kill tombe sur le temps qui l'ouvre et
la coupe le précède de 0,25 s, prises sur la fin du plan précédent : on voit la visée se poser, l'impact tombe sur le
temps, l'ennemi a 0,3 s pour tomber. Au-delà de 109 BPM, un temps ne laisse plus assez de contexte : deux temps par plan.
Le kill est calé sur la balle vue au compteur de munitions quand la partie en a (Outplayed l'annonce jusqu'à 0,6 s
en retard : la balle tombait parfois sur la coupe).
La drop garde son plan d'élan, le premier plan en fait deux. Fichiers `…_onetaps.mp4`.

- Musique : dans un dossier, celles qui gardent des plans courts passent devant (`oneTaps.musicPace` : longueur
  médiane des plans de 0,55 s ou moins, +0,1 à la valeur de la musique ; rien à partir d'une seconde). Le journal
  l'affiche (« rythme +0,100 »).

- Les balles viennent du compteur de munitions (`ammo-counter`), à défaut des tirs entendus (`game-sounds`) : une partie
  analysée avant eux est à réanalyser. Une capacité ou le couteau (compteur immobile) n'est jamais un one tap. Un
  profil qui n'a ni l'un ni l'autre (WARDOGS) ne peut pas faire de montage onetaps, et le message le dit au lieu de
  proposer une réanalyse ; « aucun one tap » donne le nombre de kills trouvés.
- Sans tirs à la tête connus (ni Outplayed, ni icône du killfeed), tout kill d'une balle compte, et le journal le dit ;
  `montage.oneTaps.allowWithoutHeadshots: false` refuse plutôt.
- Peu de one taps : le montage dure ce que durent ses one taps (plus l'élan de la drop), sans durée minimale qui étire
  les plans (`oneTaps.min`, 1 s ; à 6 s, deux one taps à 130 BPM faisaient un second plan de 4 temps au lieu de 2).
  Sous `oneTaps.few` (3) one taps, le montage se fait et prévient qu'il sera très court.

## Aperçus : choisir parmi plusieurs versions du montage

Un rendu pleine qualité du montage kills prend plusieurs minutes : le juger à l'aveugle coûte cher. Bouton « Aperçu de
3 versions » du dialogue du montage, ou `montage … --variants 3` : trois versions du même montage sont rendues en petit
(360 pixels sur le petit côté, vertical d'abord), vite (x264 `ultrafast`, sans flou par vecteurs ni flou radial des
coupes, que le rendu final garde), dans
`<sortie>\apercus\`. Chaque plan y garde exactement son nombre d'images : coupes, kills sur les temps et son sont ceux
du rendu final. L'aperçu décode en logiciel, sans filtre de boucle H.264 (plus rapide ici que le décodage matériel,
dont chaque image pleine taille redescend de la carte graphique).

**Aperçus rapides** : deux choses les accélèrent.
- **Copies réduites (proxies)** : chaque passage de capture que lisent les aperçus est réduit une fois (à la taille
  que l'aperçu montre vraiment : 640 lignes pour WARDOGS 3440x1440 en 9:16), avec une image clé toutes les 0,5 s, et
  gardé dans `%TEMP%\highlights\cache\proxies` pour les aperçus suivants (autre musique, autre style). Mêmes
  horodatages d'images que la capture et son copié tel quel : coupes, kills et son ne bougent pas ; le cadrage (9:16,
  HUD recollé, zoom vers le réticule) se calcule en coordonnées relatives, donc juste sur la copie. Les copies d'une
  capture modifiée ou effacée sont jetées ; au-delà de 3 Go, les moins récemment servies partent. Une capture déjà
  petite (VALORANT 480p) est lue telle quelle. Le rendu final lit toujours les captures d'origine.
- **Rendus simultanés** : le graphe de filtres d'un montage n'occupe qu'un cœur ; les trois aperçus se rendent donc en
  même temps quand les images lues sont petites (copies réduites, captures ≤ 1080p). Dans l'application, la fenêtre des
  versions s'ouvre dès que la première est prête.

Mesuré (3 versions, « GO2 - Spitfire », sous le verrou de rendu ; détail dans `output\revue\apercu-rapide\`) :

| parties | avant | après, 1re fois | après, copies déjà faites |
|---|---|---|---|
| WARDOGS 22-55-31 (2 versions, 19 plans) | 34,7 s | 28,8 s | 15,0 s |
| WARDOGS 20-4-19 (3 versions, 4 plans) | 9,9 s | 8,5 s | 4,7 s |
| VALORANT « 44 kills » 480p (3 versions, ~50 plans) | 143,8 s | 71,0 s | 64,3 s |
| VALORANT « game » 480p (2 versions) | 32,7 s | 21,7 s | 21,6 s |

Depuis, le flou radial des coupes n'est plus rendu dans les aperçus (un `scale` recalculé à chaque image, un tiers du
temps d'un aperçu) : il ne couvre que 3 images de part et d'autre d'une coupe, et le rendu final le garde. Mesuré
ensuite (copies déjà faites, détail dans `output\revue\apercu-sans-flou\`) : WARDOGS 22-55-31 14,8 s → 9,5 s,
VALORANT « 44 kills » 52,1 s → 28,4 s. La version choisie se rend toujours : l'empreinte ne voit pas les effets.

- **Les versions** : la version 1 est celle qu'un montage sans aperçu aurait rendue. Puis deux partis pris
  (`VariantTakes`) : un **contraste** (un autre kill sur la drop, un autre ordre, une autre densité d'effets) et une
  **autre drop** du morceau quand une autre partie est aussi forte. Ni l'un ni l'autre si vous avez posé la drop, forcé,
  épinglé ou marqué des kills. Puis les autres réglages de la grille de coupes. Toutes doivent s'écarter d'au moins 0,25 de toutes les précédentes : un quart des plans changent de clip ou de
  place, ou un quart des coupes tombent ailleurs (à un temps près), ou la musique part d'un quart de montage plus loin.
  Moins de trois versions quand les autres se ressemblent trop.
- **Choisir** : dans l'application, chaque version a sa vignette animée, « Lire » (lecteur intégré, lecteur du système en secours) et « Rendre
  celle-ci ». En ligne de commande, la même commande avec `--pick <n>` à la place de `--variants` (fichier des
  versions : le plus récent pour ces parties et cette musique, ou `--variants-file`). Rien n'est réanalysé ; le montage
  recalculé doit avoir la même empreinte que l'aperçu regardé, sinon il est refusé (réglages ou analyses changés).
- **Fichiers** : `…_killmontage_variantes.json` (chaque version : réglage, empreinte, note critère par critère, écart
  aux précédentes, aperçu) et, à côté du rapport du rendu final, `….choix.json` (version choisie, notes de toutes) :
  de quoi apprendre plus tard ce qui fait préférer une version.

```powershell
& $app montage output\sessions\WARDOGS_*.session.json --music "D:\Musique\R2D2.mp3" --variants 3
& $app montage output\sessions\WARDOGS_*.session.json --music "D:\Musique\R2D2.mp3" --pick 2
```

## Goûts appris : la note du montage s'ajuste aux choix

Chaque fois qu'une version est rendue après les aperçus (`--pick`, « Rendre celle-ci »), le choix est gardé dans
`<sortie>\sessions\taste-history.json` : les critères de la note de chaque version proposée (sur le temps, accent,
sobriété, variété, durée, rythme, images gelées, ouverture, trous, action) et celle qui a été rendue. Les corrections de
l'éditeur de plan (kills écartés, forcés, épinglés) y sont gardées aussi, avec les sortes de chaque groupe proposé.

Dès 3 choix (`montage.learnTaste`, actif par défaut), pour une part qui grandit (30 % à 3 choix, tout à 10), les poids de ces critères s'ajustent pour que la
version rendue batte les autres (préférence par paires) : un critère que vous préférez plus que le moteur ne le pensait
pèse plus, et décide de la version 1, des versions proposées et du montage rendu sans aperçu. Prudent : chaque poids
reste entre le quart et le quadruple de l'origine, leur somme ne change pas, et un rappel vers l'origine empêche
quelques choix de tout renverser. Tant qu'il y a moins de 3 choix, rien ne change : même plan, même note qu'avec
les poids d'origine. Pour revenir aux poids d'origine : `app gouts --reset` ; pour ne jamais apprendre :
`montage.learnTaste: false` dans le profil.

```powershell
& $app gouts            # « actif, N choix sur 3 avant d'apprendre », choix gardés, poids appris contre poids d'origine, et ce que ça changerait au dernier choix
& $app gouts --reset    # oublier : l'historique est mis de côté (taste-history.reset-<date>.json), pas effacé
```

Démonstration sur données synthétiques (aucun vrai choix encore) : un goût caché qui tient 4 fois plus à l'action et
3 fois plus à l'ouverture, 4 fois moins à la sobriété, 10 % de choix au hasard. Après 25 choix : action +37 %,
ouverture +13 %, sobriété −30 % ; sur 2000 choix tenus à l'écart, la version préférée est la mieux notée 83,6 % des fois
contre 79,5 % avec les poids d'origine. Après 100 choix : action +59 %, ouverture +23 %, sobriété −29 %.

**Sortes de kills préférées (corrections de l'éditeur).** À chaque montage rendu avec des corrections, chaque groupe
proposé est gardé avec ses sortes (multi-kill, tout à la tête, one tap, flick, ace, clutch, ennemi difficile à voir) et ce que vous
en avez fait : écarté (−1), gardé de force ou épinglé (+1), rien (0). Dès le premier montage corrigé (un cinquième du bonus, tout à 5 ; la même correction rendue plusieurs fois compte une fois), une sorte qui compte au
moins 3 groupes écartés ou gardés reçoit un bonus de rang : sa moyenne moins celle de tous les groupes (un utilisateur
qui écarte beaucoup ne déteste pas toutes les sortes pour autant), ×1,5, borné à ±0,75 kill par sorte et ±1 kill par
groupe, nul sous 0,2 kill (bruit : une sorte neutre sort entre −0,18 et +0,12 sur la démonstration). Un flick préféré passe donc devant un kill seul quand la place manque, jamais devant un groupe qui a un kill de
plus. Comptage simple, déterministe ; la distance du kill n'en fait pas partie (pas mesurée). `app gouts` les liste ;
les corrections d'avant cette version (sans les groupes) restent gardées mais ne sont pas apprises.

**Dans l'application** : écran « Ton style » du menu, « Voir le détail ». Une barre par critère (écart à son poids
d'origine) et par sorte de kill (préférée, évitée, pas de préférence, trop peu de corrections), grisées tant que
l'apprentissage n'a pas assez de choix, et « Oublier ce qui a été appris » (après confirmation, comme `--reset`).
