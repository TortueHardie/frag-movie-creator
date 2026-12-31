# Détection des moments, jeu par jeu

Comment chaque signal est lu dans la capture, et ce qui a été mesuré. Retour au [README](../README.md).

## Événements de jeu (Outplayed)

`outplayed-events` reprend les événements qu'Outplayed a enregistrés avec la capture : kills, morts, assistances,
headshots… transmis par le jeu lui-même via Overwolf, sans aucune analyse d'image. Ils sont lus en lecture seule dans
la base de l'application (`%LOCALAPPDATA%\Overwolf\CefBrowserCache\…\IndexedDB`), même pendant qu'Outplayed tourne.
La capture est retrouvée par son chemin, ou par son nom de fichier si elle a été déplacée. Pour une capture qui ne vient
pas d'Outplayed (OBS…), le signal est simplement absent.

- `kinds` choisit les types retenus (ex. `kill: kill`) ; `offsets` corrige le retard de l'événement (VALORANT : −390 ms,
  mesuré sur une partie complète : l'instant tombe alors sur l'image où le kill apparaît dans le killfeed).
- Sur une partie VALORANT de 50 min : 22 kills, 22 morts, 8 assistances, exactement le tableau de fin.
- League of Legends : seule source des kills et des morts. Mesuré le 28/12 sur deux ARAM entières contre le compteur du
  joueur relevé à l'image (`verite/lol/`) : 10 kills sur 10, 17 morts sur 17, aucun en trop, à moins de 2 s du
  changement du compteur. Avant, le profil n'en lisait aucun. Les assistances sont enregistrées mais ne favorisent pas un moment (une
  vingtaine par ARAM). Sans Outplayed, les kills ne sont pas lus. Non mesuré : la Faille de l'invocateur.

## Ajouter un jeu : l'assistant « nouveau jeu »

Pour un jeu sans profil, l'assistant écrit `config/profiles/<jeu>.yaml` à partir d'une vidéo et de 1 à 3 kills
marqués. Dans l'application : « Nouveau jeu… » dans la liste des analyses. En ligne de commande :

```powershell
& $app nouveau-jeu "D:\Vidéo\partie.mp4" --game "Counter-Strike 2" --mark "3:48.5@0.903,0.063,0.095,0.042" --mark "4:57.5@0.875,0.096,0.125,0.042"
```

1. Pour chaque kill marqué : l'instant où le repère apparaît, et un cadre autour de ce repère (notification, ligne du
   killfeed, compteur). Dans l'application, on affiche l'image et on trace le cadre à la souris ; en ligne de commande,
   `@x,y,largeur,hauteur` en fractions de l'image (ou `--box` pour tous).
2. L'assistant construit un détecteur par méthode et les fait tourner ensemble sur toute la vidéo (un seul décodage) :
   - **image du repère** (`hud-template`) : le cadre découpé sur le kill marqué où il change le plus ; seuil choisi
     d'après les scores des kills marqués ;
   - **ligne de couleur** (`killfeed`, mode `outline`) : la teinte qui apparaît dans le cadre au kill et la hauteur de
     la ligne, mesurée sur ses traits, fixent couleur et tailles ;
   - **compteur** (`hud-counter`) : les chiffres du compteur sont **appris sur la vidéo**, sans OCR. Les formes exactes
     du chiffre des unités, regroupées (deux formes d'un même chiffre alternent dans une même valeur), sont nommées par
     l'ordre du compteur (il monte de 1, revient à 0 à chaque partie, « 10 » a un 1 devant) ancré par leur ressemblance
     à des chiffres de polices grasses, puis redécoupées sur les images où la valeur est sûre. Si rien n'est appris (pas
     de compteur dans le cadre), chaque nouvelle valeur stable de la zone est un kill (`hud-change`, sans lire) ;
   - **texte** (`ocr-log`) : le mot lu par l'OCR de Windows sur les kills marqués et jamais ailleurs.
3. Une planche par méthode (12 détections), toutes décochées : on coche celles qui sont de vrais kills (en ligne de
   commande, on donne leurs numéros). La méthode retenue garde le
   plus de vrais kills moins de faux, et doit retrouver au moins un kill marqué. Le profil est écrit (son, le
   détecteur choisi, puis sélection et montage du profil par défaut), jamais par-dessus un profil existant.

Mesuré (18-19/11, `app verite`, CS2 et Fortnite refaits depuis 3 kills chacun) :

| Jeu | Méthode retenue | Profil de l'assistant | Profil fait main |
|---|---|---|---|
| CS2 (33 kills, 14 morts) | ligne de couleur | 32 kills (8 faux), 14 morts (1 fausse) | 32 kills (10 faux), 13 morts ; depuis le tri des assistances : 30 kills (4 faux) |
| Fortnite (31 kills) | compteur, chiffres appris | 31 kills (0 faux) ; 23 kills (19 faux) avant l'apprentissage | 31 kills (0 faux) |

