# Modos de ejecución: LOCAL y PRODUCCIÓN

Mismos contenedores (`easy-finance-postgres`, `easy-finance-backend`, `easy-finance-frontend`), misma base de datos y mismo volumen
(`easy-finance-postgres-data`). Solo cambian la imagen del frontend y la variable CORS, definidas en dos archivos sin secretos:

| | PRODUCCIÓN (por defecto) | LOCAL |
|---|---|---|
| Archivo | `.env.production` (equivale a no pasar `--env-file`) | `.env.local` |
| Frontend | `http://localhost:4300` y dominio público; llama a `https://api-easyfinance.justeasyproject.com` | `http://localhost:4300`; llama a `/api` en el mismo origen y Nginx lo reenvía al backend (sin DNS público, Cloudflare ni VPN) |
| Imagen frontend | `easy-finance-backend-frontend` (build `production`) | `easy-finance-frontend-local` (build `local`) |
| CORS | `…4200` + `https://easyfinance.justeasyproject.com` | `…4300` y `…4200` |

Ejecutar siempre desde `easy-finance-backend/`. Con versiones fijadas ya no hay modo implícito: pasar SIEMPRE `--env-file` (sin él, `docker compose` falla por faltar las etiquetas de imagen).

## Comandos

| Acción | Comando | ¿Reconstruye imágenes? |
|---|---|---|
| Levantar PRODUCCIÓN | `docker compose --env-file .env.production up -d --no-build` | No (solo con `build` tras cambios de código) |
| Levantar LOCAL, primera vez | `docker compose --env-file .env.local up -d --build` | **Sí**: construye `easy-finance-frontend-local` (1–2 min) |
| Levantar LOCAL, siguientes | `docker compose --env-file .env.local up -d --no-build` | No |
| Cambiar LOCAL → PRODUCCIÓN | `docker compose --env-file .env.production up -d --no-build` | No |
| Cambiar PRODUCCIÓN → LOCAL | `docker compose --env-file .env.local up -d --no-build` (tras la primera vez) | No |
| Detener (conserva contenedores y datos) | `docker compose stop` | No |
| Apagar (elimina contenedores, conserva datos) | `docker compose down` | No |

Notas:
- Cambiar de modo recrea `app` (CORS) y `frontend`: el backend se reinicia unos segundos. PostgreSQL no se toca.
- En modo LOCAL el sitio público no funciona (su origen no está en CORS); al volver a PRODUCCIÓN todo queda como antes.
- No usar `docker compose down -v`: borraría el volumen de datos compartido.
- Para evitar que variables del shell alteren el resultado, se puede anteponer `env -i PATH="$PATH" HOME="$HOME"` (práctica de DEP-01).
- Tras cambios de código del frontend: añadir `--build` en el modo correspondiente.
- La sesión (cookie de refresco `Secure`, `SameSite=None`) funciona en `http://localhost` con Chrome/Firefox; Safari no guarda cookies `Secure` en http, por lo que allí la sesión dura lo que el token de acceso (1 h).
- PostgreSQL ya se publicaba en el puerto 4350 del host antes de este cambio; no se modificó.

## Versiones fijadas (nunca `latest`)
Cada imagen se identifica por el **commit de `origin/main`** de su repositorio (`BACKEND_IMAGE_TAG`, `FRONTEND_IMAGE_TAG` en `.env.local` y `.env.production`) y el compose usa `pull_policy: never`. Si falta la variable, `docker compose` **falla** en lugar de usar una imagen antigua; un reinicio (`up -d`, reinicio de Docker) siempre vuelve a la versión etiquetada. Ya no existe una etiqueta móvil que otro proceso pueda reapuntar a una imagen vieja.

Desplegar una versión nueva:
1. Worktrees limpios de `origin/main` (`git worktree add --detach <ruta>/easy-finance-backend origin/main` y lo mismo en el frontend, hermanos entre sí).
2. Respaldo verificado (DEP-01) y línea base.
3. Fijar las etiquetas nuevas en `.env.local`/`.env.production` (commit corto de cada repositorio) y construir con `docker compose --env-file .env.local build app frontend` desde esos worktrees.
4. `docker compose --env-file .env.local up -d --no-build app frontend` (PostgreSQL no se recrea).
Antes de cada despliegue se etiqueta la imagen en ejecución como `rollback-<fecha>-<motivo>`; un rollback es **temporal** (se vuelve a desplegar origin/main), nunca la versión definitiva.

## Reversión

Borrar `.env.local`, `.env.production` y el bloque `args`/`image` del servicio `frontend`; PRODUCCIÓN no cambia (la configuración resuelta por defecto es la misma salvo el argumento de build `production`, que es el valor de siempre).
