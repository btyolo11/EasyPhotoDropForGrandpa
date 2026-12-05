# [EasyPhotoDropForGrandpa](https://github.com/btyolo11/EasyPhotoDropForGrandpa)

EasyPhotoDropForGrandpa envoie les photos, vidéos et fichiers d’un téléphone Android vers un Mac ou un PC Windows sur le même réseau. Les appareils s’appairent une fois. L’application fonctionne gratuitement et hors ligne, sans compte ni serveur distant.

| Application | Appareils | Fichier |
| --- | --- | --- |
| EasyPhotoDropForGrandpa pour Android | Android 14 et versions ultérieures, dont Galaxy A35 et S24 Ultra | `PhotoDrop.apk` |
| EasyPhotoDropForGrandpa pour macOS | macOS 13 Ventura et versions ultérieures, Mac Intel 64 bits et Apple Silicon | `PhotoDrop.dmg` |
| EasyPhotoDropForGrandpa pour Windows | Windows 11 x64 et éditions Windows 10 x64 prises en charge par .NET 10 | `PhotoDrop-Setup.exe` |

## Télécharger et installer

Les installateurs sont joints aux [versions GitHub](https://github.com/btyolo11/EasyPhotoDropForGrandpa/releases) après compilation réussie d’une version. Pour tester une compilation intermédiaire, ouvre [GitHub Actions](https://github.com/btyolo11/EasyPhotoDropForGrandpa/actions), sélectionne un passage réussi de **Compiler EasyPhotoDropForGrandpa** et télécharge les archives **PhotoDrop-Android**, **PhotoDrop-macOS** et **PhotoDrop-Windows** dans **Artifacts**. GitHub peut demander de se connecter pour télécharger ces archives.

1. Sur le Samsung, télécharge l’APK sur le téléphone. Ouvre-le depuis **Mes fichiers**. Si Android demande l’autorisation d’installer depuis cette source, suis le dialogue du téléphone. L’autorisation s’applique à l’application qui ouvre l’APK.
2. Sur le Mac, ouvre le DMG et glisse **EasyPhotoDropForGrandpa** dans **Applications**. Ouvre EasyPhotoDropForGrandpa depuis ce dossier. Autorise l’accès au réseau local si macOS le demande. Le dossier par défaut est **Téléchargements/PhotoDrop**.
3. Le DMG personnel est signé ad hoc. Selon la version de macOS et la provenance du fichier, Gatekeeper peut bloquer son premier lancement. Pour une copie dont tu as vérifié la provenance, suis la procédure d’ouverture décrite par Apple. [Aide Apple](https://support.apple.com/fr-fr/102445)

## Tester sur Windows

Télécharge `PhotoDrop-Setup.exe` dans les versions GitHub et exécute-le sur ton PC. L’installateur est autonome, installe EasyPhotoDropForGrandpa pour ta session et est une version de test sans signature Authenticode. Si le pare-feu Windows te demande une autorisation de réseau, sélectionne uniquement le réseau privé que tu utilises pour le test. Le dossier par défaut est **Téléchargements → PhotoDrop**.

Ouvre EasyPhotoDropForGrandpa simultanément sur le Samsung et sur le PC. Le PC apparaît sous **Ordinateurs à proximité**. Si la découverte est indisponible, saisis l’adresse IPv4 et le port affichés côté Windows dans **Saisir une adresse IP** sur Android. L’APK v0.2.0 emploie les libellés « Ordinateur ». L’APK v0.1.0 utilise déjà le même protocole et affichera encore des libellés « Mac ».

Fermer la fenêtre Windows laisse EasyPhotoDropForGrandpa actif. Double-clique sur l’icône près de l’horloge pour la rouvrir, ou utilise **Quitter EasyPhotoDropForGrandpa** dans son menu. L’ouverture automatique, le dossier et les appareils approuvés se trouvent dans **Réglages**.

## Envoyer des fichiers

1. Ouvre EasyPhotoDropForGrandpa sur l’ordinateur. Mets les deux appareils sur le même Wi-Fi.
2. Sur le Samsung, sélectionne des fichiers dans EasyPhotoDropForGrandpa ou dans **Galerie → Partager → EasyPhotoDropForGrandpa**. L’option **Sélectionner un album entier** ajoute les photos et vidéos auxquelles Android a donné accès.
3. Dans EasyPhotoDropForGrandpa sur le Samsung, choisis le PC ou le Mac, puis touche **Envoyer à l’ordinateur**.
4. Au premier envoi, clique d’abord sur **Appairer un téléphone** sur l’ordinateur. Tu peux aussi toucher **Appairer cet ordinateur** sur le téléphone avant de choisir des fichiers. Recopie le code à 4 chiffres sur le téléphone dans les 2 minutes, puis compare le second code affiché sur les deux appareils et accepte l’appairage sur l’ordinateur. Le code change à chaque clic ; après 5 codes faux, reclique sur **Appairer un téléphone**.
5. Accepte l’envoi sur l’ordinateur. Dans **Réglages**, tu peux activer l’acceptation automatique des futurs envois issus des téléphones appairés.

La barre de menus du Mac permet d’ouvrir EasyPhotoDropForGrandpa ou de quitter la réception. Fermer la fenêtre laisse la réception active. Dans les réglages, tu peux choisir un dossier, activer les notifications, ouvrir l’app à la connexion et retirer un téléphone de confiance.

## Dépannage

| Situation | Solution |
| --- | --- |
| Le Mac n’apparaît pas | Autorise EasyPhotoDropForGrandpa dans **Réglages Système → Confidentialité et sécurité → Réseau local**, si cette rubrique existe sur ton Mac. Saisis l’adresse **IPv4:port** affichée par EasyPhotoDropForGrandpa sur le Mac dans **Saisir une adresse IP** sur le téléphone. |
| Wi-Fi invité ou partage de connexion | Les deux appareils doivent pouvoir se joindre. Certains points d’accès séparent leurs clients ou filtrent Bonjour. Essaie l’IPv4 manuelle ou un autre réseau. |
| Android bloque l’installation | Vérifie la provenance du fichier. Ouvre l’APK depuis l’application à laquelle tu as donné l’autorisation d’installer. Une signature différente d’une copie déjà installée exige de garder la version actuelle ou de désinstaller cette copie avant d’installer la nouvelle. La désinstallation efface l’appairage et l’historique Android. |
| Le transfert se coupe | Rétablis le Wi-Fi, sélectionne à nouveau le Mac si son adresse a changé, puis touche **Reprendre**. Le Mac garde les parties déjà reçues. Depuis Android, certains accès partagés par Galerie expirent si le système ferme EasyPhotoDropForGrandpa. |
| Aucun album disponible | Vérifie l’autorisation Photos et vidéos. En accès partiel, seuls les éléments autorisés apparaissent. La Galerie Samsung peut partager une sélection directement avec EasyPhotoDropForGrandpa. |
| Le code ne correspond pas | Compare l’adresse du Mac et le code affiché sur sa propre fenêtre. Si l’identité du Mac a réellement été réinitialisée, oublie le Mac sur Android puis procède à un nouvel appairage. |
| La destination est indisponible | Reconnecte le disque, vérifie les permissions et l’espace libre ou choisis un autre dossier avant de lancer un nouvel envoi. |

## Compilation et versions

Les jobs GitHub Actions sont configurés pour compiler lors des changements sur `main`, des pull requests et sur déclenchement manuel. Un tag au format `v1.2.3` déclenche une compilation puis ajoute les trois fichiers à la section Releases. Les compilations emploient Gradle, JDK 21, le SDK Android 36, Go 1.25 et les outils Xcode d’un runner macOS. Flutter est remplacé par du code Android et macOS natif pour intégrer le partage, les autorisations et la barre de menus.

| Composant | Commande depuis la racine |
| --- | --- |
| Android | `gradle -p android lintRelease testReleaseUnitTest assembleRelease` |
| Moteur Go | `cd receiver && go test -race -v ./...` |
| macOS sur une machine Mac | `./scripts/build-macos.sh` |
| Windows sur un PC | `dotnet publish windows/PhotoDrop.csproj -c Release -r win-x64 --self-contained true -o dist/windows`, puis compile le récepteur et exécute Inno Setup comme dans le workflow |

Configure les secrets GitHub `ANDROID_KEYSTORE_B64`, `ANDROID_STORE_PASSWORD`, `ANDROID_KEY_ALIAS` et `ANDROID_KEY_PASSWORD` pour conserver une signature Android stable. `ANDROID_KEYSTORE_B64` contient le fichier de clé encodé en base64. Les quatre secrets sont nécessaires ensemble. Les builds d’essai utilisent une clé de développement locale au runner. Archive ta clé de distribution séparément du dépôt. Un nouveau DMG se met à jour en remplaçant EasyPhotoDropForGrandpa dans **Applications** après avoir quitté l’app. Sur Android, installe une version de code supérieure ou égale signée avec la même clé.

## Limites de cette version

- Le transfert est unidirectionnel, d’Android vers macOS ou Windows. La connexion manuelle utilise IPv4. L’appairage s’effectue par code.
- Une sélection peut contenir jusqu’à 2 000 fichiers. La pause garde les parties reçues. La reprise après fermeture dépend des droits d’accès Android aux fichiers d’origine.
- EasyPhotoDropForGrandpa envoie les octets rendus accessibles par Android et conserve leurs métadonnées intégrées. Android ou une application de partage peut masquer les données GPS ou fournir une copie modifiée. Les albums MediaStore utilisent l’accès aux originaux lorsque l’autorisation correspondante est accordée. Les dates de modification disponibles à la source sont réappliquées. Les attributs spécifiques au système de fichiers et les dates de création du système sont distincts des métadonnées intégrées.
- La fenêtre d’historique Mac affiche jusqu’à 200 entrées de fichiers récentes et 80 résumés récents, en plus des transferts encore ouverts.
- Les limites de compilation et de validation de la livraison figurent dans [le rapport de tests](docs/tests.md).

[Architecture et protocole](docs/architecture.md)
