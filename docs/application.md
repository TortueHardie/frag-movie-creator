# L'application en détail

Écrans, parcours et fonctions de l'application de bureau. Retour au [README](../README.md).

## Vue d'ensemble des fonctions

- **Détection des moments** : volume du jeu (EBU R128), prises de parole et rires (YAMNet), événements enregistrés par
  Outplayed (kills, morts, assistances), killfeed lu à l'image quand Outplayed n'est pas là (VALORANT, Counter-Strike 2),
  icônes du HUD et journal des gains lu par OCR (Wardogs), compteur d'éliminations du HUD lu
  chiffre par chiffre (Fortnite), notifications de kill
  lues par OCR (Apex Legends, Marathon).
- **Highlights** : les meilleurs moments fusionnés et exportés en 16:9 et/ou 9:16, encodés par le GPU (AMD, NVIDIA,
  Intel) avec repli logiciel.
- **Étalonnage** (`edit.grade` d'un profil, pour les highlights comme pour le montage) : table de correspondance
  `.cube` (chemin relatif au dossier de configuration), saturation, contraste et vignettage. Sert à unifier des
  captures venues de sessions ou de jeux différents. Neutre tant qu'on n'y touche pas.
- **Montage kills** : tous les kills calés sur une musique (temps, sections, drop), avec effets, style TikTok.
- **Profils par jeu** (`config/profiles/`) : LoL, VALORANT, Counter-Strike 2, Wardogs, Fortnite, Apex Legends, Marathon, et un profil par défaut.
  - **Fortnite** (`fortnite.yaml`, fichiers dont le chemin contient « Fortnite ») : les éliminations du joueur sont lues
    sur son compteur en haut à droite (détecteur `hud-counter` : chiffres comparés à `config/templates/fortnite/digit_*.png`,
    deux images par seconde, puis suite croissante la plus probable, remise à zéro à chaque partie : `elimination`).
    **Mettre à terre, c'est le kill** : le `kill` du montage est la notification « KNOCKED! » que l'élimination achève
    (rattachement sur 30 s, `params.knocks`), sans second plan quand l'adversaire est achevé ; une élimination sans
    mise à terre reste un kill à son instant, une équipe éliminée d'un coup reste un multi-kill (« QUADRUPLÉ »), une
    mise à terre jamais créditée au joueur reste un kill. Réglé et vérifié sur une seule vidéo YouTube 854x480 de trois
    parties en escouade : 31 éliminations sur 31 et 33 kills sur 33 (`verite/fortnite/`), aucun en trop. Non vérifié : captures 1080p, HUD déplacé dans les options du jeu, parties
    où le joueur meurt et regarde un coéquipier (son compteur s'affiche alors à la place).
- **Mémoire des analyses** : une capture déjà analysée n'est pas réanalysée. La rechoisir (application ou ligne de
  commande) reprend son analyse instantanément, moments décochés compris ; seule la sélection (seuil, cible) est
  recalculée. Elle est refaite d'office si le fichier change ou si les détecteurs, fenêtres ou pistes audio de son
  profil changent (retoucher la sélection ou le montage du profil ne la refait pas) ; les moments décochés, retouchés ou
  ajoutés sont gardés quand la vidéo est la même. Forcer, en repartant de zéro : « Réanalyser » sur une
  analyse ouverte, ou `--reanalyze`. L'index est `sessions/library.json` dans le dossier de sortie de `app.yaml`.
- **Menu et écrans** (refaits le 01/01/2027, six thèmes au choix dans Réglages : Pétrole, d'office, Prune, Minuit, Carbone, Clair, Sable) :
  - **Parties** : un mur d'images des parties à kills dont la vidéo est là, la dernière en grand. Un clic met la partie
    dans « Ta vidéo », à droite, d'où partent **Montage kills**, **Montage réactions** et **Meilleurs moments**, chacun
    dans sa fenêtre à étapes. Raccourcis : la dernière, les 3 dernières, le mois, toutes. Au lancement sont choisies les
    parties du dernier montage kills et celles jouées depuis. Les captures sans kill ou sans vidéo sont rangées à part,
    sur une ligne en bas (« Les voir », et « Faire le ménage » qui oublie, après confirmation, les analyses dont la vidéo
    n'existe plus). Une séance de clips tient en une carte, à déplier
    (« Voir les clips ») pour choisir ou ouvrir un clip seul. « Ouvrir » montre la partie : ses kills sur une frise et ses séries en images, à cliquer pour les lire.
  - **Moments** : voir « Les moments » plus bas.
  - **Vidéos** : les vidéos du dossier de sortie, nommées d'après leur morceau ; les lire, les publier, les montrer dans
    le dossier, ou les refaire (mêmes parties, même morceau).
  - **Stats** : voir « Statistiques ». **Ton style** : ce que l'application a appris, en phrases, et les morceaux les
    plus montés ; les mesures exactes sont sous « Voir le détail ».
  - **Réglages** : ce qui ne dépend pas d'une vidéo, en une liste (dossier surveillé, montage automatique, jeux, dossier
    de sortie, logo et pseudo, webcam, téléchargements, thème, langue, aide). Ceux des meilleurs moments sont dans leur parcours.
  - En bas du menu : le traitement en cours (ouvre la file) et le dossier surveillé.
  Des vidéos pas encore analysées : le jeu (détecté ou choisi) puis « Analyser ».
- **File des traitements** : un export, un montage ou des aperçus se lancent pendant qu'un autre tourne ; ils attendent
  leur tour dans la carte « Traitements » (un seul traitement lourd à la fois : FFmpeg et la mémoire ne supportent pas
  mieux). On y annule un traitement en attente ou en cours, on change l'ordre de ceux qui attendent, on ouvre le
  résultat d'un traitement fini ou le détail d'un échec, qui ne bloque pas les suivants. Le dossier surveillé et le
  montage des soirées passent par la même file, derrière ce qu'on lance à la main : un export demandé passe devant les
  analyses du dossier surveillé (marquées « auto ») sans interrompre celle en cours. Fermer l'application avec des traitements en file demande
  confirmation ; ils ne reprennent pas au lancement suivant.
- **Dossier surveillé** : dans l'application, « Surveiller un dossier… » (celui d'Outplayed, d'OBS…, sous-dossiers
  compris). Chaque nouvelle capture y est analysée en fond une fois son enregistrement terminé (fichier inchangé
  depuis 15 s), puis apparaît dans la liste marquée « nouveau » ; l'export reste à lancer soi-même. Les captures déjà
  présentes quand le dossier est choisi ne sont pas analysées d'office, celles arrivées pendant que l'application était
  fermée le sont à la relance. Le dossier est retenu d'un lancement à l'autre (`~/.highlights/watch.json`).
  Une rafale de clips (douze sauvegardés à la chaîne) passe en entier dans la file, dans l'ordre d'arrivée, et le
  montage de la soirée attend qu'ils soient tous analysés ; les fichiers en cours d'écriture de FTHRClips
  (`….partial.<jeton>.mp4`, dossiers `.fthr-…`) ne sont jamais pris.
- **Montage de la soirée, sans clic** (case « Monter chaque soirée finie » de la carte du dossier surveillé, désactivée
  par défaut) : quand la soirée est finie (aucune nouvelle partie depuis 1 h, réglable, et rien en cours
  d'enregistrement ni d'analyse), un montage kills de toutes ses parties se fait seul : soirée découpée comme les
  statistiques (de 6 h à 6 h, un jeu à la fois), musique choisie dans le dossier de musiques du dialogue du montage,
  formats et plateforme des réglages, style choisi dans la carte (par défaut celui de `montage-styles.yaml`, « aucun »
  pour les réglages du profil seuls ; `app soiree --style`). Une notification Windows le dit (« Soirée du 16/11 : 47 kills, montage prêt »),
  un clic ouvre la vidéo. Rien n'est monté ni notifié sous 5 kills (réglable). Seules les soirées d'une capture arrivée
  dans le dossier surveillé pendant que l'option est active comptent (l'activer ne remonte pas l'historique), et une
  soirée n'est jamais remontée d'office (`output/sessions/evening-montages.json`). Seulement quand l'application est
  ouverte : ni service ni tâche planifiée. `app soiree [--date AAAA-MM-JJ] [--game wardogs] --music <musique ou
  dossier>` monte une soirée analysée à la demande, `app soiree --list` liste les soirées et celles déjà montées.

## Interface graphique (développement)

```powershell
.\gradlew.bat :app-ui:run   # lit config/ du projet : une modification de profil s'applique sans reconstruire
```

Via « Recharger », ou « Régénérer » dans l'aperçu 9:16.

**Premier lancement.** Un nouveau joueur (ni dossier surveillé, ni analyse) voit d'abord un assistant en quatre étapes
(enregistreur → jeux → langue → premier montage, « Passer » à chaque étape), rouvrable depuis Réglages → Aide →
« Premiers pas ». Il cherche les enregistreurs installés et lit leurs réglages, sans jamais rien y
changer : Outplayed (dossier des captures d'Overwolf, `Settings/SettingsPageGeneral.xml`, + `Outplayed`), OBS Studio
(profil de `user.ini`/`global.ini`, dossier d'enregistrement du mode Simple ou Avancé, pistes de `RecTracks`), NVIDIA
ShadowPlay (registre `NVSPCAPS\DefaultPathW`), FTHR Clips (`~/.fthr/settings.json` : `clips_directory`,
`recording_directory` (`<clips>\Recordings`, où FTHR écrit `FTHR_recording_<date>.mp4` : le dossier proposé),
`audio_capture_mode`), Medal (fichiers de `%APPDATA%\Medal\store`, sinon `C:\Medal`). Il montre
pour chacun le dossier, le nombre de vidéos, les jeux reconnus et si le micro est sur sa propre piste ; propose le
dossier dont la dernière vidéo est la plus récente, avec les réglages conseillés pour cet enregistreur. L'étape des jeux
liste les jeux du dossier et choisit celui du premier montage : le plus joué (un jeu reconnu d'abord), ou un autre d'un
clic. « Faire mon premier montage » surveille ce dossier (case cochée), analyse la dernière soirée de ce jeu (5 parties
au plus, à moins de 3 h l'une de l'autre) et ouvre le parcours du montage. Rien trouvé : comment enregistrer et quel
enregistreur installer. Vu une fois : `~/.highlights/first-run.json`. Pour le piloter sur une fausse machine :
`-PrecordersRoot=<dossier>` (`home`, `AppData/Roaming`, `AppData/Local`, `Program Files` dedans).

Dans l'application :
1. choisir ou glisser une ou plusieurs captures (« Ajouter des vidéos » pour compléter la liste) ;
2. régler le profil, les formats, la durée et le seuil ;
3. cliquer sur « Analyser » ;
4. relire les segments : timeline (glisser le long de la courbe parcourt la capture dans le lecteur intégré), vignettes, « ▶ Revoir » ouvre un extrait dans le lecteur, « 9:16 » affiche l'aperçu vertical avec le HUD ;
5. décocher les segments à retirer (le seuil et la durée se recalculent sans réanalyser) ;
6. retoucher à la main si besoin (voir ci-dessous) ;
7. cliquer sur « Exporter le montage ».

**Retoucher les moments.** Un moment sélectionné montre une barre de retouche : « Début » et « Fin » se déplacent de
−1 s, −0,5 s, +0,5 s ou +1 s, dans les limites de la vidéo et des longueurs du profil (`selection.minClip`/`maxClip` ;
un moment déjà étendu au-delà peut raccourcir, pas grandir). « ↑ Plus tôt » / « ↓ Plus tard » changent sa place dans
le montage (n° affiché sur chaque ligne) : l'export suit alors cet ordre manuel (`order: manual`), toutes captures de la
soirée confondues. Un double-clic sur la courbe ajoute un moment de 8 s centré à cet endroit, marqué « ajouté à la
main ». Ces retouches sont enregistrées dans la session (`origin`, `order` de chaque moment) et survivent au changement
de seuil ou de durée : un moment détecté qui recouvre un moment retouché laisse la place à la retouche.
**Lecteur intégré.** Les vidéos se lisent dans l'application : « Lire » d'une variante, « ▶ Lire » d'un export fini
(sous le résultat et dans la file des traitements), « ▶ Revoir » d'un moment, et la frise d'une session (glisser le
long de la courbe montre l'image de la capture à cet endroit, relâcher lance la lecture à partir de là, une ligne
blanche marque la tête de lecture). Lecture/pause,
barre de position (image par image pendant le glissement), temps écoulé et total ; clavier : Espace (ou K) lecture/pause,
← / → (ou J / L) 5 s en arrière ou en avant, Échap ferme. « Lecteur du système » reste à côté, en secours.
Aucune dépendance nouvelle : le FFmpeg livré décode les images réduites à 720p (RGBA brut) et le son (PCM 48 kHz vers
Java Sound) ; le son est l'horloge maîtresse, une image en retard de plus d'une trame et demie est sautée. Décodage
matériel (`-hwaccel auto`) avec repli logiciel au premier échec ; sans sortie son, lecture muette sur l'horloge murale.
Cadence plafonnée par un budget de pixels (un montage 9:16 reste à 60 img/s, une capture 21:9 passe à 30) ; si l'image
prend plus d'une seconde de retard, la lecture repart à la position du son à cadence moitié. Mesuré sur un montage
1080×1920 à 60 img/s (Ryzen 7 5800X) : écart image/son moyen 4 ms, 95 % sous 7,5 ms, 2 images sautées sur 2838,
environ 5 % du processeur.

**Retrouver une vidéo déplacée.** Une partie dont la vidéo a été déplacée ou renommée le dit (liste des parties, partie
ouverte, parcours de montage, boîte d'erreur) avec un bouton « Retrouver le fichier » : montre où elle est, l'analyse et
les retouches sont gardées, rien n'est réanalysé. La vidéo choisie doit être la même (taille à l'octet près, durée,
image, date d'enregistrement quand elle est inscrite) ; une autre vidéo, ou la même recoupée ou convertie, est refusée.
Les autres vidéos introuvables sont ensuite cherchées sous leur nom dans le même dossier (sans les sous-dossiers), et
l'application dit combien ont été retrouvées. Les vidéos ne sont que lues. À faire quand aucun export n'est en cours.

**Oublier une analyse.** Dans la liste des analyses, « Oublier » (après confirmation) retire l'analyse de la mémoire
et efface sa session ; la vidéo n'est jamais touchée et peut être réanalysée.

## Langues de l'interface

L'application parle anglais, français, espagnol, portugais du Brésil, italien, allemand, polonais, turc, russe,
japonais, coréen et chinois simplifié ; d'autres langues s'ajoutent par simple fichier. Par défaut, la langue
d'affichage de Windows (sinon l'anglais) ; le sélecteur en haut à gauche (à côté de « Highlights ») en choisit une
autre, appliquée tout de suite et retenue dans `~/.highlights/language.json` (« Langue du système » revient au
réglage de Windows). Sont traduits : toute l'interface, les messages d'erreur, les textes YouTube proposés et les
textes incrustés par défaut dans les vidéos (DOUBLE KILL / DOUBLÉ…). La ligne de commande et les journaux restent en
français.

- **Ajouter une langue** : copier `core/src/main/resources/i18n/messages.properties` (l'anglais, langue de repli) en
  `messages_<tag>.properties` (`de`, `es`, `pt_BR`, `zh_CN`…), UTF-8, et traduire les valeurs. Rien d'autre : la langue
  apparaît dans le sélecteur sous son `language.name`. `plural.rule` choisit la famille de pluriels (`one`, `zero-one`,
  `east-slavic`, `polish`, `czech`, `none`) ; une clé `….one/.few/.many/.other` est une forme plurielle choisie
  d'après `{count}`. Les `{placeholders}` se gardent tels quels.
- **Vérifier** : `.\gradlew.bat :core:test` (`BundlesTest` : clés manquantes ou en trop, placeholders différents de
  l'anglais, formes plurielles absentes, clé citée dans le code mais absente) ; `.\gradlew.bat :app-ui:test` rend
  chaque écran en français, en anglais, en pseudo-langue allongée de 40 % et dans chaque langue livrée
  (`app-ui/build/ui-snapshots/`, `en/`, `long/`, `ru/`, `ja/`…) et signale tout texte écrit en dur (`HardcodedTextTest`).
  Garder les `\u0020` de `format.listSeparator` / `format.listComma` : un éditeur (ou un outil) qui les remplace par
  une espace la fait disparaître au chargement.
- **Essayer une langue sans la choisir** : `-Dhighlights.lang=de` (ou `en-XA`, la pseudo-langue : textes accentués et
  allongés, pour voir ceux qui débordent ou ne passent pas par les traductions).
- **Textes incrustés** : les libellés DOUBLE KILL… viennent de la langue de l'interface au moment du rendu, sauf si le
  profil en donne (`story.labels.multiKill`, `montage.text.multiKillLabels`). Polices : la police du profil
  (`montage.text.font`, `story.captions.font`, Impact par défaut) sert tant qu'elle a tous les caractères du texte
  (latin, cyrillique : DOUBLE KILL, ДАБЛ КИЛЛ) ; sinon le texte passe dans une police livrée avec Windows 10/11 qui
  les a : Yu Gothic Bold (japonais), Malgun Gothic Bold (coréen), Microsoft YaHei Bold (chinois), Arial Black ou
  Segoe UI Black (autres écritures). Les sous-titres whisper suivent la même règle, mot à mot selon la phrase.
  `drawtext` n'a aucun repli : sans ce choix, un caractère absent de la police s'affiche en carré vide.

## Récap de soirée

Une vidéo highlights de toute une soirée, partie par partie : avant chaque partie, un intercalaire d'une seconde avec un
impact sonore (ceux du style story, au volume du reste)
(« PARTIE 3 – 14 KILLS », le jeu et l'heure, sur une image floutée de la partie), puis ses meilleurs moments ; à la fin,
le bilan, 2 s sur un souffle (« SOIRÉE DU 16/11 », « 47 KILLS · MEILLEURE PARTIE : N°3 (14) »). La soirée est celle des statistiques (de 6 h
à 6 h, un jeu à la fois) ; les moments de chaque partie sont recalculés avec une cible de durée partagée sur la soirée
(moments retouchés à la main gardés), et rendus par l'export habituel (style simple ou story, formats, plateforme). Une
partie sans moment n'a pas d'intercalaire mais garde son numéro. Dans l'application : « Récap de la soirée » sur chaque
soirée des statistiques (passe par la file des traitements). En ligne de commande :

```powershell
& $app recap --date 2026-09-22 --game wardogs --style story --platform tiktok
& $app recap output\sessions\a.session.json output\sessions\b.session.json   # ces parties-là, telles quelles
```

Sortie : `<jeu>_<date>_recap[_9x16].mp4` et un rapport JSON (parties montrées, kills, début de chaque carton). La carte
ou le mode d'une partie ne sont pas connus des analyses : l'intercalaire dit le jeu et l'heure.

## Clip « meilleur moment » (9:16)

Un seul moment en vidéo verticale de 15 à 30 s, prête pour TikTok ou Shorts, sans musique imposée : l'action d'origine,
le son du jeu et la voix. Bouton **Clip 9:16** sur le moment sélectionné, ou :

```powershell
& $app clip output\sessions\partie.session.json                       # le meilleur moment (le plus de kills, puis le score)
& $app clip output\sessions\partie.session.json --moment h003 --platform tiktok
```

- Monté en style story sur ce seul moment : accroche (le kill en ouverture), attente coupée en jump cuts, punch-in et
  secousse sur le kill, sous-titres de la voix si le modèle whisper est là, bruitages.
- Un moment détecté ne dure que 5 à 7 s : le clip prend la partie autour (au plus 6 s après le kill, le reste avant) et
  l'élargit jusqu'à ce que le montage, attente coupée, dure entre 15 et 30 s (22 s visées). Une partie où presque
  tout est de l'attente peut aller chercher 3 minutes avant le kill. Réglages : `edit.clip` du profil (`minDuration`,
  `maxDuration`, `target`, `lead`, `after`).
- `--platform` (ou la plateforme choisie dans l'application) : zone sûre, volume, débit, et sa durée maximale plafonne
  le clip. Fichier `<jeu>_<date>_clip_<moment>[_plateforme]_9x16.mp4`.

## Clips courts (FTHRClips, Medal, Instant Replay)

Beaucoup de joueurs ne gardent que des clips de 30 s à 2 min, sauvegardés d'une touche, au lieu de parties entières.
Highlights les traite comme une soirée de jeu :

- **Heure du clip lue dans son nom** : FTHRClips (`VALORANT_clip_from_22Nov2026_21-05-33.mp4`, format lu dans son code
  source, `FTHR_UI/main.py`), Medal (`MedalTVVALORANT20261122210533.mp4`, forme relevée sur des clips publiés, pas
  documentée) et Instant Replay de ShadowPlay / NVIDIA App (`… 2026.11.22 - 21.05.33.02.DVR.mp4`). Ces logiciels datent
  le clip de sa **sauvegarde**, c'est-à-dire de sa fin : le clip commence cette heure moins sa durée. Les clips se
  rangent et se regroupent donc dans l'ordre où ils ont été joués. FTHR nomme aussi `FTHR_recording_2026-11-22_22-28-00.mp4`,
  sans le jeu : l'heure est alors celle du **début** (vérifié sur de vrais fichiers, d'un clip de 24 s à une partie de 5 h).
- **Clip ou partie** : un nom de Medal ou d'Instant Replay, ou une capture de moins de 5 minutes, est un clip. FTHR fait
  les deux : la durée seule décide. Son nom ne dit pas le jeu : choisir le profil (ou ranger les captures dans un dossier
  au nom du jeu), sinon c'est le profil par défaut.
- **Séance** : des clips d'un même jeu sauvegardés à moins de 45 min d'intervalle forment une séance. La liste des
  analyses les range en une ligne (« 12 clips · VALORANT », de 21:04 à 22:10, leurs kills), à cocher ou ouvrir d'un coup
  pour un seul montage, et à déplier pour voir chaque clip ; les statistiques montrent une ligne par séance et la
  comptent comme une partie dans les kills par partie.
- **Clips sauvegardés deux fois** : appuyer deux fois sur la touche à 20 s d'écart donne deux clips qui partagent 40 s
  de jeu. Les kills vus par les deux (même sorte, à 1,5 s près en heure réelle) ne comptent et ne se montent qu'une
  fois ; le second clip garde ce qu'il a de nouveau. Un clip pris pendant une partie entière enregistrée à côté (OBS,
  Outplayed) en est un morceau : la partie seule compte.
- **Montage et récap de soirée** : ils prennent les clips comme les parties. Le récap montre une séance de clips sous un
  seul carton (« CLIPS – 18 KILLS », le jeu et les heures de début et de fin), sans repasser un moment déjà montré par
  le clip précédent. Si la meilleure de la soirée est une séance de clips, l'écran de fin dit « meilleure séance ».

## Statistiques par soirée

Écran **Stats** du menu : un jeu à la fois, le record, les totaux (kills, kills par partie, K/D, part de tirs à la tête,
meilleur round), et une barre par partie, kills en haut et morts en bas (16 à la fois, les plus anciennes en défilant). Cliquer une barre montre la
partie (doublés / triplés / aces / clutchs compris), à rouvrir, et le récap de sa soirée. `app stats` donne le détail
soirée par soirée.

Une même partie enregistrée deux fois (Outplayed et OBS en même temps, ou la même capture analysée deux fois) ne
compte qu'une fois. Deux captures qui se chevauchent ne sont fusionnées que si leurs horaires viennent de
l'enregistrement (date dans les métadonnées, ou nom daté par Outplayed, OBS, ShadowPlay, FTHRClips ou Medal) : des captures copiées ou
téléchargées n'ont que la date du fichier, et deux parties copiées à une minute d'écart restent deux parties.

```powershell
& $app stats                     # dix dernières soirées, jeu par jeu, et la tendance
& $app stats --game valorant --games --last 30
```

- Rien à relancer : tout vient des sessions déjà enregistrées. Rounds, multi-kills, aces et clutchs suivent les règles
  du montage kills (les chiffres concordent avec ce qu'il monte).
- **Clutchs** : en VALORANT, ceux que le jeu annonce (via Outplayed), et non plus déduits (la déduction en comptait 3
  pour 1 réel). Une partie analysée avant ce réglage a ses clutchs « inconnus » : **Mettre à jour les analyses** (ou
  `app stats --refresh`) la réanalyse, en quelques secondes. Une capture OBS, lue dans le killfeed, a ses clutchs réels,
  comptés sur les morts des deux équipes (voir « Kills dans leur round ») ; analysée avant, elle les a inconnus.
- Une **soirée** va jusqu'à 6 h du matin : la partie de 1 h compte pour la veille. Deux jeux ne se mélangent pas.
- Une capture de moins de 5 minutes est un **clip** (voir « Clips courts ») : ses kills comptent, dans la séance de
  ses voisins. La même partie enregistrée deux fois (deux captures entières qui se chevauchent de plus de moitié) ne
  compte qu'une, la plus riche en kills ; un clip pris pendant une partie enregistrée compte avec elle.
- Morts et tirs à la tête ne comptent que là où ils sont vus : un profil qui ne détecte pas les morts (Wardogs) n'a ni
  K/D ni rounds, et une partie dont les kills viennent du killfeed de secours (qui ne voit pas les tirs à la tête) est
  laissée hors du taux de headshots au lieu d'y compter pour 0 %.

## Les moments

Écran **Moments** du menu (ou `app search`) : un mur d'images de tous les moments (groupes de kills,
comme le montage kills les forme) des parties analysées, filtrés par jeu, période (7 jours, 30 jours, tout), taille
(2, 3, 4 kills et plus), aces, clutchs, « tout en headshot » ou « one taps ». Les triplés et plus sont choisis d'avance ; on clique ceux qu'on veut, puis **Montage
kills** ouvre leurs parties et le dialogue du montage, limité à ces moments.

```powershell
& $app search --clutch                                  # tous les clutchs, du plus fort au moins fort
& $app search --min-kills 2 --headshots --last 7        # doublés et plus, tout en headshot, 7 dernières soirées
& $app search --min-kills 3 --montage D:\Musique --platform tiktok   # montage des triplés et plus
& $app search --onetaps --montage D:\Musique --platform tiktok       # montage onetaps
```

- L'arme n'est pas un critère : ni VALORANT ni Outplayed ne la transmettent (les événements n'ont qu'un numéro d'ordre).
- Mêmes parties que les statistiques : une partie enregistrée deux fois ne donne ses moments qu'une fois.
