# Mot et Toile sur iPhone

[Ouvrir la galerie](https://adrienorue.github.io/mot-et-toile/) · [Dictionnaire](https://adrienorue.github.io/mot-et-toile/explore.html) · [Crédits du jour](https://adrienorue.github.io/mot-et-toile/daily/sources.txt)

## Ajuster le cadrage sur iPhone 15

Les nouveaux JPEG mesurent 1 179 × 2 556 pixels. Le tableau et la définition sont centrés avec des marges pour l’horloge et les commandes. La place réellement disponible dépend des widgets et du cadrage choisi par iOS.

Exemple à enregistrer directement, [Persiflage](https://adrienorue.github.io/mot-et-toile/persiflage.jpg), avec [L’Adoration des bergers](https://www.clevelandart.org/art/1916.781) du Cleveland Museum of Art.

Dans [l’aperçu](https://adrienorue.github.io/mot-et-toile/#framing), pince à deux doigts ou utilise le curseur **Taille**. Tu peux aussi décaler le contenu vers le haut ou le bas. **Recentrer** rétablit les réglages initiaux. Choisis ensuite **Enregistrer l’image**.

Pour une image déjà dans Photos, ouvre **Recadrer un ancien fond** et sélectionne le JPEG original, sans les commandes de l’écran verrouillé. Le site repère les marges unies et recentre le contenu sur ton appareil. Enregistre le résultat et remplace l’ancienne image dans ton album.

Pour plusieurs images, le menu **Cadrage du lot** permet de réduire toutes les fiches à 88 % ou 76 %. Les archives fixes utilisent le cadrage standard.

## Télécharger un lot au hasard

Dans [Un lot au hasard](https://adrienorue.github.io/mot-et-toile/#batch), choisis une quantité, touche **Préparer le lot** puis **Télécharger le ZIP**. Décompresse le fichier dans Fichiers et ajoute les JPEG à Photos. Les références figurent dans `sources.txt`.

Le tirage utilise les 200 fonds de la galerie. L’album comporte au maximum une œuvre par titre, par artiste identifié et par série repérée grâce au numéro d’acquisition du musée de Cleveland. Tu peux toujours choisir une autre illustration de la même série dans [Tableaux](https://adrienorue.github.io/mot-et-toile/explore.html?section=tableaux).

Le tirage aléatoire écarte chaque mot et chaque tableau des lots déjà téléchargés depuis cette page dans ce navigateur. Quand le choix est épuisé, attends les nouveautés ou utilise **Effacer l’historique des lots**. Un téléchargement annulé après avoir touché le lien peut déjà être compté.

Les deux archives fixes restent téléchargeables à l’identique. Leur ouverture depuis la page les inscrit dans l’historique du tirage aléatoire. Les téléchargements directs, les raccourcis iOS et les autres appareils ont un historique indépendant. Effacer les données du site supprime cet historique.

## Première installation

1. Dans Photos, créer un album vide **Mot et Toile**.
2. Dans Safari, télécharger [les 200 fonds](https://adrienorue.github.io/mot-et-toile/album.zip). Dans Fichiers → Téléchargements, toucher le ZIP pour le décompresser.
3. Dans le dossier, sélectionner les JPEG uniquement et utiliser Partager → Enregistrer les images. Dans Photos, sélectionner ces images récentes et les ajouter à l’album.
4. Dans Réglages → Fond d’écran → Ajouter un fond d’écran → Photos aléatoires, choisir cet album. Régler la fréquence sur **Au verrouillage**, puis valider. Ajuster le zoom si nécessaire.

## Ajouter automatiquement vingt images chaque matin

Dans Raccourcis, créer un raccourci nommé **Renouveler Mot et Toile** avec ces actions dans l’ordre. Le libellé peut varier selon iOS.

1. **URL** — copier exactement `https://adrienorue.github.io/mot-et-toile/daily.zip`.
2. **Obtenir le contenu de l’URL** avec la méthode GET.
3. **Extraire l’archive** reçue.
4. **Répéter avec chaque élément** des fichiers extraits.
5. Dans la boucle, **Obtenir les images de l’entrée** sur l’élément répété, puis **Enregistrer dans l’album photo** en choisissant **Mot et Toile**.
6. Fermer la boucle. Autoriser l’accès au réseau et à Photos lors de la première exécution.

Dans Automatisation → + → Heure de la journée, choisir 9 h, tous les jours, Exécuter immédiatement, puis sélectionner ce raccourci. Si tu as déjà importé les 200 fonds aujourd’hui, attends demain pour le premier essai. Le lot du jour est inclus dans les 200.

Pour télécharger seulement un fond par jour, utiliser [daily.jpg](https://adrienorue.github.io/mot-et-toile/daily.jpg) et enregistrer directement l’image après l’étape 2.

## Ce qui se renouvelle

Le site conserve 200 fonds et en remplace 20 chaque matin vers 06 h 12 UTC. L’heure de publication peut varier. Une deuxième importation du même lot crée des doublons.

L’album de l’iPhone s’enrichit indépendamment. Le site ne peut pas retirer des images de Photos. Pour garder environ 200 fonds, retirer périodiquement les plus anciens **de l’album uniquement**. Aucune suppression de la photothèque n’est programmée. iOS choisit l’ordre et peut répéter une image. Dans le générateur, l’historique des associations est propre au navigateur.

## Hébergement local facultatif

Avec Node 22 et zip, depuis la racine du dépôt, lancer les commandes suivantes puis ouvrir http://localhost:8000. Le catalogue et les musées nécessitent une connexion. Le partage natif peut nécessiter HTTPS.

```sh
npm install --no-save sharp@0.34.5
node scripts/iphone.cjs
(cd web/daily && zip -q ../daily.zip *.jpg)
(cd web/album && zip -q ../album.zip *.jpg list.json history.json)
python3 -m http.server 8000 --directory web
```