Fortnite : l'assistant apprend maintenant les 10 chiffres du compteur tout seul (3 kills marqués, environ 1 s de
calcul après la lecture de la zone) et fait aussi bien que les modèles découpés à la main (31/31, 0 faux,
`output/revue/assistant-chiffres/`). Avant, il comparait des images de 6x6 px sur un fond qui bouge (23 kills, 19 faux).

## Killfeed (sans Outplayed)

Une capture VALORANT enregistrée par OBS, ShadowPlay ou autre n'a pas d'événements Outplayed : le détecteur `killfeed`
les lit alors à l'image. Dans le killfeed, le portrait du joueur est pris dans un cadre jaune : à gauche quand il
tue, au bord droit quand il meurt, quels que soient l'agent, l'arme, le skin ou le pseudo (« Moi » ou son nom). FFmpeg
ne transmet de la zone que ce jaune (expression `color`, un octet par pixel). Chaque tache jaune qui a la forme du cadre
(hauteur d'une ligne, trait en haut ; largeur et remplissage varient selon ce que le visage de l'agent en cache) est une
ligne du joueur, suivie d'une image à l'autre (elle garde sa place en largeur et ne fait que monter), et chaque nouvelle
ligne est un événement.

- Mesuré sur quatre parties : trois en 3440x1440 comparées à Outplayed, une en 1920x1080 d'un autre joueur et d'un
  autre agent relevée à l'image : 79 kills sur 79, 58 morts sur 58, aucun faux positif (ni le décor jaune, ni les
  flashs, ni les icônes du jeu, ni le graphe « Erreur de tir »). Une ligne « joueur → joueur » (ultime de Clove qui
  expire) compte comme une mort, pas un kill. Pas d'assistances ni de headshots, que le killfeed ne distingue pas.
- Toutes les captures sont lues à la même finesse (`scale`, en pixels lus par pixel de référence) : réduite davantage,
  une capture 1080p perdait le contour d'un pixel du cadre.
