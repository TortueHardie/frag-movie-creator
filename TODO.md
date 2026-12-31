# À faire

Pistes encore ouvertes. Ce qui est fait est décrit dans `docs/` ; l'historique détaillé des mesures est dans
l'historique Git de ce fichier (avant le 30/11/2026).

Priorité : un moteur de montage kills irréprochable, capable de sortir des montages de niveau professionnel.

## À juger sur un vrai rendu (choix du joueur)

- [ ] Kills au contretemps : jugés sans différence sur « Big Dawgs » (29/12) ; la règle n'y joue d'ailleurs plus (drop en plans d'un temps). La retirer ?
- [ ] Zoom d'approche du rythme rapide ; recadrage fixe plus serré pas fait (il couperait le HUD).
- [ ] Plans coupés dans l'attente (`cuts.jumpCuts`) ; plusieurs coupes dans un plan de 16 temps, plans d'inspection
  d'arme : pas faits.
- [ ] Ouverture vitrine : inspection d'arme non repérée, un ennemi lointain peut se voir.
- [ ] Montage des réactions : seuil `rise`, gain du micro, longueur des plans.
- [ ] Webcam : hauteur du bandeau (30 %), liseré, coins arrondis, coin du 16:9.
- [ ] Onetaps : élan de la drop, ralenti rejoué du one tap, ajout des meilleurs autres headshots.

## À valider sur de vraies données

- [ ] `perClip` (2,5 s) et `min` (12 s) de `montage.length`.
- [ ] Ennemi visible au kill (`picture`) : mesuré sur dix enregistrements VALORANT, contour rouge en 3440x1440 ; autres couleurs de
  contour, 16:9, autres jeux (pas de contour coloré ailleurs) à mesurer.
- [ ] Goûts appris (choix de variantes, corrections de l'éditeur) : démontrés sur données synthétiques seulement.
- [ ] Ressenti par musique : recueillir les réponses, vérifier que le modèle s'active.
- [ ] Webcam réelle (OBS, fichier séparé et second flux) : calage au son, recherche « auto ».
- [ ] Refaire les mesures de calage sur des copies des montages de référence à l'audio intact.

## Détection

- [ ] VALORANT, trois kills encore mal calés en 1.14.1 (`exact` de `verite/valorant/`) : ligne datée trop tard, de 1,35 s
  (29/12, 8:56) et 1,75 s (09/12, 43:08) ; double à la capacité posé deux fois sur le premier kill (29/12, 59:54).
- [ ] VALORANT, faux kills sans icône : résurrection d'un allié par le joueur (09/12, 19:48), Phoenix sous « Run it Back »
  (09/12, 28:38). L'icône de kill sous le réticule les départagerait.
- [ ] Instants exacts (`exact`) pour WARDOGS, CS2 et Apex : calage jamais mesuré à l'image près hors VALORANT.
- [ ] Vérité terrain VALORANT complète (compteur de munitions, `kill-confirm`).
- [ ] VALORANT : icône du chargeur et icône headshot du killfeed vérifiées en 16:9 / 1080p / 1440p.
- [ ] VALORANT, kills à la capacité : mesurer le rappel (le compteur reste-t-il immobile avec une capacité en main ?) ;
  ultis d'arme (Jett, Chamber, Raze) non vérifiés.
- [ ] Clutch réel : rounds gagnés au spike invisibles dans le killfeed ; vérifier en 1080p et 1440p.
- [ ] Apex : lire les morts du joueur, vérifier sur une capture non montée en 1080p.
- [ ] Marathon : vérifier une capture 16:9 ; relever la vérité d'une partie entière en français (aucune sur le disque au 28/12).
- [ ] Marathon : deux mises à terre à 6 s d'écart, la seconde ligne prenant la place de la première, n'en comptent qu'une
  (`verite/marathon/`, 2 kills sur 5) : distinguer une ligne disparue puis remplacée d'une ligne mal lue.
- [ ] LoL : kills sans Outplayed (compteur K/D/A en haut à droite, lisible à l'œil en 3440x1440) ; mesurer une partie sur la Faille.
- [ ] CS2 : assistances restantes (9:26 et 16:43) ; une seule capture 480p mesurée.
- [ ] Fortnite : capture 1080p, joueur mort qui regarde un coéquipier.
- [ ] WARDOGS et captures sans compteur lisible : nombre de balles au son seulement, moins sûr dans les rafales.

## Idées

- [ ] Couleurs accordées au skin de l'arme.
- [ ] Protéger arme et HUD du flou par vecteurs pendant un flick (masque de l'arme).
- [ ] Retouche des moments : poignées à la souris (zoom de la frise), glisser-déposer pour l'ordre.
- [ ] Profils de plateforme : replacer aussi le HUD 9:16 dans la zone sûre de TikTok.
- [ ] Recherche par arme (icône d'arme du killfeed).
- [ ] Export TikTok (Content Posting API) : demande une application TikTok validée.
- [ ] Modèle ML entraîné sur les moments gardés ou décochés.
