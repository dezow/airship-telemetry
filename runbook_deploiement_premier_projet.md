# Runbook de déploiement — Premier projet

Objectif : préparer une stack simple, moderne et reproductible permettant de passer de :

```text
Agent → Pull Request → CI → Preview → Merge → Production
```

avec :

- **Registrar** : Vercel (ou autre)
- **DNS / Edge / Proxy / TLS** : Cloudflare
- **Compute** : un VPS Linux
- **Runtime** : Docker
- **PaaS / gestion des déploiements** : Coolify
- **Reverse proxy sur le VPS** : Traefik
- **Source** : GitHub
- **CI** : GitHub Actions
- **Registry Docker** : GHCR

---

## 1. Architecture cible

### Chemin des requêtes utilisateur

```text
Utilisateur
    │
    │ https://monprojet.com
    ▼
Cloudflare
    ├── DNS autoritatif
    ├── proxy HTTP
    ├── TLS côté utilisateur
    ├── WAF / sécurité edge
    └── cache éventuel
    │
    │ HTTPS / TLS origin
    ▼
VPS
    │
    ▼
Traefik :80 / :443
    │
    ▼
Container Docker de l'application
    │
    └── port interne, par ex. :3000
```

### Chemin des déploiements

```text
Agent
  │
  │ git push
  ▼
Branche GitHub
  │
  ▼
Pull Request
  │
  ▼
GitHub Actions
  ├── format check
  ├── lint
  ├── typecheck
  ├── tests
  ├── build applicatif
  └── docker build
            │
            ▼
           GHCR
      image versionnée
            │
            ▼
         Coolify
            │
            ▼
          Docker
            │
            ▼
      nouveau container
            │
            ▼
       Traefik route
```

**Séparation importante :**

```text
Cloudflare + Traefik
= chemin des requêtes

GitHub + GitHub Actions + GHCR + Coolify + Docker
= chemin des déploiements
```

---

## 2. Domaine / registrar

Acheter le domaine, par exemple :

```text
monprojet.com
```

Le registrar peut être **Vercel**.

Le rôle du registrar est principalement :

```text
« Ce domaine existe et voici les nameservers qui en ont l'autorité DNS. »
```

Dans cette architecture :

```text
Registrar = Vercel
DNS autoritatif = Cloudflare
```

Le domaine peut être acheté chez Vercel sans être hébergé chez Vercel.

---

## 3. Cloudflare

Cloudflare assurera :

```text
DNS autoritatif
Proxy HTTP
TLS côté utilisateur
WAF / sécurité edge
Cache/CDN éventuel
```

### Mise en place

1. Ajouter le domaine dans Cloudflare.
2. Cloudflare fournit deux nameservers, par exemple :

```text
alice.ns.cloudflare.com
bob.ns.cloudflare.com
```

3. Remplacer les nameservers par défaut du registrar par ceux de Cloudflare.

À partir de là :

```text
Registrar = Vercel
DNS autoritatif = Cloudflare
```

---

## 4. VPS

Pour commencer, **un seul VPS suffit**.

Configuration raisonnable :

```text
Ubuntu LTS
4 vCPU
8 Go RAM
≈ 80 Go disque
```

Le VPS hébergera :

```text
Docker
Coolify
Traefik
Application(s)
Éventuellement PostgreSQL
```

Pas besoin d'un serveur `forge` séparé pour le premier déploiement.

### Ports publics

Le serveur doit finalement accepter :

```text
80/tcp   HTTP
443/tcp  HTTPS
```

SSH et l'administration pourront ensuite être sécurisés avec Tailscale.

---

## 5. Docker

Docker fournit l'environnement d'exécution de l'application.

```text
Dockerfile
    ↓
docker build
    ↓
IMAGE
    ↓
docker run
    ↓
CONTAINER
```

Exemple :

```text
ghcr.io/<user>/monprojet:a82c719
    ↓
container monprojet
    ↓
port interne :3000
```

### Ne pas confondre

```text
Image = artefact statique / modèle
Container = instance exécutée de cette image
```

---

## 6. GitHub

Le dépôt GitHub est la source de vérité du code.

Organisation recommandée :

```text
main
  = version considérée comme déployable

feature/*
  = branches de travail de l'agent
```

Workflow :

