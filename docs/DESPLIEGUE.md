# Despliegue

Un solo `docker-compose.yml` (este repositorio) levanta los cinco servicios. Los repositorios siguen independientes: el compose construye desde las carpetas hermanas.

```
Easy finance/
├── easy-finance-backend/    ← aquí se ejecuta `docker compose …`
├── easy-finance-frontend/
└── easy-finance-mcp/
```

| Servicio | Contenedor | Puerto (anfitrión) | Notas |
|---|---|---|---|
| `postgres` | `easy-finance-postgres` | 4350 | PostgreSQL 17; datos en volumen externo |
| `app` | `easy-finance-backend` | 8300 | Spring Boot; migraciones Flyway al arrancar |
| `frontend` | `easy-finance-frontend` | 4300 | Nginx; reenvía `/api` al backend |
| `mcp` | `easy-finance-mcp` | 127.0.0.1:8310 (MCP), 127.0.0.1:8311 (confirmación y `/auto`) | Solo loopback; sin acceso remoto |
| `auto-worker` | `easy-finance-mcp-auto` | — | Lee Gmail (solo lectura); sin ruta al backend ni a PostgreSQL |

Todos con `restart: unless-stopped`, imágenes versionadas (`pull_policy: never`) y dependencias de arranque: `postgres` → `app` → `frontend`/`mcp` → `auto-worker` (espera al MCP `healthy`).

## Requisitos
Docker Desktop con Compose v2 (arranque con el inicio de sesión activado y equipo sin suspensión si la automatización debe seguir corriendo). Los tres repositorios en la misma carpeta, en `main`.

## Configuración
1. **Entorno** (una vez; `.env` no se versiona): `cp .env.local .env` (LOCAL: `http://localhost:4300`, el navegador llama a `/api` en el mismo origen) o `cp .env.production .env`. Ambos son públicos y sin secretos; contienen las etiquetas de imagen (`BACKEND_IMAGE_TAG`, `FRONTEND_IMAGE_TAG`, `MCP_IMAGE_TAG` = commit corto de `origin/main` de cada repositorio).
2. **MCP — valores por defecto seguros** (sin variables): `EF_MCP_MAX_TIER=read`, `EF_MCP_TOOLSETS=core`, `EF_MCP_AUTO=off`, sin escritura ni acceso remoto. Una instancia concreta los ajusta en su `.env` (p. ej. `EF_MCP_MAX_TIER=analysis`, `EF_MCP_TOOLSETS=…`, `EF_MCP_AUTO=shadow|live`). Detalle y autorizaciones: `../easy-finance-mcp/docs/`.
2b. **Pendientes desde Easy Finance** (opcional): definir `EF_MCP_REVIEW_TOKEN` en el `.env` (valor aleatorio largo, no versionado; lo comparten `app` y `mcp`; vacío = función deshabilitada). Cambiarlo exige recrear `app` y `mcp`.
3. **Carpeta privada del MCP** `~/.easy-finance-mcp/` (variable `MCP_HOME`, **fuera de Git**): `auto-share/` (`mcp-token-auto`, `gmail-oauth.json`, permisos 0600; solo el worker la monta, en lectura), `reports/` (resumen diario) y `backups/`.
4. **Secretos del backend**: `JWT_SECRET` y `POSTGRES_PASSWORD` tienen valores por defecto de desarrollo; en cualquier entorno expuesto se fijan en el `.env` local, nunca en Git.

## Primera instalación
```bash
docker volume create easy-finance-backend_easy-finance-postgres-data   # volúmenes externos con nombre fijo:
docker volume create easy-finance-mcp_efmcp-state                      # nunca se crean vacíos por accidente
docker volume create easy-finance-mcp_efmcp-auto-state
docker compose up -d --build                      # construye backend, frontend y MCP (primera vez: varios minutos)
docker compose exec -it mcp efmcp login           # cuenta de Easy Finance (no se guarda la contraseña)
docker compose exec -it mcp efmcp set-pin         # PIN humano (≥ 8)
```
El worker queda esperando hasta que existan `auto-share/mcp-token-auto` y `gmail-oauth.json`; la automatización se configura con `../easy-finance-mcp/docs/AUTOMATIZACION.md`.

## Operación diaria
```bash
docker compose up -d                  # levantar todo (sin argumentos, sin reconstruir)
docker compose stop                   # detener (conserva contenedores y datos)
docker compose down                   # apagar (elimina contenedores; los volúmenes externos quedan intactos)
docker compose restart mcp            # reiniciar un servicio
docker compose logs -f --tail 50 app  # registros
docker compose ps                     # estado y salud
```
**Nunca** `docker compose down -v` ni borrar los volúmenes del proyecto.

## Actualizar una versión
1. Respaldo (siguiente sección) y `git pull` de `main` en el repositorio afectado.
2. Etiquetar la imagen actual como rollback: `docker tag <imagen>:<etiqueta> <imagen>:rollback-<fecha>`.
3. Fijar la etiqueta nueva (commit corto de `origin/main`) en `.env`, `.env.local` y `.env.production`, y reconstruir solo ese servicio: `docker compose build app` (o `frontend`, `mcp`).
4. `docker compose up -d --no-deps app` (`frontend`, o `mcp auto-worker` para el MCP; ambos comparten imagen). PostgreSQL no se recrea.
5. Un rollback es temporal: se vuelve a desplegar `origin/main`. Antes de volver a una versión anterior del MCP: `efmcp auto-disable`, `EF_MCP_AUTO=off` y `efmcp batches-abort`.

## Respaldos y recuperación
- **Base de datos** (antes de cada despliegue): `docker exec easy-finance-postgres pg_dump -U easy_finance -d easy_finance -Fc > respaldo.dump` y verificar con `pg_restore --list respaldo.dump`.
- **Estado del MCP** (autorización, libro, reglas, PIN, sesión): copia consistente del volumen `easy-finance-mcp_efmcp-state` (`proposals.db` con la API de copia de SQLite, más `secret.key`, `audit.jsonl`) y de `~/.easy-finance-mcp/auto-share`. Sin `secret.key` la autorización firmada deja de ser válida.
- **Restaurar la base**: detener `app` y `frontend`; `docker exec -i easy-finance-postgres pg_restore -U easy_finance -d easy_finance --clean --if-exists < respaldo.dump`; `docker compose up -d`.
- Los respaldos de base de datos (`*.dump` con su `SHA256SUMS`) viven fuera de Git, en la carpeta `RESPALDOS/` de la raíz del proyecto.

## Tras reiniciar el equipo
Con Docker Desktop iniciado, `docker compose up -d` (o el reinicio automático) restablece todo. El MCP concilia al arrancar cualquier envío interrumpido (nunca reintenta uno de resultado desconocido: se detiene hasta `efmcp auto-resume` con PIN) y el worker retoma su cursor; el libro evita duplicados. La autorización de la automatización caduca a los 30 días (`efmcp auto-enable --days 30`, con PIN) y la sesión del backend se vigila en `efmcp auto-status` (campo `session`); si caduca, `efmcp login`.
