# Rapport de validation

## Exécuté dans Codex Cloud (Linux)

| Vérification | Résultat |
| --- | --- |
| Tests Go avec détecteur de courses | Réussis. |
| Appairage HTTPS | Certificat épinglé accepté, refus de certificat inconnu, fenêtre d’appairage obligatoire, demande refusée et autorisation révoquée. |
| Autorisations de réception | Blocage avant accord, contrôle local authentifié, rejet des noms dangereux. |
| Reprise | Coupure au milieu d’un bloc, redémarrage du moteur, reprise à la position confirmée, conservation de la date de modification. |
| Intégrité et doublons | SHA-256 incorrect détecté, partie supprimée, doublon signalé, fichier existant préservé. |
| Streaming et concurrence | Deux envois parallèles, échantillons de 40 Mio et 8 Mio. |
| Album | 250 fichiers reçus dans la même opération. |
| Client Java et moteur Go | Deux tests unitaires Java réussis. Test d’intégration réussi avec les deux implémentations sur une vraie connexion TLS en boucle locale. |
| Identité Mac | Empreinte conservée après redémarrage et clé privée en mode `0600`. |
| APK Android | Compilation avec le SDK Android 36 et signature de développement vérifiée par `apksigner`. |

## À exécuter sur un environnement adapté

- Les tests instrumentés Android vérifient l’écran d’accueil, le contrat de partage et l’enregistrement puis la découverte Bonjour. Le test Bonjour exige un Android ou un émulateur configuré pour le réseau local.
- Sur macOS, le workflow doit compiler le Swift et le récepteur pour Intel et Apple Silicon, contrôler les deux exécutables avec `lipo`, contrôler la signature du bundle et vérifier l’image disque avec `hdiutil`.
- Vérification sur appareils physiques attendue. Tester le Galaxy A35 ou S24 Ultra avec un Mac, partager un album de la Galerie Samsung, vérifier les métadonnées GPS d’une photo autorisée, interrompre un gros transfert et observer la reprise. Tester séparément un partage de connexion, la fermeture de fenêtre macOS, les permissions et l’ouverture automatique de session.

Aucun essai sur un Samsung ou Mac physique n’a été réalisé pendant cette livraison. Le DMG exige un exécuteur macOS avec Xcode.