```text
agent
→ branche
→ Pull Request
→ CI
→ preview
→ merge
→ production
```

`main` doit idéalement être protégée et les checks CI requis avant merge.

---

## 7. GitHub Actions / CI

Sur chaque Pull Request, exécuter au minimum :

```text
1. Installation des dépendances
2. Formatter check
3. Lint
4. Typecheck
5. Tests unitaires
6. Tests d'intégration si pertinent
7. Build applicatif
8. Docker build
```

### Rôle des checks

**Formatter check**
- vérifie que le code suit la forme canonique attendue.

**Lint**
- détecte erreurs probables, imports inutiles, patterns douteux, conventions violées.

**Typecheck**
- analyse statique de cohérence des types.

**Tests unitaires**
- vérifient des unités isolées.

**Tests d'intégration**
- vérifient plusieurs composants ensemble.

**Build applicatif**
- produit les artefacts nécessaires au runtime.

**Docker build**
- fabrique l'image Docker candidate au déploiement.

---

## 8. GHCR

Utiliser **GitHub Container Registry** pour stocker les images Docker.

Exemple :

```text
ghcr.io/<user>/monprojet:a82c719
```

Correspondance souhaitée :

```text
commit Git
a82c719
    ↓
image Docker
ghcr.io/<user>/monprojet:a82c719
```

L'idée est que la production exécute **l'artefact exact qui a passé la CI**.

---

## 9. Coolify

Coolify gère le **cycle de vie du workload**.

Il reçoit essentiellement une intention du type :

```text
Je veux exécuter :
ghcr.io/<user>/monprojet:a82c719

avec :
DATABASE_URL=...
OPENAI_API_KEY=...

et l'exposer sur :
https://monprojet.com

port interne :
3000
```

Coolify :

```text
pull l'image
→ crée le container
→ injecte les variables d'environnement
→ connecte les réseaux Docker
→ configure les métadonnées de routage
→ gère le certificat origin
→ démarre le container
→ supervise son état
```

---

## 10. Traefik

Traefik est le reverse proxy du VPS.

Il écoute sur :

```text
:80
:443
```

Il reçoit une requête pour :

```text
Host: monprojet.com
```

et route vers :

```text
monprojet.com
    ↓
container monprojet:3000
```

Avec plusieurs applications :

```text
app1.example.com → container A:3000
app2.example.com → container B:3000
api.example.com  → container C:8000
```

Traefik est dans le **chemin des requêtes**.

Coolify est dans le **chemin des déploiements**.

---

## 11. Variables d'environnement

Ne jamais commiter :

```text
.env
OPENAI_API_KEY
DATABASE_PASSWORD
secrets de production
```

Dans Git :

```text
.env.example
```

avec uniquement les noms :

```text
DATABASE_URL=
OPENAI_API_KEY=
APP_ENV=
```

En production, les vraies valeurs vivent dans **Coolify**.

Modèle :

```text
Image Docker
= code + dépendances

Coolify
= configuration runtime + secrets
```

Une variable runtime modifiée ne doit normalement **pas** nécessiter de rebuild Docker ; elle nécessite généralement un redémarrage/recréation du container.

---

## 12. Préparer le projet

Structure minimale recommandée :

```text
monprojet/
├── src/
├── tests/
├── Dockerfile
├── .dockerignore
├── .env.example
├── README.md
├── AGENTS.md
└── .github/
    └── workflows/
        └── ci.yml
```

Ajouter si possible :

```text
GET /health
```

qui renvoie :

```text
200 OK
```

si l'application est opérationnelle.

---

## 13. DNS Cloudflare

Une fois le VPS créé, récupérer son IP publique, par exemple :

```text
1.2.3.4
```

Créer dans Cloudflare :

```text
Type   Name   Value     Proxy
A      @      1.2.3.4   Proxied
```

Pour `www` :

```text
CNAME  www  monprojet.com  Proxied
```

Le navigateur recevra alors une IP Cloudflare et le trafic HTTP/HTTPS passera par le proxy Cloudflare.

---

## 14. TLS

Architecture :

```text
Browser
   ║ TLS #1
Cloudflare
   ║ TLS #2
Traefik
```

Cloudflare gère le certificat edge.

Coolify/Traefik gère le certificat origin.

