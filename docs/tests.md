# Rapport de validation de PhotoDrop v0.1.0

| Vérification | Résultat |
| --- | --- |
| Moteur Go sur Linux et macOS | Sept tests réussis, avec le détecteur de courses. |
| Appairage et authentification HTTPS | Certificat épinglé accepté, refus de certificat inconnu, fenêtre d’appairage obligatoire, demande refusée et autorisation révoquée. |
| Autorisations de réception | Blocage avant accord, contrôle local authentifié, rejet des noms dangereux. |
| Reprise | Coupure au milieu d’un bloc, redémarrage du moteur, reprise à la position confirmée, conservation de la date de modification. |
| Intégrité et doublons | SHA-256 incorrect détecté, partie supprimée, doublon signalé, fichier existant préservé. |
| Streaming et concurrence | Deux envois parallèles, échantillons de 40 Mio et 8 Mio. |
| Album | 250 fichiers reçus dans la même opération. |
| Client Android Java | Deux tests unitaires et un test d’intégration réussis. Le client et le récepteur ont échangé le fichier sur une connexion TLS en boucle locale. |
| Émulateur Android 15 | Trois tests réussis. Écran d’accueil et bouton d’envoi, intégration au menu Partager, enregistrement et découverte Bonjour. |
| Identité Mac | Empreinte conservée après redémarrage du moteur et clé privée en mode `0600`. |
| APK Android | Analyse statique Gradle, compilation et signature de développement vérifiée par `apksigner`. |
| DMG macOS | Binaire d’application et récepteur en arm64 et x86_64, signature ad hoc vérifiée, image disque contrôlée par `hdiutil`. |
| Publication | Les deux fichiers figurent dans la version v0.1.0. Leur taille et leur SHA-256 correspondent aux données publiées par GitHub. |

[Compilation et publication](https://github.com/btyolo11/EasyPhotoDropForGrandpa/actions/runs/47431553297) · [Tests Android sur émulateur](https://github.com/btyolo11/EasyPhotoDropForGrandpa/actions/runs/47431457378)

## Vérifications sur appareils physiques

Il reste à tester le Galaxy A35 ou le S24 Ultra avec un Mac sur un réseau réel. Le parcours à vérifier comprend le partage depuis Galerie Samsung, les autorisations de fichiers et de notifications, la conservation des données GPS lorsque les originaux sont accessibles, la reprise après coupure Wi-Fi et le partage de connexion. Sur Mac, vérifier aussi la réception lorsque la fenêtre est fermée et l’ouverture automatique de session. La compilation universelle confirme que les deux architectures sont incluses. Le lancement sur un Mac Intel physique reste à vérifier.

## Récepteur Windows v0.2.0

| Vérification | Résultat |
| --- | --- |
| Moteur Windows x64 | Tests réussis sur une machine virtuelle Windows. Appairage, authentification, intégrité, reprise, traitement parallèle, doublons, refus des noms réservés Windows et lot de 250 fichiers. |
| Installateur Windows | Installation silencieuse réussie, démarrage de l’exécutable installé, fenêtre WPF chargée et désinstallation réussie. |
| Découverte Windows | Publication DNS-SD confirmée par Windows pendant le test de l’application installée. |
| Android et macOS | Compilation réussie et tests de régression réussis dans les workflows GitHub Actions. |

Le parcours complet entre un Samsung physique et un PC Windows sur le même Wi-Fi reste à vérifier. L’application Windows affiche aussi son adresse IPv4 et son port pour une connexion manuelle.

[Tests et compilation de la version Windows](https://github.com/btyolo11/EasyPhotoDropForGrandpa/actions/runs/47433877090) · [Tests Android avec les libellés multiplateformes](https://github.com/btyolo11/EasyPhotoDropForGrandpa/actions/runs/47433440434)
