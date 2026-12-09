# Mot et Toile sur iPhone

Ouvrir [la galerie](https://adrienorue.github.io/mot-et-toile/) dans Safari. Enregistrer plusieurs compositions dans Photos puis les réunir dans un album « Mot et Toile ». Dans Réglages → Fond d’écran → Ajouter un fond d’écran → Photos aléatoires, sélectionner cet album et choisir le changement au verrouillage.

## Alimenter l’album avec Raccourcis

Créer une automatisation personnelle quotidienne après 9 h, heure de Paris, et choisir l’exécution immédiate. Pour une seule image, utiliser les actions suivantes.

1. URL — https://adrienorue.github.io/mot-et-toile/daily.jpg
2. Obtenir le contenu de l’URL.
3. Enregistrer dans l’album photo « Mot et Toile ».

Exécuter une première fois pour accorder les autorisations Photos et réseau. Pour douze images, remplacer l’adresse par https://adrienorue.github.io/mot-et-toile/daily.zip puis intercaler « Extraire l’archive » et un filtre sur l’extension jpg avant l’enregistrement. Les anciennes images restent dans Photos. Éviter de relancer plusieurs fois le même jour pour limiter les doublons.

[Crédits de la sélection du jour](https://adrienorue.github.io/mot-et-toile/daily/sources.txt). La galerie publie douze compositions chaque matin vers 06 h 12 UTC. Les images du lot utilisent les reproductions disponibles auprès des musées ou la sélection embarquée en secours.

Pour tester localement depuis la racine du dépôt, installer Node 22 et zip, puis lancer :

```sh
npm install --no-save sharp@0.34.5
node scripts/iphone.cjs
(cd web && zip -q daily.zip daily/*)
python3 -m http.server 8000 --directory web
```

Le catalogue distant nécessite Internet. Le partage natif du navigateur peut nécessiter HTTPS.
