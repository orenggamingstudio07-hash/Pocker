# Single-Backend Production Deployment Guide

Use `docker-compose.yml` when deploying **one unified Spring Boot backend** (`GAME_VARIANT=ALL`) that handles all 5 poker variants (`TEXAS_HOLDEM`, `OMAHA`, `PINEAPPLE`, `FIVE_CARD_DRAW`, `RAZZ`), cash games, bots, wallet settlement, and tournaments in a single JVM.

## Architecture

- **`mongo` + `mongo-bootstrap`**: MongoDB 7.0 single-node replica set (`poker-staging`) with keyfile + authenticated app user (`poker_app`).
- **`backend`**: Single Spring Boot 4 / Java 25 instance (`GAME_VARIANT=ALL`, `APP_TOURNAMENT_GAMEPLAY_ENABLED=true`, `APP_TOURNAMENT_AUTO_START_ENABLED=true`, `BOT_SCHEDULER_POOL_SIZE=64`, `2g` memory limit).
- **`frontend`**: Unified All-Games Hub (Nginx serving static Vite build and proxying `/api/` + `/ws` to `http://backend:8080`).
- **`admin-backend` + `admin-frontend`**: Admin API (`GAME_SERVICE_URL=http://backend:8080`) and Admin UI.
- **Optional `--profile variant-frontends`**: Starts dedicated `frontend-holdem`, `frontend-omaha`, `frontend-pineapple`, `frontend-five-card`, and `frontend-razz` Nginx containers all backed by the same `backend:8080`.

## 1. Prepare Secrets

```bash
mkdir -p .secrets
openssl rand -base64 24 > .secrets/mongo-root-password
openssl rand -base64 24 > .secrets/mongo-app-password
openssl rand -base64 756 > .secrets/mongo-keyfile
chmod 600 .secrets/mongo-root-password .secrets/mongo-app-password .secrets/mongo-keyfile
```

> Make sure the password in `.secrets/mongo-app-password` matches the password in `MONGODB_URI`.

## 2. Configure Environment

```bash
cp .env.example .env
# Edit .env with real secrets and exact domain origins (PLAYER_ORIGIN, ADMIN_ORIGIN)
```

## 3. Validate & Start Stack

```bash
# Validate compose config
docker compose config -q

# Build and start core single-backend stack
docker compose up -d --build

# Or include the 5 standalone variant frontends as well:
docker compose --profile variant-frontends up -d --build
```

## 4. Verify Health & Readiness

```bash
docker compose ps
curl -fsS http://127.0.0.1:8080/actuator/health/readiness
curl -fsSI http://127.0.0.1:15775
curl -fsSI http://127.0.0.1:15680
```

## 5. Graceful Shutdown

```bash
docker compose down
```

(`backend` has `stop_grace_period: 40s` so active tables and settlements flush cleanly before container exit.)
