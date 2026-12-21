# Recettes depuis un dépôt GitHub public

Chaque robot peut suivre plusieurs dépôts publics en lecture seule. Les personnes qui suivent un même dépôt voient les recettes publiées sur sa branche par défaut.

## Essai en mode démo

Sur une tablette Android de test ou un émulateur sans installation de Toque, ouvrir l’APK de débogage et laisser la machine en mode démo. L’APK utilise le même identifiant que Toque. Il peut remplacer une installation existante.

1. Préparer un dépôt GitHub public contenant le dossier `recettes/` à sa racine sur la branche par défaut. Y placer au moins un [fichier Toque](RECIPES.md) avec un identifiant par recette.
2. Ouvrir **Réglages → Recettes → GitHub → Relier un dépôt**. La rangée des sources défile horizontalement. Saisir `compte/depot` ou l’URL HTTPS de sa page GitHub.
3. Vérifier la date de synchronisation. Dans le catalogue, ouvrir le filtre des sources et choisir **GitHub**. La première synchronisation doit réussir pour mémoriser le dépôt.
4. Modifier le titre d’une recette en conservant son identifiant sur GitHub. Appuyer sur **Synchroniser** ou attendre le prochain passage automatique. La fiche est remplacée. Les favoris et les annotations locales sont rattachés au même identifiant.
5. Répéter **Relier un dépôt** pour chaque abonnement. **Délier** retire uniquement les recettes du dépôt choisi. Les recettes locales créées avec **Ma version** sont indépendantes.

## Signature des recettes

Le champ facultatif `"author": "Lili Citron"` de chaque recette contient un nom ou un pseudo public de 80 caractères au maximum. Il est affiché sur la fiche avec le dépôt d’origine. Ce nom est déclaré par la personne qui rédige le fichier, sans vérification d’identité. Si le champ manque, seul le dépôt est affiché. La recherche reconnaît les auteurs et les noms de dépôt.

Les identifiants sont propres à chaque dépôt. Deux fiches nommées `pain` dans deux dépôts différents coexistent avec leurs propres favoris et notes. Une erreur de téléchargement ou de validation dans un dépôt laisse les autres se synchroniser.

## Fonctionnement

L’application vérifie la branche par défaut avec `api.github.com`. Si la révision change, elle consulte son arborescence et récupère les fichiers `recettes/**/*.json` et éventuellement `recettes.json` à la racine depuis `raw.githubusercontent.com`. Les lectures ciblent la même révision. Aucun compte GitHub, jeton, serveur ou workflow GitHub Actions n’est nécessaire sur le robot.

Le contrôle démarre au premier passage de la minuterie de Toque, environ une minute après ouverture, avec une horloge réglée. La vérification a ensuite lieu toutes les heures, avec une nouvelle tentative après 15 minutes en cas d’erreur. Le contrôle automatique attend si une cuisson est active. Il fonctionne quand Toque est au premier plan. La synchronisation manuelle reste disponible.

Utiliser des identifiants uniques de 1 à 80 caractères ASCII formés de lettres, chiffres, tirets et tirets bas et commençant par une lettre ou un chiffre. Conserver un texte par étape. Les images distantes sont ignorées. Limites par dépôt pour le Connect : 100 fichiers, 256 Kio par fichier, 2 Mio au total, 500 recettes, 200 étapes par fiche, arborescence GitHub de 1 Mio au maximum.

Une erreur de téléchargement, un catalogue vide, un doublon ou un réglage refusé interrompt le remplacement. Une révision valide remplace le catalogue GitHub dans une transaction SQLite, y compris les suppressions. Les réglages importés sont soumis aux vérifications de Toque et à la confirmation sur le robot. La synchronisation ne lance aucune cuisson.
