# Architecture de [EasyPhotoDropForGrandpa](https://github.com/btyolo11/EasyPhotoDropForGrandpa)

| Répertoire | Responsabilité |
| --- | --- |
| `android/` | Application Android Java et Gradle. Intent de partage, sélecteur de documents, MediaStore, Bonjour Android, coffre de clés et client HTTPS. |
| `macos/` | Application SwiftUI et AppKit. Fenêtre, notifications, Bonjour, dossier de destination, barre de menus et ouverture de session. |
| `windows/` | Interface WPF, zone de notification, ouverture de session, découverte DNS-SD de Windows et installateur autonome. |
| `receiver/` | Réception HTTPS et API privée de contrôle. Stockage, validation, intégrité, reprise, appels concurrents et tests. |
| `scripts/` | Assemblage du bundle Mac universel et de l’image disque sur macOS. |

L’application de bureau lance le même récepteur embarqué sur Windows et macOS. Il publie son port dynamique via `_photodrop._tcp.local` et annonce les 24 premiers caractères hexadécimaux du SHA-256 du certificat dans son enregistrement TXT `id`. Android annonce sa présence via `_photodrop-tx._tcp.local`. Le socket Android de présence ne reçoit aucun fichier. Les annonces Bonjour et les noms sont indicatifs. L’identité cryptographique utilisée par les transferts vient du certificat TLS. Le réseau utilise IPv4 pour sa compatibilité avec les points d’accès et le repli manuel.

## Appairage

- Le Mac ouvre une fenêtre d’appairage de deux minutes. Le premier code représente 80 bits de l’empreinte du certificat du Mac. Android valide ces bits lors de la négociation TLS avant d’envoyer sa demande.
- Le serveur remet un jeton aléatoire de 256 bits et affiche un code de confirmation distinct de six caractères. L’utilisateur compare ce second code sur les deux appareils puis valide sur le Mac. Le jeton devient un justificatif autorisé seulement après validation.
- Android garde l’empreinte intégrale, chiffre le justificatif avec AES-GCM et conserve la clé AES dans Android Keystore. Le récepteur conserve uniquement le SHA-256 du justificatif de chaque téléphone. Le certificat P-256 et sa clé locale sont dans un répertoire privé du compte macOS, avec un fichier en mode `0600`.
- Chaque requête d’envoi utilise TLS 1.3 et valide le certificat épinglé par l’appairage. Le contrôle Swift → Go utilise une API HTTP réduite, attachée à `127.0.0.1`, avec un jeton aléatoire propre au processus courant. Aucun port de contrôle n’est annoncé sur le réseau.

## Protocole HTTP

| Requête distante | Rôle |
| --- | --- |
| `POST /v1/pair` | Présenter le nom du téléphone et le code à 4 chiffres (`pin`) pendant la fenêtre d’appairage. Recevoir un ticket et le deuxième code. Cinq codes faux ferment la fenêtre. Le téléphone épingle le certificat vu à ce premier contact : un appareil capable d’intercepter le Wi-Fi pendant l’appairage pourrait se faire passer pour l’ordinateur. |
| `GET /v1/pair` | Consulter la décision avec le ticket en en-tête Bearer. |
| `POST /v1/batch` | Envoyer un identifiant UUID stabilisé et le manifeste des fichiers avec nom, taille, SHA-256 et date de modification. |
| `GET /v1/batch/{id}` | Consulter la décision du Mac. |
| `GET /v1/batch/{id}/file/{index}` | Lire la position confirmée et le statut du fichier. |
| `PUT /v1/batch/{id}/file/{index}` | Écrire un bloc jusqu’à 8 Mio à la position `X-Offset`. |
| `POST /v1/batch/{id}/file/{index}` | Vérifier le fichier et le rendre visible dans le dossier. |
| `DELETE /v1/batch/{id}` | Annuler l’envoi et retirer les parties incomplètes. |

Le téléphone calcule la taille et le SHA-256 en lisant par blocs, puis rouvre la source en streaming pour l’envoyer. Deux fichiers peuvent partir en parallèle. Le récepteur limite les écritures concurrentes à quatre et refuse les écritures concurrentes vers la même partie. Une coupure laisse la partie disponible pour une reprise à la position mesurée. Un échec SHA-256 efface la mauvaise partie. Les fichiers sources doivent rester accessibles et stables le temps de l’envoi.

Les données sont stockées dans `~/Library/Application Support/PhotoDrop` côté Mac et dans les données privées de l’application côté Android. Sur Windows, le récepteur stocke son état dans `%LOCALAPPDATA%\PhotoDrop\Receiver`. Sur les deux systèmes, la publication des fichiers complets utilise une opération exclusive. Elle ne remplace jamais un fichier présent, même si un autre processus le crée pendant le transfert. Une collision de nom reçoit un suffixe. Un contenu dont la taille et le SHA-256 correspondent à un fichier du même dossier connu d’EasyPhotoDropForGrandpa est signalé comme doublon. Le contenu d’un fichier qui porte le même nom est aussi vérifié. Les fichiers partiels sont séparés du dossier de réception et l’état est enregistré par remplacement atomique.

L’application ne fait pas d’analytique. Elle ne lance aucune requête Internet pour parvenir à un autre appareil. Les éventuels services de documents Android choisis dans le sélecteur relèvent du fournisseur sélectionné par l’utilisateur.

## Reprendre le développement

Utilise Android Studio ou Gradle en ligne de commande. Pour macOS, ouvre les sources Swift dans Xcode ou utilise le script de compilation. Pour Windows, utilise le SDK .NET 10 et Inno Setup ou le workflow GitHub Actions. Pour diagnostiquer la réception, consulte le rapport Go puis relance avec l’adresse manuelle afin d’isoler Bonjour. Avant de modifier le protocole, conserve la compatibilité des champs persistés ou ajoute une migration. Change le type Bonjour ou versionne le protocole lors d’une rupture volontaire.
