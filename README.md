# Airship Telemetry

Dashboard web temps réel pour la télémétrie mécanique d’un dirigeable Minecraft Create/Simulated.

Le projet contient :

- un serveur HTTP Java sans dépendance externe ;
- le dashboard HTML/Canvas ;
- le producteur de télémétrie KubeJS exécuté dans le client Minecraft ;
- le pont client NeoForge qui capture les diagrammes de forces Simulated ;
- un relais PowerShell qui transmet un fichier de télémétrie local vers l’API ;
- le runbook d’architecture GitHub → GHCR → Coolify → Docker → Traefik → Cloudflare.

## Architecture

```text
Minecraft client
  → bridge-candidate/aero_telemetry_client.js
  → client-force-bridge (diagrammes de forces Simulated)
  → fichier JSON local
  → scripts/relay-telemetry.ps1
  → POST HTTPS /ingest (jeton requis en production)
  → serveur public
  → GET /api/latest
  → dashboard public
```

Le dashboard est public. L’écriture dans `/ingest` est protégée par `TELEMETRY_INGEST_TOKEN`.

## Acquisition Minecraft

La chaîne d’acquisition est constituée de deux éléments complémentaires :

- `bridge-candidate/aero_telemetry_client.js` lit la pose, les vitesses, les accélérations et la position relative du gantry, puis écrit `aero_telemetry_latest.json` ;
- `client-force-bridge/src/` contient le pont client NeoForge et ses mixins qui maintiennent et exposent les deux bilans de forces Simulated (ballon et nacelle) au script KubeJS.

Les builds, JARs de dépendances, sauvegardes d’installation et chemins Prism locaux ne sont volontairement pas versionnés.

## Développement local

Prérequis : JDK 21.

```powershell
javac --add-modules jdk.httpserver -encoding UTF-8 -d build src/TelemetryServer.java
java --add-modules jdk.httpserver -cp build TelemetryServer 8765
```

Puis ouvrir <http://127.0.0.1:8765/>.

Exemple de relais local :

```powershell
./scripts/relay-telemetry.ps1 `
  -Source 'C:\chemin\vers\aero_telemetry_latest.json' `
  -Endpoint 'http://127.0.0.1:8765/ingest'
```

## Production

Variables d’environnement :

| Variable | Rôle |
| --- | --- |
| `APP_ENV` | Mettre `production` en production |
| `PORT` | Port HTTP interne, `3000` recommandé |
| `BIND_ADDRESS` | `0.0.0.0` dans le container |
| `TELEMETRY_INGEST_TOKEN` | Secret long et aléatoire, obligatoire en production |

Ne jamais commiter le jeton réel. Il doit vivre dans Coolify et sur la machine qui exécute le relais.

Construction et exécution du conteneur :

```bash
docker build -t airship-telemetry:local .
docker run --rm -p 3000:3000 \
  -e TELEMETRY_INGEST_TOKEN='remplacer-par-un-secret-long' \
  airship-telemetry:local
```

Le processus Java s’exécute avec un utilisateur non privilégié. Le port `3000` est interne au conteneur ; Traefik est chargé de publier HTTPS.

Chaque push sur `main` construit et teste le conteneur dans GitHub Actions, puis publie :

- `ghcr.io/dezow/airship-telemetry:latest` ;
- `ghcr.io/dezow/airship-telemetry:sha-<commit>` pour les déploiements et retours arrière reproductibles.

Relais vers le site public :

```powershell
$env:TELEMETRY_INGEST_TOKEN = '<secret>'
./scripts/relay-telemetry.ps1 `
  -Source 'C:\chemin\vers\aero_telemetry_latest.json' `
  -Endpoint 'https://gitsme.com/ingest' `
  -MinimumIntervalMs 250
```

Le relais refuse d’envoyer un jeton vers un endpoint distant non chiffré.

## API

- `GET /health` — état du serveur ;
- `GET /api/latest` — dernier échantillon ;
- `GET /api/history` — historique en mémoire ;
- `POST /ingest` — ingestion JSON authentifiée en production.

## Journaux locaux

Chaque démarrage crée `data/telemetry-AAAAMMJJ-HHMMSS.jsonl.gz`. Il s'agit du
même flux JSONL complet, compressé sans perte en continu : une ligne décompressée
correspond toujours à un échantillon. Cette représentation évite de dupliquer en
clair, plusieurs fois par seconde, les grilles de terrain et bilans de forces très
répétitifs.

PowerShell peut relire un journal avec `System.IO.Compression.GZipStream`; les
outils usuels `gzip -dc` et 7-Zip savent également l'extraire.

## Confidentialité et charge

La télémétrie brute peut contenir les coordonnées mondiales Minecraft et les identifiants des sous-structures. Un dashboard public rend ces données consultables via l’API. Avant une diffusion large, prévoir une vue publique expurgée si ces informations doivent rester privées.

Le JSON des forces est volumineux. La fréquence du relais est limitée par défaut à 4 Hz ; une séparation future entre cinématique rapide et forces lentes réduira fortement le trafic.

## Déploiement

Voir [runbook_deploiement_premier_projet.md](runbook_deploiement_premier_projet.md).