Configurer Cloudflare en :

```text
SSL/TLS
→ Full (strict)
```

---

## 15. Déploiement initial dans Coolify

Créer dans Coolify :

```text
Project
    monprojet

Application
    production
```

Configurer :

```text
Image :
ghcr.io/<user>/monprojet:<tag>

Domain :
https://monprojet.com

Port interne :
3000

Environment :
DATABASE_URL=...
OPENAI_API_KEY=...
```

Coolify se charge ensuite de créer le runtime Docker et d'exposer l'application via Traefik.

---

## 16. Pull Requests et previews

Workflow recommandé :

```text
Agent reçoit une tâche
    ↓
crée feature/...
    ↓
modifie le code
    ↓
tests locaux
    ↓
git push
    ↓
ouvre une Pull Request
    ↓
GitHub Actions valide
    ↓
preview automatique
```

Exemple :

```text
PR #42
    ↓
42.preview.monprojet.com
```

La preview permet de vérifier le rendu avant merge.

---

## 17. Le merge comme bouton de production

Workflow cible :

```text
agent
 ↓
PR
 ↓
CI ✅
 ↓
preview ✅
 ↓
merge
 ↓
production automatique
```

Le merge constitue l'acte humain de validation.

Éviter :

```text
agent → production directement
```

---

## 18. CD après merge

Une fois `main` modifiée :

```text
GitHub Actions
    ↓
docker build
    ↓
image
ghcr.io/<user>/monprojet:<commit>
    ↓
push GHCR
    ↓
déclenchement Coolify
```

Puis :

```text
Coolify
    ↓
docker pull
    ↓
nouveau container
    ↓
ENV / réseaux / labels
    ↓
health check
    ↓
Traefik route vers la nouvelle version
```

---

## 19. Ordre concret de réalisation

Suivre cet ordre :

1. Mettre le projet sur GitHub proprement.
2. Ajouter `Dockerfile`, `.dockerignore`, `.env.example`.
3. Vérifier que l'image Docker fonctionne localement.
4. Acheter le domaine.
5. Créer le VPS.
6. Installer Coolify.
7. Ajouter le domaine chez Cloudflare.
8. Déléguer les nameservers du registrar vers Cloudflare.
9. Créer le record `A` proxifié vers le VPS.
10. Ajouter l'application dans Coolify.
11. Configurer domaine, port et variables d'environnement.
12. Vérifier HTTPS et `Full (strict)`.
13. Réussir **un premier déploiement manuel via Coolify**.
14. Ajouter GitHub Actions CI.
15. Ajouter GHCR.
16. Relier GitHub Actions → Coolify.
17. Protéger `main`.
18. Imposer PR + CI avant merge.
19. Ajouter les previews de PR.
20. Passer au workflow quotidien : `agent → PR → merge → prod`.

---

## 20. Ne pas ajouter pour l'instant

Ne pas introduire tant qu'il n'y a pas de besoin concret :

```text
Kubernetes
Terraform
Ansible
Prometheus
Grafana
Loki
Redis
staging permanent
deuxième VPS
secrets manager externe
```

---

## 21. À ajouter rapidement après le premier déploiement

### Tailscale
Pour l'administration privée du VPS.

### Sentry
Pour les erreurs applicatives en production.

### Sauvegardes externes
Dès qu'il existe de la donnée persistante importante.

---

## 22. Invariant d'architecture

Le modèle final doit rester :

```text
Agent
    écrit le code

Git
    versionne

Pull Request
    crée la frontière de validation

GitHub Actions
    valide le changement et construit l'artefact

GHCR
    stocke l'image Docker

Coolify
    déploie et gère la version active

Docker
    exécute l'application

Traefik
    route le trafic vers le bon container

Cloudflare
    fournit DNS, proxy edge, TLS et protections
```

---

## 23. Première priorité pour l'agent

Avant d'automatiser complètement la CI/CD, réussir une chaîne manuelle complète :

```text
Domaine
→ Cloudflare
→ TLS
→ VPS
→ Traefik
→ container
→ application accessible publiquement
```

Ensuite seulement automatiser :

```text
GitHub
→ GitHub Actions
→ GHCR
→ Coolify
→ Docker
→ production
```

Cette séparation simplifie fortement le debugging.
