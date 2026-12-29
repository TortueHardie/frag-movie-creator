# Installer et faire tourner Highlights

Installation, mise à jour, désinstallation, et comment l'application s'adapte à chaque machine. Retour au [README](../README.md).

## Installer l'application (Windows)

Rien à compiler ni à installer d'autre. Dans [les releases du dépôt](../../../releases/latest), prendre :

- **`Highlights-<version>.msi`** : double-clic, l'installation se fait dans le profil de l'utilisateur
  (`%LOCALAPPDATA%\Highlights`), sans droits administrateur, avec un raccourci sur le bureau et dans le menu Démarrer ;
- **`Highlights-<version>-portable.zip`** : la même application sans installation, à décompresser puis lancer
  `Highlights\Highlights.exe` (clé USB, poste verrouillé…).

Tout est inclus : Java, FFmpeg, le modèle YAMNet et les profils de jeu ; ni Outplayed ni carte graphique particulière
ne sont nécessaires.

**Configuration requise**

| | Minimum | Recommandé |
|---|---|---|
| Système | Windows 10 64 bits | Windows 11 64 bits |
| Mémoire vive | 8 Go | 16 Go (pour analyser ou monter pendant qu'un jeu tourne) |
| Carte graphique | facultative : sans elle, encodage par le processeur (libx264), plus lent | NVIDIA (NVENC), AMD (AMF) ou Intel (QSV) : export bien plus rapide |

Ce que coûte un traitement, mesuré sur une vraie soirée (captures 3440×1440 à 60 img/s) : l'application seule occupe
550 à 800 Mo (interface, Java, modèle YAMNet), dont 50 à 150 Mo de données Java pendant une analyse ; chaque FFmpeg
lancé à côté prend 60 à 380 Mo (décodage pour l'analyse, rendu pour l'export), deux au plus à la fois. Avant de lancer
une analyse, Highlights vérifie qu'au moins 1 Go de mémoire est disponible (1,5 Go pour un export ou un montage) ;
sinon il explique quoi fermer, au lieu de laisser Windows ou FFmpeg arrêter le traitement en route (« Lancer quand
même » reste possible). Si la mémoire Java s'épuise malgré tout, le traitement s'arrête avec un message et
l'application reste ouverte.

Réglages de Java dans le lanceur (`app-ui/build.gradle.kts`) : petit tas de départ (`-Xms64m`) pour démarrer même
quand la mémoire de Windows est presque pleine (les plantages « G1 failed to reserve 512 MB » venaient de la réserve
de départ par défaut, 1/64 de la RAM), plafond à 25 % de la RAM plutôt qu'une taille fixe (2 Go sur un PC de 8 Go,
largement au-dessus des 150 Mo mesurés, le reste pour Windows, le jeu et FFmpeg), et mémoire rendue à Windows après
30 s sans travail (`G1PeriodicGCInterval`), utile quand l'application surveille un dossier pendant qu'on joue.

