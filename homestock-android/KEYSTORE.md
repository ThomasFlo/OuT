# Clé de signature de l'APK — À LIRE

## Situation actuelle

L'APK installé sur les deux Pixel est signé avec la clé **debug** d'Android Studio,
générée automatiquement sur le PC qui compile :

```
%USERPROFILE%\.android\debug.keystore
```

Android n'accepte une mise à jour **que si elle est signée avec exactement la même clé**.

## ⚠️ Sauvegarde-la MAINTENANT

Copie `debug.keystore` sur une clé USB **et** sur le NAS (ou un autre support).

Si ce fichier est perdu (PC réinstallé, nouveau PC, autre session Windows…),
un nouvel APK sera signé avec une autre clé :

- l'application refusera la mise à jour (APK « pas signé avec la même clé ») ;
- Android dira « Application non installée » ;
- la seule issue sera de **désinstaller**, ce qui **efface les objets créés ou
  modifiés hors-ligne qui n'ont pas encore été envoyés au NAS**.

Avant toute désinstallation forcée : ouvrir l'app sur le réseau de la maison et
vérifier qu'il ne reste rien « en attente de synchronisation ».

## Compiler depuis un autre PC (ou avec un keystore sauvegardé)

Le build accepte un keystore explicite via `HOMESTOCK_KEYSTORE`
(propriété Gradle ou variable d'environnement). Sans elle, rien ne change.

PowerShell, pour la session en cours :

```powershell
$env:HOMESTOCK_KEYSTORE = "D:\sauvegarde\debug.keystore"
.\gradlew assembleDebug
```

Ou une fois pour toutes dans `%USERPROFILE%\.gradle\gradle.properties` :

```properties
HOMESTOCK_KEYSTORE=D:/sauvegarde/debug.keystore
```

Valeurs par défaut (celles du keystore debug Android), modifiables de la même façon :

| Propriété                     | Défaut            |
|-------------------------------|-------------------|
| `HOMESTOCK_KEY_ALIAS`         | `androiddebugkey` |
| `HOMESTOCK_KEYSTORE_PASSWORD` | `android`         |
| `HOMESTOCK_KEY_PASSWORD`      | `android`         |

Si le chemin indiqué n'existe pas, Gradle affiche un avertissement et signe avec
la clé debug par défaut de ce PC — si ce n'est pas la même clé, l'APK sera **refusé**
par les téléphones.

## Vérifier l'empreinte de la clé

```powershell
keytool -list -v -keystore "$env:USERPROFILE\.android\debug.keystore" -storepass android
```

L'empreinte SHA-256 affichée doit être identique sur tout PC qui publie une mise à jour
(pour un APK déjà compilé : `apksigner verify --print-certs app-debug.apk`, outil fourni
dans `build-tools` du SDK Android).
