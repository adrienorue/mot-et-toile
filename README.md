# Mot et Toile

 
[Installer la dernière version Android](https://github.com/adrienorue/mot-et-toile/releases/latest/download/Mot-et-Toile.apk) · [Toutes les versions](https://github.com/adrienorue/mot-et-toile/releases)

**Passage de la 1.x ou d’une version de test à la 2.0.0** — Téléchargez l’APK, notez vos réglages puis désinstallez l’ancienne application. Cette opération efface les données locales. Installez l’APK et sélectionnez « Activer le fond animé ». La nouvelle signature permet les mises à jour suivantes avec la même clé.

Pour publier après la 2.0.0, augmentez `versionCode` et `versionName`. Configurez les secrets GitHub Actions avec la clé de publication v2 sauvegardée en privé. Utilisez le fichier PKCS#12 encodé en base64 pour `APK_KEYSTORE_BASE64`, l’alias `mot-v2` pour `APK_KEY_ALIAS` et le même mot de passe pour `APK_KEYSTORE_PASSWORD` et `APK_KEY_PASSWORD`. Lancez ensuite Actions → Publier une version Android → Run workflow sur main. Le workflow vérifie l’empreinte du certificat avant publication. Les mises à jour du catalogue sont indépendantes.
À chaque réveil de l’écran, découvrez un mot ou une tournure sur un tableau. Une définition courte accompagne le mot. Le titre du tableau et le nom de l’artiste figurent en gris italique au bas du cartouche.

## Sur le téléphone

1. Installez l’APK sur Android 8 ou ultérieur et ouvrez **Mot et Toile**.
2. Conservez le changement à chaque réveil et la disposition pour le verrouillage.
3. Lancez l’aperçu système du fond animé. Choisissez **Écran de verrouillage** si Android le propose, ou **Accueil et verrouillage**.
4. Éteignez puis rallumez l’écran deux fois pour vérifier la rotation.

Si une grande horloge sur deux lignes masque la définition, activez **Grande horloge** dans les réglages. Le cartel compact privilégie le mot, la définition et les crédits. Si les raccourcis du bas le recouvrent, choisissez une petite horloge Android et conservez la disposition normale.

Le téléphone décide des destinations disponibles. Certains modèles réservent les fonds animés à l’accueil. Si un carrousel du constructeur remplace le fond de verrouillage, désactivez ce carrousel. L’horloge et les notifications restent sous le contrôle du système et peuvent recouvrir une partie du texte.

Le changement se fait lorsque le fond redevient visible après extinction. Le déverrouillage qui suit conserve la même association. Le mode quotidien et le passage manuel sont également disponibles.

## Collections

La collection embarquée comprend 910 fiches de vocabulaire et 3 528 œuvres, dont 41 reproductions intégrées. Les 80 nouvelles fiches comportent chacune une définition et un exemple d’emploi. Les entrées personnelles et les aphorismes restent dans la collection.

Les ajouts automatiques proviennent du [Wiktionnaire](https://fr.wiktionary.org/wiki/Wiktionnaire:Licence) sous CC BY-SA 4.0. Leur fiche indique les crédits et la version source. Le sens retenu doit porter une marque d’usage rare, littéraire, poétique ou vieillie. Ce critère reste une approximation de la rareté. Les ajouts automatiques ne sont pas relus individuellement. Le fichier `scripts/retired_words.txt` empêche la réintroduction des entrées écartées.

Les titres fournis par les musées permettent d’écarter les pages de texte, les feuillets blancs et les colophons. La galerie conserve notamment les scènes peintes et les bordures illustrées. L’album iPhone limite les répétitions par artiste identifié, titre et numéro d’acquisition à Cleveland. Les œuvres anonymes restent indépendantes quand leurs titres et leurs numéros diffèrent.

La sélection embarquée fonctionne dès la première ouverture en mode avion. Le téléphone conserve aussi des images téléchargées récemment. Il charge progressivement les reproductions pour limiter le stockage et éviter un téléchargement à chaque réveil.

Le [catalogue](catalog/latest.json) contient les notices et les liens vers les reproductions. Les tableaux proviennent du [Met Open Access](https://www.metmuseum.org/policies/image-resources) et du [Cleveland Museum of Art](https://www.clevelandart.org/open-access). Les musées conservent leurs titres de catalogue, souvent en anglais. Par défaut, le tableau entier apparaît au-dessus du texte sur fond sombre. Désactivez « Afficher le tableau en entier » pour retrouver le plein écran recadré. Les mots et les tableaux sont tirés indépendamment.

La tâche GitHub de renouvellement tente chaque jour d’enrichir les deux collections. Une source indisponible peut retarder les ajouts. La synchronisation du téléphone est distincte, selon le réseau et les contraintes de batterie. Une nouvelle notice ne nécessite aucune réinstallation. Une ancienne version Android conserve toutefois ses propres notices intégrées. Pour retirer celles-ci, il faut une version compilée avec les nouvelles collections.

## Données et réseau

Aucun compte dans l’application. Les préférences et la sélection restent sur le téléphone. Les requêtes HTTPS transmettent l’adresse IP aux hébergeurs contactés, notamment GitHub, Cleveland et le Met, ainsi qu’au serveur choisi si vous remplacez le flux. Par défaut, les téléchargements se font en Wi-Fi.

## Compilation

Avec JDK 17 et Android SDK 35, exécutez `./gradlew testDebugUnitTest lintDebug assembleDebug`. L’APK se trouve dans `app/build/outputs/apk/debug/`. Sous Windows, utilisez `gradlew.bat`.

Dans [Actions](../../actions), le workflow Android fournit également une archive contenant un APK de test. Deux compilations de test peuvent utiliser des clés différentes. Android exige la même signature pour conserver une installation lors d’une mise à niveau. Pour une diffusion durable, utilisez une clé de publication sauvegardée et les quatre secrets décrits dans [le workflow](.github/workflows/android.yml). Ne publiez jamais la clé.

## Vérification sur appareil

- Tester la première ouverture sans réseau et le passage manuel.
- Vérifier le cadrage avec l’heure, une notification et le lecteur d’empreintes.
- Vérifier qu’un aller-retour dans une autre application ne change pas le mot.
- Vérifier le passage verrouillage puis accueil, la reprise après redémarrage et la conservation du catalogue hors connexion.