**Signaler un problème** : menu **?** en haut à gauche → « Signaler un problème » (aussi proposé dans chaque boîte
d'erreur, et au lancement qui suit un plantage). Highlights prépare un fichier ZIP et montre ce qu'il contiendra avant
de l'enregistrer (sur le Bureau par défaut) : journaux récents, rapports de plantage de Java (`hs_err_pid*.log`),
diagnostic (version, Windows, mémoire, carte graphique, FFmpeg, encodeurs, détecteurs, profils), et l'analyse ou le
rapport de montage ouverts. Jamais de vidéo, de musique, d'identifiant OAuth (`client_secret*.json`) ni de jeton YouTube ;
le dossier personnel et le nom d'utilisateur Windows sont remplacés par `~` et `<user>` dans chaque fichier, jetons et
adresses e-mail masqués. Rien n'est envoyé : la page « nouveau ticket » de GitHub s'ouvre préremplie (version,
système, questions à compléter), il reste à y glisser le ZIP. Le menu ouvre aussi le dossier des journaux
(`~/.highlights/logs`).

L'installeur n'étant pas signé, Windows affiche « Windows a protégé votre ordinateur » : « Informations
complémentaires », puis « Exécuter quand même ». (Signer demanderait un certificat payant.)

**Mettre à jour** : au démarrage, Highlights regarde s'il existe une release plus récente et propose « Mettre à jour » :
le MSI est téléchargé (taille et empreinte vérifiées), l'application se ferme, s'installe par-dessus dans le même
dossier puis se relance. À la main, il suffit aussi de lancer le MSI de la nouvelle version. Il remplace l'installation existante au lieu de
s'ajouter à côté : une seule entrée dans « Applications installées », une seule application dans le menu Démarrer.
Relancer l'installeur d'une version déjà installée ne crée pas non plus de doublon. Les profils modifiés dans
`%APPDATA%\Highlights\config` sont conservés ; les fichiers livrés qui n'ont pas été retouchés sont mis à jour.

**Désinstaller** : Paramètres Windows → Applications → Applications installées → Highlights → Désinstaller (ou un
clic droit sur l'application dans le menu Démarrer). L'application, FFmpeg livré avec elle et les raccourcis du bureau
et du menu Démarrer sont retirés. Les montages déjà produits (`Vidéos\Highlights`) et la configuration
(`%APPDATA%\Highlights`) restent en place : à supprimer à la main si vous n'en voulez plus.

Ces parcours sont rejoués sur une machine Windows neuve à chaque publication (`.github/workflows/installeur-verif.yml`) :
installation, mise à jour vers une version plus récente, réinstallation de la même version, désinstallation, avec
contrôle du registre, des fichiers et des raccourcis après chaque étape. Chaque construction vérifie en plus, dans le
MSI lui-même, qu'il s'installe sans droits administrateur et qu'il porte un code de mise à niveau.

## Marche avec n'importe quelle configuration

Rien à régler avant d'analyser une première capture : l'application s'adapte à ce qu'elle trouve.

- **Outplayed ou pas** : les événements du jeu (kills, morts) viennent d'Outplayed quand il est là. Sinon, pour
  VALORANT, ils sont lus dans le killfeed de la capture (voir [Détection](detection.md)) ; pour les autres jeux ce signal est simplement
  absent, les autres (volume, voix, rires, icônes du HUD) continuent et leur poids est redistribué.
- **Pistes audio** : elles sont désignées par leur rôle (`game`, `mic`, `mix`, `chat` = voix des coéquipiers), pas par
  leur numéro, et le joueur n'a rien à régler. Outplayed en écrit trois (mix, jeu, micro), OBS une ou deux (jeu puis
  micro), FTHRClips une piste « Default Mix », le micro et, au choix, une piste par application ou par appareil
  (« Gaming », « Chat » de SteelSeries Sonar). Ordre de décision : la description que l'enregistreur écrit à côté de la
  vidéo (FTHRClips : `<clip>.mp4.fthr-audio.json`), puis les titres des pistes (mots de toutes les langues de
  l'application, en début de mot : « Call of Duty » n'est pas un mix), puis l'écoute (quatre passages de 15 s, toutes
  les pistes ensemble, énergie par tranche de 20 ms : une copie d'une autre piste est écartée, une piste muette aussi,
  une piste dont l'énergie est la somme des autres est le mix, celle qui sonne presque tout le temps est le jeu), enfin
  leur nombre. Le montage garde tout le son sans le doubler : la piste de mix si elle existe, sinon les pistes
  qu'aucune autre ne contient déjà (les pistes d'application de FTHRClips sont dans sa « Default Mix »). Pour imposer
  des index : `audio: { game: 1, mic: 2, chat: 3 }` dans le profil.
  Exception : les noms des pistes de SteelSeries Sonar enregistrées par FTHRClips, souvent faux. FTHRClips réunit en un
  fichier les morceaux coupés à chaque alt-tab, chacun avec ses pistes dans un ordre à lui, et ne garde que les noms du
  premier (cause probable, déduite de ces fichiers). Mesuré le 29/12/2026 : dans onze captures VALORANT sur quinze à plusieurs
  pistes, les noms sont faux la moitié du temps ou plus, et les pistes échangent leur contenu en cours de route. L'analyse
  les vérifie donc à l'écoute, 4 s toutes les 40 s (10 à 35 s de plus par partie) : le jeu est en vraie stéréo ; le
  micro garde un souffle (−110 à −125 dB) quand le joueur se tait ; le chat, lui, tombe au zéro numérique. Sans preuve
  nette, les noms restent. Contrôlé par les voix : aucun des 564 passages attribués au chat ne ressemble au joueur. Les
  autres enregistreurs ne sont pas concernés : un micro d'OBS derrière un « noise gate » tombe lui aussi à zéro. Limites :
  l'échange est situé à quelques secondes près (à 20 s près au pire, si personne ne parle autour), et une capture à
  piste unique, ou à quatre pistes et plus, s'en tient aux noms. Une capture qui n'a que des voix (jeu non enregistré)
  n'a pas de tirs : avant, la voix du joueur y passait pour des tirs. `app probe` et `app doctor` n'écoutent pas : ils
  montrent les rôles d'après les noms.
- **Format d'écran** : les zones du HUD mesurées sur un écran ultrawide sont converties pour une capture 16:9 (et
  l'inverse). Une zone garde sa taille et sa distance au bord auquel elle est accrochée, comme le fait l'interface du
  jeu ; il suffit de déclarer la capture de référence (`referenceWidth`/`referenceHeight`, ou `vertical.reference`).
- **Carte graphique** : AMD, NVIDIA, Intel et Apple sont essayés dans l'ordre, chacun par un vrai encodage de test, avec
  repli sur l'encodeur logiciel. Le décodage matériel est en `auto` et retombe en logiciel si le rendu échoue.
- **Résolution et cadence** : le montage ne dépasse jamais celles de la capture (un enregistrement 720p à 30 img/s n'est
  ni agrandi ni dupliqué), et un montage mélangeant plusieurs captures les ramène toutes au format de la première.
- **Plusieurs captures, un seul montage** : toute une soirée d'un coup, une capture par partie. Chaque capture est
  analysée et garde sa session ; la cible (`--top`, `--duration`) vaut pour l'ensemble, si bien que « les 8 meilleurs
  moments » sont les 8 meilleurs de la soirée et non 8 par partie. Les meilleurs moments se suivent dans l'ordre où les
  parties ont été jouées (date d'enregistrement de la capture, sinon date du fichier), quel que soit l'ordre dans lequel
  les fichiers sont donnés. Le montage kills, lui, place les kills sur la musique sans tenir compte de la partie
  d'origine (sauf avec `--chronological`).
- **Micro absent, capture muette, OCR de Windows indisponible** : chaque signal manquant est signalé et ignoré, jamais
  bloquant.

Pour voir ce que ça donne sur une machine donnée :

```powershell
& $app doctor                       # FFmpeg, encodeurs utilisables, prérequis des détecteurs, profils
& $app doctor D:\Videos\partie.mp4  # + format d'écran, rôle des pistes, profil retenu, détecteurs actifs
```