- Haute définition revérifiée le 22/11 sur trois clips Outplayed réels en 21:9 (2580x1080 ×2, 1720x720 ; vérité
  `verite/valorant/Valorant_01-*.yaml`, journal `output/revue/valorant-hd/`). Le contour y est jaune pâle et ses traits
  du haut et du bas se perdent à moitié à la réduction : cadres de 30 à 32 px de référence, jusqu'à 13 % colorés quand
  le contour suit la ligne. Bornes baissées de 34 à 30 px (`minHeight`) et de 15 à 12 % (`minFill`). Une ligne du
  killfeed reste affichée environ 4,9 s : une ligne suivie apparue il y a plus de 5,3 s (`lineLife`) ne peut plus être
  celle qu'on voit, ce qui est à sa place est un nouveau kill (le cinquième kill d'un ACE, affiché à la place exacte
  d'une ligne effacée 0,7 s plus tôt, passait pour elle revue après une fumée) ; la lecture des images clés propage
  l'instant d'apparition de chaque ligne pour la même raison. Kills : 7 sur 11 avant, 9 sur 11 après, aucun faux
  (le dixième, sur fond sombre, a un contour trop pâle pour le seuil ; le onzième s'affiche 0,4 s avant la fin du clip).
  En 480p, rien ne change (46 kills, 18 morts, 46 confirmations, mêmes instants).
- Partie entière 3440x1440 du 22/11 (FTHRClips, Sunset, 10 rounds ; vérité `verite/valorant/FTHR_*.yaml`, planches
  `output/revue/valorant-hd/partie-1440p/`) : les 8 morts du joueur et son seul kill lus, mais 5 faux kills (et 13
  fausses confirmations à 30 img/s) : des lampes murales et une enseigne au néon jaunes dans la zone du killfeed. Leurs
  barres pleines, réunies par le comblement des trous, avaient la forme d'un cadre étroit. Un cadre est un contour : la
  part de pixels jaunes à l'intérieur (à 4 px de référence du bord) ne dépasse plus 42 % (`maxInside`). Mesuré : vrais
  cadres à 7-23 % (kills, ici et dans les clips 2580x1080 et 1720x720) et 33-35 % (morts : visage du joueur), décor à
  48-71 %. Après : aucun faux kill ni fausse confirmation, rien de perdu ailleurs (vraies zones dans `KillfeedTest`).
- Panneau « ÉLIMINÉ PAR <agent> » (29/12) : affiché à droite après la mort du joueur, il descend dans le bas de la zone,
  qui en montre le haut du portrait du tueur et de sa bannière. Du jaune (capuche de Miks, veste de Killjoy, bannière dorée d'une Sage) y
  avait la forme d'un cadre : un faux kill, ou une fausse mort au bord droit, recompté toutes les 6 à 12 s tant que le
  panneau restait, puisqu'une ligne ne vit que 5,3 s (`lineLife`). Les lignes, elles, s'empilent toujours aux mêmes
  emplacements : une tous les 52 px à partir de 18 px du haut de la zone, 46 px de haut (px de référence). Un cadre qui
  déborde de son emplacement de plus de 4 px n'est pas une ligne (`slots`, posé dans le profil VALORANT). Mesuré sur
  12 parties 3440x1440 : 1 983 cadres sur 2 013 dans leur emplacement ; le panneau en déborde de 6 px au moins. Mêmes
  emplacements en 2580x1080 et 1720x720. Résultat sur 10 parties, comparé aux
  analyses d'avant (chaque disparition vérifiée à l'image) : 12 faux kills, 6 fausses morts et une vingtaine de fausses
  confirmations en moins, aucun vrai kill perdu ; vérités du 29/11 et des trois clips inchangées.
  La même règle écarte du décor, des icônes de ping et le graphe « Erreur de tir ». Limites : un panneau dont un morceau
  jaune tomberait juste dans un emplacement passerait encore (jamais vu) ; pas de contrôle en basse définition
  (`fillBelow`), faute de capture 480p sur le disque pour le mesurer.
- Il ne tourne que si Outplayed n'a rien donné (`fallbackFor: game-events` dans le profil) : les kills ne sont jamais
  comptés deux fois, et une capture Outplayed ne coûte pas un décodage vidéo de plus. Il tourne alors en même temps
  que l'analyse audio, pas après.
- Lecture en deux temps (`keyframeScan`, 2 s par défaut) : seules les images clés sont d'abord lues, sans décoder les
  autres. Une ligne du joueur qu'aucune image clé des secondes précédentes n'explique (même bord gauche, même hauteur ou
  plus haut) est nouvelle : seul l'intervalle où elle est apparue est décodé à 5 img/s, de l'image clé d'avant à une
  seconde après celle qui la montre, trois intervalles à la fois. Si la ligne est encore sur l'image clé suivante, la
  lecture continue jusqu'à elle, seulement pour confirmer une ligne vue trop peu de fois, jamais pour en ajouter une
  (`Review.confirm`, `FeedTracker.confirm`). Partie du 01/12, kill à 17 min 00 devant un mur de sable lu jaune comme le
  cadre : ligne nette sur 2 images de l'intervalle, 3 exigées, kill perdu alors qu'elle reste 5 s à l'écran. Une ligne qui reste ou qui monte ne coûte rien. Sur
  une capture 3440x1440 de 2 min à 60 img/s (images clés toutes les 2 s), 5 s d'analyse au lieu de 35, mêmes kills aux
  mêmes instants. Si les images clés de la capture sont plus espacées (réglage « intervalle d'images clés » d'OBS), ou
  avec `keyframeScan: null`, toute la vidéo est décodée à 5 img/s comme avant.
  Avant chaque intervalle relu, les lignes des images clés qui le précèdent sont reprises : une ligne vue sur
  plusieurs images clés est suivie d'une image clé à l'autre (pas recopiée), et une image clé plus ancienne que
  l'intervalle relu juste avant est ignorée. Sur la partie du 29/11 (3440x1440), la copie d'un premier kill restée à
  sa place d'avant (2e ligne, montée en 1re entre deux images clés) absorbait le second kill d'un doublé arrivé à cette
  place 2 s plus tard : 10 kills sur 11, 11 sur 11 après.
- **Replay** (VALORANT) : le replay de la partie regardé dans le jeu montre un killfeed et un score qui ne sont pas
  joués maintenant. Le détecteur `replay` (`hud-template`, `mode: presence`, `invert: true`, `role: gate`) reconnaît
  le bouton « round précédent » de la barre de lecture (`templates/valorant/replay_previous_round.png`, sans texte :
  toutes langues) et, barre cachée (touche T), le losange de la touche du rappel « Afficher l'interface de replay »
  en bas à droite (`replay_hint_key.png`) ; tant que l'un des deux est vu (seuil 0,8, 4 images de suite à 2 img/s :
  `minSeen`, puis 8 s de marge : `presenceHold`), tout ce qui est trouvé est écarté. Même lecture que le score des
  rounds, donc sans décodage de plus. Sans `minSeen`, sur « Valorant- 44 kills » (16:9 480p), le HUD des capacités et
  la liste des armes passaient le seuil sur des images isolées et 10 morts d'alliés sur 69 étaient écartées. Jamais vus : rien n'est exclu. Sur la partie du 29/11 (13-3 puis 3 min de replay) :
  1,0 sur la barre et sur le rappel, 0,29 et 0,44 au plus pendant la partie ; le replay est écarté d'un bloc, la
  partie entière gardée (tous les kills, morts et rounds de la vérité retrouvés). Sans lui, 11 morts adverses,
  6 alliées et 4 débuts de round venaient du replay. Mesuré en 21:9 seulement.
- `fallbackFor` vaut pour n'importe quel détecteur : il désigne l'id du détecteur que celui-ci remplace quand son signal
  est absent.
- La zone (`region`) est mesurée en 3440x1440 et suit le format de la capture (`referenceWidth`, `anchor: right`) ; les
  tailles du cadre (`minHeight`…`maxFill`) et la couleur (`color`, `threshold`) se règlent pour un autre jeu.
- **Basse définition** (capture de moins de 720 px de haut, `fillBelow`) : le contour du cadre (3 px en 1440p) y fait
  moins d'un pixel et la couleur sous-échantillonnée le délave jusqu'à la teinte des murs de sable ; mesuré en 854x480
  (deux parties téléchargées de YouTube) : 25 à 50 de jaune pour un seuil de 60, 1 kill lu sur 44. Le détecteur y lit
  alors l'aplat jaune pur derrière le portrait du joueur (`fillColor` : rouge et vert égaux à 30 près, ce qui écarte le
  sable), une tache pleine de la hauteur d'une demi-ligne à une ligne (`fillMinHeight`…`fillMin`), pas collée au bord
  droit de l'écran (bordure dorée de certaines capacités). Une ligne doit y rester visible 2 s (`fillMinSeen`, une
  ligne en reste 5) et toute la vidéo est décodée (480p coûte peu). Sur la partie dont le tableau de fin dit 44 kills /
  14 morts : 46 kills et 18 morts lus (1 et 0 avant) ; 4 des morts portent l'icône de l'ultime de Phoenix, qui ramène le
  joueur sans compter de mort (vérifié à l'image : il revient aussitôt). Ces morts sont écartées partout (montage des
  morts, rounds, clutchs, K/D) : le détecteur `killfeed-teams` reconnaît le grand cercle blanc de « Run it Back » sur
  la ligne (il déborde en haut et en bas, l'icône de tir à la tête non) et émet `ally-run-it-back` ; la mort du joueur
  lue à moins de 1,5 s est retirée (`killStyle.revivedEvent`). Sans Outplayed seulement, et mesuré en 480p seulement.
  La géométrie 16:9 n'était pas en cause : la zone mesurée en
  21:9 tombe juste sur le killfeed en 16:9.

### Counter-Strike 2 : lignes encadrées (`outline`)

Dans CS2, le joueur n'a pas de portrait dans le killfeed : c'est sa **ligne entière** qui est marquée, entourée d'un
contour rouge quand il tue (ou aide), sur fond rouge plein quand il meurt. Avec `outline` (profil `cs2`), le détecteur
`killfeed` cherche ces lignes au lieu du cadre d'un portrait ; `fillBelow` et les réglages du cadre ne servent plus.

- Rouge du joueur (`color`) : rouge nettement au-dessus du vert et du bleu, eux égaux (contour 163/92/100 sur un mur
  clair, fond 96/23/21) ; le sable et les murs au soleil (180/135/97) restent à 0.
- En 854x480, le contour fait 2 px en haut et en bas mais un seul sur les côtés, et la couleur sous-échantillonnée en
  efface des morceaux sur un ciel ou un mur clair (côtés, moitié gauche d'un trait, trous de 8 à 14 px sous les
  lettres, d'où `bridge: 16`). Une ligne est donc une **paire de traits horizontaux** qui finissent au même bord droit,
  l'un 13 à 16 px sous l'autre, l'intérieur presque vide (`maxInnerFill`) ; deux lignes du joueur empilées (doublé)
  sont deux kills. Une bande de la hauteur d'une ligne, colorée à 50 % au moins (`deathFill`), est une mort ; collée
  au bord de l'écran ou loin de lui (`minEdgeGap`, `maxEdgeGap`), c'est du décor (voile rouge des dégâts, panneaux).
- Suivi : le bord gauche d'une ligne n'étant pas sûr, une ligne est rapprochée du suivi le plus proche en hauteur ; une
  ligne qui dépasse à gauche de 45 px (`newLineGrowth`) le suivi qu'elle rejoint en est une nouvelle (une ligne plus
  longue prend la place de la plus ancienne). Une ligne doit être vue 1 s (`minSightings: 10` à 10 img/s).
- **Assistances** (`outline.player`) : le contour marque aussi les lignes « coéquipier + joueur ». Ce qui les sépare
  d'un kill, c'est le premier nom de la ligne. Le pseudo du joueur n'est pas donné : il est appris sur la vidéo, comme
  le premier mot qui revient le plus souvent en tête des lignes encadrées (21x10 px en 480p), lu dans le canal le plus
  clair de la même zone. Une ligne est un kill si son premier mot lui ressemble (corrélation ≥ 0,86, posée sur le début
  du mot : posée n'importe où, « Adamant » ressemblait à « Kryptek ») ; sinon une assistance (événement `assist`), sauf
  si elle lui ressemble un peu (≥ 0,3) et que le chat affiche au même moment une récompense « +$… for neutralizing an
  enemy » (le « +$ » vert en début de ligne, `reward`), donnée pour les kills seuls. L'OCR de Windows ne lit pas ce
  message en 480p, d'où sa couleur.
- Mesuré sur « CS2- 33 Kills On Dust 2 » (854x480, 28 min, `verite/cs2/`) : **30 kills sur 33**, 4 en trop ; 13 morts
  sur 14, aucune en trop. Des 6 assistances vues par le contour, 4 sont écartées ; celles de 9:26 et 16:43 restent
  (une récompense du chat tombe au même moment). Avant ce tri : 32 kills sur 33 et 10 en trop, dont les 6 assistances.
  Manqués : 10:44 et 16:29 (premier mot mal lu sur un fond clair, sans récompense lue) ; 18:50 (ligne plus courte qui
  remplace celle du kill d'avant). Une mort manquée sur un écran déjà rouge. Analyse : 1 min 40 (trois zones lues).
- 9:16 : bandeau du haut, killfeed, mini-carte (en haut à gauche, face au killfeed) et ligne du bas (vie, munitions)
  sont replacés (`vertical.hud`).

## Journal des gains (Wardogs)

`ocr-log` lit un journal textuel affiché à l'écran : dans Wardogs, la liste des actions récompensées en haut à droite
(« ÉLIMINATION +$1500 », « AIDE : ÉLIMINATION », « COÉQUIPIER RÉANIMÉ 250XP »…). La lecture passe par l'OCR intégré à
Windows (rien à installer), par lots et en parallèle pendant le décodage de la vidéo.

- `rules` associe des libellés à un type d'événement, dans l'ordre, avec quelques erreurs de lecture tolérées ; une
  règle sans `kind` fait ignorer la ligne (pénalités, bonus d'XP…).
- Chaque ligne est suivie d'une image à l'autre et n'est comptée qu'une fois, après deux lectures.
- `icons` (paramètres d'un `hud-template`) fusionne le journal avec les icônes de notification : le journal donne le
  type (une « Aide : Élimination » affiche la même tête de mort qu'un kill) et sépare les kills enchaînés, l'icône date
  l'événement et couvre le texte illisible sur ciel clair.
- `notice` lit aussi le libellé écrit sous l'icône (« ÉLIMINATION CONFIRMÉE », « AIDE : ÉLIMINATION », « UN PASSAGER
  A SURVÉCU »…), avec ses propres `rules` : il corrige le type de l'icône quand le journal n'a rien lu, ou l'écarte.
  Sans lui, une aide au kill sortait en kill (même tête de mort) et un passager déposé en aide (même poignée de main).
  Illisible (texte gris sur fond clair), l'icône garde son type.
- Joueur à terre : « EN ATTENTE DE RÉANIMATION » sort en événement `downed`, pas en mort (il est souvent relevé).
  `montage.killStyle.downedAsDeath: true` le ferait compter comme une mort (rounds, kill aussitôt payé, K/D) ; désactivé.
- Sur une partie de 1 h 25 : 14 kills sur 14, 3 aides sur 3, 8 réanimations sur 10, aucun faux positif (les icônes
  seules : 12 kills et un faux, aucune aide, 4 réanimations). Environ 1 min d'analyse pour 1 h 53 de vidéo.

## Notifications de kill (Apex Legends)

Le profil `apex` lit avec `ocr-log` la notification affichée sous le réticule, au lieu d'un journal. Les notifications
s'empilent, la nouvelle au-dessus des autres : `maxDrop: 1` laisse une ligne déjà vue descendre d'un cran sans la
recompter (sans lui, une élimination poussée par un « KNOCKED DOWN » comptait deux fois). Jeu en anglais
(`language: en-US`).

- **Le kill, c'est la mise à terre** (choix du joueur) : « KNOCKED DOWN <pseudo> » donne le `kill`, et le plan du
  montage est calé dessus. « ELIMINATED <pseudo> » et « SQUAD WIPE » (`finishes` du détecteur, `LogFinish`) qui
  achèvent un ennemi déjà mis à terre (30 s au plus avant) ne font ni un deuxième plan ni un deuxième kill ;
  « SQUAD WIPE » referme toutes les mises à terre ouvertes. Une élimination sans mise à terre lue avant (achèvement
  hors champ, tiers qui passe) compte, à son instant ; une même notification relue est écartée. Les libellés
  DOUBLÉ / TRIPLÉ et les statistiques suivent les mises à terre.
- Ni ace ni clutch déduits (escouades de trois, pas de rounds).
- 9:16 : compteur (escouades restantes, kills, dégâts) et killfeed, en haut à droite, replacés en haut à gauche ; vie
  et arme replacées en bas (à partir de y 0,85), sous la bande de la notification (y 0,66 à 0,83), qui reste visible.
- Mesuré contre le compteur de kills du HUD, relevé à l'œil (`verite/apex/`), sur deux compilations YouTube en
  854x480, image teintée. Le compteur crédite le kill à l'élimination, 2 à 30 s après la mise à terre : la vérité
  le dit (`lead: 30s` : une détection peut précéder le relevé de 30 s, `GroundTruth.lead`). « Apex 53 kills octane »
  (trois parties) : 54 kills pour 56 crédits, 47 retrouvés ; « Apex 37 kills revenant » : 37 pour 36, 35 retrouvés.
  Les kills sans crédit sont des mises à terre d'ennemis relevés par leurs alliés (le jeu ne les compte pas) ou
  achevés par un autre. Avant (kill = élimination, SQUAD WIPE compté par mise à terre avec `credits`) : 43 et 29
  vrais à 3 s.
- Statistiques : les « kills » sont les mises à terre, comme le montage. Leur total est plus proche du compteur du jeu
  (54 pour 56, 37 pour 36) que celui des éliminations lues (44 et 31) : une élimination de SQUAD WIPE en cache
  plusieurs.
- `credits` (`LogCredit`, datation et compte des notifications en rafale) reste disponible pour un jeu dont le kill
  est l'élimination.
- Le compteur lui-même (chiffres de ~6 px en 480p) n'est pas lisible par l'OCR de Windows. Morts du joueur non lues :
  aucune dans ces captures.

## Fil de récompenses (Marathon)

Le profil `marathon` lit avec `ocr-log` le fil de récompenses affiché sous le réticule. Jeu en français ou en anglais.

Vitesse (16/12/2026, partie de 2 h 41 en 3440x1440) : `-hwaccel auto` rapatriait les 60 images par seconde avant de n'en garder que 2. Le décodage D3D11 qui garde les images sur le GPU jusqu'à `fps` donne les mêmes pixels (même empreinte) en 23 s au lieu de 80 s sur 5 min, à 7 s de processeur ; le logiciel (`hwaccel: none`) fait 29 s mais mobilise 90 % du processeur (kills identiques). C'est le défaut de `hwaccel: auto`, rien à régler.

Vitesse (28/12/2026) : la lecture se fait en deux parties à la fois, et les détecteurs réglés sur `hwaccel: null` passent aussi par la carte graphique, avec les pixels exacts du décodage logiciel (`hwaccel: none` garde le processeur). VALORANT sans Outplayed : 20 à 30 % de temps en moins, détections identiques (docs/developpement.md).

- **Le kill, c'est la mise à terre** (choix du joueur, comme Apex) : « COUREUR À TERRE » donne le `kill`. L'élimination
  et le coup de grâce qui suivent ne comptent pas. Les ennemis de l'environnement (UESC) ne sont pas comptés.
- **Les assistances sont écartées** : « COUREUR À TERRE [ASSISTANCE] » est la même ligne rallongée, et le mot est
  souvent lu à moitié (« T NCE] »). Les lignes sont centrées : la zone lue est serrée à gauche, si bien que le début
  « COUREUR » d'une ligne d'assistance en sort.
- La nouvelle ligne arrive en haut et pousse les anciennes vers le bas (`maxDrop: 2`). Sur fond clair, l'OCR ne lit
  parfois la ligne qu'une image sur six : une lecture suffit (`minSightings: 1`) et une ligne est retenue `hold: 4s`
  sans être relue, pour ne pas la recompter.
- Zone mesurée sur des captures 3440x1440 et 2560x1440 (21:9 écrasé) en français. Le 16:9 natif n'est pas vérifié.
- Jeu en anglais (« RUNNER DOWN », « [ASSIST] ») mesuré le 28/12 sur trois clips Outplayed de 20 s en 2580x1080
  (`verite/marathon/`) : 3 kills sur 5, aucun faux, l'assistance écartée (0 sur 5 avant). Les 2 manqués ont la même
  cause : la ligne du second kill prend la place de celle du premier moins d'une seconde après sa disparition, et
  `hold` la prend pour la même ligne. Baisser `hold` ferait recompter les lignes mal lues sur fond clair : pas touché,
  faute de capture française pour le vérifier (les longues parties de décembre ne sont plus sur le disque).
- L'environnement et les menus affichent aussi « Coureur » et « à terre » : seule la zone du fil est lue.

## Voix et rires

- Le micro est suivi d'une piste à l'autre quand l'enregistreur les a mal nommées (voir [Installation](installation.md), « Pistes audio »).
- `voice-activity` : prises de parole sur la piste micro. Avec `selection.keepWhole: [speech, laughter]`, un moment
  n'est jamais coupé au milieu d'une phrase ou d'un rire (extension jusqu'à `maxExtension`).
- `audio-events` : rires et exclamations détectés par YAMNet (Google, hors ligne, `config/models/`), qui deviennent
  des moments à garder (`eventBoosts`). Le journal indique les meilleurs scores pour régler les seuils.

## Tirs et tirs à la tête dans le son du jeu

Le détecteur `game-sounds` lit la piste du jeu une fois (48 kHz mono, en flux) et ne dépend ni d'Outplayed ni de
l'image :

- `shots` : chaque tir du joueur devient un événement `shot`. Ce sont les attaques les plus fortes de la partie (son
  arme), les tirs lointains, les pas et les capacités étant plus faibles (`percentile`, `belowDb`). Le montage en tire
  le nombre de balles de chaque kill (`KillTraits.shots`) : un kill d'une balle à la tête est un one tap.
- `sounds` : un son précis reconnu à son empreinte (spectre en bandes, corrélation normalisée), par exemple le son de
  l'impact à la tête pour les captures sans Outplayed. Le gabarit s'extrait une fois d'une capture, au ras du début
  du son : `ffmpeg -ss 548.054 -t 0.09 -i partie.mp4 -map 0:a:1 -ac 1 config/templates/valorant/headshot.wav`. Le
  journal donne les meilleures ressemblances pour régler `threshold`.

Mesuré sur deux parties VALORANT (23 kills, dont 9 headshots selon Outplayed) :

- Les tirs isolés sont bien entendus, pas les rafales : entre deux balles du Vandal (0,1 s), le son ne redescend que
  de 6 à 10 dB, et une balle sur deux à quatre sur cinq passe inaperçue. Deux sprays passaient ainsi pour des one taps,
  et les vrais one taps sortaient avec deux à quatre « tirs » (le son du kill, de l'impact à la tête). En VALORANT,
  les balles viennent donc du compteur de munitions (ci-dessous) ; le son reste le recours des autres jeux.

## Balles lues sur le compteur de munitions

Le détecteur `ammo-counter` (VALORANT) relit, pendant l'analyse, 2 s d'image autour de chaque kill (1,8 s avant, 0,45 s
après) dans la zone des chiffres du chargeur, à 60 images/s : chaque changement des chiffres est une balle (événement
`hud-shot`). Il tourne après les détecteurs qui donnent les kills (`dependsOn: [game-events, killfeed]` : Outplayed,
ou le killfeed d'une capture OBS). La balle qui tue est la dernière vue entre 1 s avant l'instant du kill et 0,3 s après
(Outplayed l'annonce jusqu'à 0,6 s après la balle) ; comptent avec elle celles des 0,8 s d'avant et des 0,25 s d'après
(une rafale qui continue n'est pas un one tap).

- Mesuré : 111 balles sur 111 autour de 14 kills vérifiés à l'œil. Sur 16 parties, 5 vrais one taps sur 138 kills à
  la tête, dont aucun n'était désigné par les tirs entendus.
- Combat à mort : le chargeur se remplit à chaque kill, annoncé par une animation (chiffres agrandis, puis turquoise
  qui repasse au blanc en 0,3 s), qui comptait pour trois balles de plus : aucun one tap n'y était jamais trouvé. La
  zone est aussi relue en turquoise, et les changements pendant une recharge ne comptent pas (2 balles sur 2 au lieu
  de 5, vérifié à l'image). Aucun turquoise autour des kills des parties classées.
- Lecture en paliers : un changement ne compte que s'il fait passer le compteur d'un affichage stable (0,05 s au moins)
  à un autre, et un compteur absent ou effacé (presque sans blanc : caché, flash) n'est pas lu. Avant, chaque image
  était comparée à la précédente : le décor qui change derrière les chiffres (flash rouge des dégâts, mur clair,
  compteur caché) comptait des balles. Sur une partie en 854x480 (16:9), autour de 5 kills vérifiés à l'image :
  33 vraies balles sur 33 dans les deux cas, 29 fausses avant, 3 après (`minPlateau`, `minDigits`).
- Zone mesurée en 3440x1440 et vérifiée en 854x480 (16:9). Une partie analysée avant ce détecteur (ou avant la correction du Combat à mort)
  est à mettre à jour (**Mettre à jour les analyses**, ou `--reanalyze`).
- Le gabarit du son headshot livré reconnaissait la moitié des headshots de deux parties du 25/09, sans faux. Revu le
  19/11 sur deux autres parties : 2 kills à la tête sur 27, et 4 kills au corps dits à la tête. Il est éteint dans le
  profil VALORANT (`headshot-sound`, `enabled: false`) : l'icône du killfeed le remplace (ci-dessous).

## Tirs à la tête lus dans le killfeed

Sans Outplayed, le détecteur `killfeed-headshot` (VALORANT, `headshot-icon` du profil) relit 2 s du killfeed autour de
chaque kill (0,4 s avant, 1,6 s après, 10 images/s) : il y retrouve la ligne du joueur comme le détecteur `killfeed`
(même zone, même lecteur), cherche le début du fond rouge de la victime à droite de son portrait, et juste avant lui
l'icône de la cible que VALORANT met entre l'arme et la victime d'un kill à la tête (corrélation avec
`templates/valorant/killfeed_headshot.png`, seuil 0,6). Événement `headshot` à l'instant du kill. Avec Outplayed, qui
donne déjà les tirs à la tête, il ne relit rien.

- Le profil disait l'icône absente des lignes du joueur : c'était faux. Planche des 46 kills de « Valorant- 44 kills »
  (854x480) : l'icône est là sur 18 d'entre eux.
- Mesuré à l'image sur les deux captures 854x480 du disque (61 kills, 27 à la tête) : 26 retrouvés, aucun faux
  (seuil 0,6 ; les kills sans icône restent sous 0,45). Voir le journal de l'atelier,
  `output\revue\onetaps-finition\LOG.md`. Gabarit moyen de 9 icônes nettes de la première partie.
- La ligne se pose en glissant (0,4 s) : la note retenue est la meilleure image de la ligne apparue le plus près du
  kill ; deux kills à 0,4 s d'écart ont chacun la leur. Une ligne déjà là avant le kill ne compte pas.
- Haute définition (22/11, gabarit pris en 480p, agrandi) : sur trois clips réels 2580x1080 et 1720x720, chaque kill
  lu par le killfeed a son icône bien jugée (4 headshots sur 4, aucun faux) ; le headshot d'un kill que le killfeed
  manque est manqué aussi. Pas de partie entière en 1080p ou 1440p sur le disque.

## Faux kills écartés par l'icône de kill (VALORANT)

Le jeu affiche une icône sous le réticule à chaque vrai kill du joueur, et à rien d'autre. Une ligne du killfeed au nom du
joueur ne suffit pas : ressusciter un allié (« joueur ▲ allié ») ou abattre Phoenix sous « Run it Back » en fait une aussi, et
un décor jaune peut y ressembler. Chaque kill lu dans le killfeed est donc contrôlé (`icon`, dans `killfeed` et
`kill-confirm`) : 2,4 s relues à 10 img/s dans un carré de 200 px sous le réticule.

- Le dessin change avec le skin de l'arme, pas l'anneau blanc qui l'entoure : même centre, rayon de 69 à 78 px en 1440p.
  La note est la part de l'anneau plus claire que les pixels juste en dedans et juste en dehors.
- Mesuré le 31/12 (3440x1440, une dizaine de skins) : 67 vrais kills à 0,67 au moins ; faux kills et 160 instants au hasard à
  0,18 au plus. Seuil 0,4, sur 3 images. Mêmes écarts sur ces images réduites en 1080p, 720p et 480p.
- Onze parties réanalysées (31/12) : 19 faux kills écartés sur 217, chacun vérifié à l'image, aucun vrai perdu.
- Un joueur tué dans la demi-seconde qui suit son kill garde l'anneau à l'écran : ces kills restent.
- Dans le doute, le kill reste : flash sur la moitié des images, fin de la vidéo, ou anneau absent de plus de la moitié des
  kills de la capture (HUD d'un autre format, jamais mesuré).

## Kills confirmés par le killfeed (VALORANT)

L'annonce d'un kill par Outplayed s'écarte du vrai kill de -0,55 à +0,47 s. Dans un plan d'un temps, qui commence 0,2 s
avant le kill, c'était trop : sur un montage de 76 kills, l'icône de kill (sous le réticule, l'instant où le jeu
l'enregistre) apparaissait avant la coupe pour un kill sur trois, et on ne voyait que la suite. Le détecteur
`kill-confirm` relit donc toujours le killfeed, à 30 img/s, et émet `feed-kill` à l'apparition de chaque ligne du
joueur : 0,02 à 0,10 s après l'icône sur 13 kills mesurés, 0,03 à 0,07 s le plus souvent sur 140 autres (31/12,
3440x1440). Le montage cale chaque kill sur la dernière balle vue au compteur de munitions de 0,2 à 0,03 s avant cette
ligne, ou sur la ligne elle-même (moins 0,065 s) sans balle là : capacité, ou dernières balles manquées par le compteur.
Avant, une balle de la rafale jusqu'à 0,12 s après la ligne, ou jusqu'à 1 s avant elle, pouvait passer pour celle qui tue.
Une ligne illisible sur l'image clé qui suit son apparition (changement de vue, flash) était datée de cette image clé,
0,85 s trop tard au pire mesuré : la relecture remonte maintenant d'une image clé tant que la ligne y est vue moins
d'un intervalle après le début (`readFromAppearance` ; 1,35 s de retard sinon, ligne soudée à une lampe orange sur deux images
clés). Un kill arrivé à la place que le précédent vient de quitter en montant est nouveau aussitôt (`planReview`, 1,75 s de
retard sinon). Chaque confirmation ne sert qu'à un kill, dans l'ordre (`KillGrouping.confirmations`). Réglage `montage.killStyle.confirmEvent`. Coût : environ 1 min 30 d'analyse pour une partie de 30 min ;
les parties analysées avant sont à mettre à jour.
