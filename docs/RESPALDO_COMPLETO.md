# Respaldo completo (SUPER_ADMIN): procedimiento mínimo y seguro

Este documento explica cómo autorizar al administrador del sistema (rol global `SUPER_ADMIN`), cómo habilitar el respaldo completo, cómo usarlo con cuidado y cómo restaurarlo en un entorno aislado. **Nada de esto se ejecuta solo: es un procedimiento manual del operador.** Por defecto el respaldo está DESHABILITADO y nadie tiene `SUPER_ADMIN`.

## 1. Qué es

- `SUPER_ADMIN` es un rol **global** (tabla `global_roles`, asignado en `user_global_roles`), distinto de `ACCOUNT_ADMIN` (rol dentro de una cuenta). No pertenece a ninguna cuenta ni da acceso a los informes de una cuenta ajena; solo habilita el respaldo del sistema.
- El respaldo completo (`GET /api/v1/system/backup/status` y `GET /api/v1/system/backup/download`) genera un ZIP con: `postgres/easyfinance.dump` (`pg_dump -Fc`, TODA la base), `MANIFEST.json`, `SHA256SUMS.txt` y `RESTAURACION.md`.
- Condiciones para que funcione: el usuario tiene `SUPER_ADMIN` **y** `EASYFINANCE_BACKUP_ENABLED=true`. Si falta cualquiera, `status` informa `authorized:false` y `download` responde 409/403. Cada generación y descarga queda en `audit_events` (`SYSTEM_BACKUP_GENERATED`, `SYSTEM_BACKUP_DOWNLOADED`).
- El ZIP contiene hashes de contraseñas, refresh tokens y datos financieros de todas las cuentas: es un secreto.

## 2. Conceder `SUPER_ADMIN` (SQL mínimo y auditable)

Ejecutar con el usuario de base de datos de la aplicación (o un administrador de PostgreSQL), en UNA transacción, indicando el correo exacto del administrador. Registrar en la bitácora del operador: fecha, quién autorizó, correo y motivo.

```sql
BEGIN;

-- 1) Verificación previa: debe existir exactamente 1 usuario ACTIVO con ese correo y aún no tener el rol.
SELECT u.id, u.email, u.status,
       EXISTS (SELECT 1 FROM user_global_roles g JOIN global_roles r ON r.id = g.global_role_id
               WHERE g.user_id = u.id AND r.name = 'SUPER_ADMIN') AS ya_es_super_admin
FROM users u WHERE u.email = 'admin@example.com';
-- Quién tiene hoy el rol (lo esperado en un sistema sin autorizar: 0 filas):
SELECT u.id, u.email FROM user_global_roles g JOIN global_roles r ON r.id = g.global_role_id JOIN users u ON u.id = g.user_id WHERE r.name = 'SUPER_ADMIN';

-- 2) Concesión (un solo INSERT; devuelve la fila creada)
INSERT INTO user_global_roles (user_id, global_role_id)
SELECT u.id, r.id FROM users u, global_roles r
WHERE u.email = 'admin@example.com' AND u.status = 'ACTIVE' AND r.name = 'SUPER_ADMIN'
ON CONFLICT DO NOTHING
RETURNING user_id, global_role_id;

-- 3) Verificación posterior: exactamente el usuario esperado.
SELECT u.id, u.email FROM user_global_roles g JOIN global_roles r ON r.id = g.global_role_id JOIN users u ON u.id = g.user_id WHERE r.name = 'SUPER_ADMIN';

-- Si algo no cuadra: ROLLBACK;   Si cuadra: COMMIT;
COMMIT;
```

El rol viaja en el token: el administrador debe **cerrar sesión y volver a entrar** para que su token lo incluya.

### Retirar el rol (rollback / al terminar)

```sql
BEGIN;
DELETE FROM user_global_roles
WHERE global_role_id = (SELECT id FROM global_roles WHERE name = 'SUPER_ADMIN')
  AND user_id = (SELECT id FROM users WHERE email = 'admin@example.com')
RETURNING user_id;
-- Comprobar que ya no queda nadie con el rol (0 filas):
SELECT u.email FROM user_global_roles g JOIN global_roles r ON r.id = g.global_role_id JOIN users u ON u.id = g.user_id WHERE r.name = 'SUPER_ADMIN';
COMMIT;
```

Los tokens ya emitidos conservan el rol hasta que expiren (`JWT_EXPIRATION`, 1 hora por defecto); el interruptor `EASYFINANCE_BACKUP_ENABLED=false` (sección 3) lo cierra de inmediato al reiniciar.

## 3. Habilitar y deshabilitar el respaldo

Variables (ya declaradas en `docker-compose.yml` con valores por defecto que lo mantienen **deshabilitado**):

| Variable | Defecto | Uso |
|---|---|---|
| `EASYFINANCE_BACKUP_ENABLED` | `false` | `true` habilita el respaldo |
| `EASYFINANCE_BACKUP_PG_DUMP_PATH` | `pg_dump` | Ruta del cliente (la imagen trae PostgreSQL 17 en el PATH) |
| `EASYFINANCE_BACKUP_TIMEOUT` | `PT15M` | Tiempo máximo de `pg_dump` (ISO-8601) |
| `EASYFINANCE_BACKUP_TEMP_DIR` | `/tmp` | Directorio temporal; el usuario del contenedor (`easyfinance`, sin shell) solo puede escribir en `/tmp` (`/app` es de solo lectura para él) |
| `EASYFINANCE_EXPORTS_MAX_CONCURRENT` / `..._PER_ACCOUNT` | `2` / `1` | Concurrencia del informe financiero |

Habilitar (solo durante la ventana autorizada): poner `EASYFINANCE_BACKUP_ENABLED=true` en el `.env` del modo correspondiente y recrear solo el servicio `app` (`docker compose --env-file .env.production up -d app`). Deshabilitar: volver a `false` (o quitar la línea) y recrear. No hay que tocar la base de datos para deshabilitar.

## 4. Cuidados

1. **Cifrar el ZIP apenas se descargue** (por ejemplo `age -p`, `gpg -c` o un volumen cifrado) y borrar el original sin cifrar. Un ZIP sin cifrar equivale a entregar todas las cuentas y sesiones.
2. **Dónde guardarlo**: almacenamiento con acceso restringido y fuera del repositorio y de los directorios temporales; nunca en el repositorio, en tickets, en correo ni en chats. Conservar la cadena `sha256` (`SHA256SUMS.txt`) por separado.
3. **Verificar** siempre `sha256sum -c SHA256SUMS.txt` antes de confiar en el respaldo.
4. **Retirar el rol y deshabilitar el respaldo apenas se use** (secciones 2 y 3). `SUPER_ADMIN` no es un rol permanente.
5. El respaldo se genera en `/tmp` del contenedor y se elimina al terminar la descarga; si el proceso muriera a mitad, revisar y borrar restos (`docker exec easy-finance-backend ls /tmp`).
6. No ejecutar restauraciones sobre la base de producción: ver sección 5.

## 5. Restaurar en un entorno aislado (verificación)

Siempre en una base **vacía y aislada**, nunca sobre producción. Con Docker (nombres de ejemplo, red propia):

```bash
unzip easy-finance-respaldo-*.zip -d respaldo && cd respaldo
sha256sum -c SHA256SUMS.txt                       # todas las líneas deben terminar en OK

docker network create ef-restore-net
docker run -d --name ef-restore-pg --network ef-restore-net \
  -e POSTGRES_DB=easy_finance -e POSTGRES_USER=easy_finance -e POSTGRES_PASSWORD='<contraseña de laboratorio>' \
  -v "$PWD/postgres":/dump:ro postgres:17-alpine
docker exec ef-restore-pg pg_restore -U easy_finance -d easy_finance --no-owner --no-privileges --exit-on-error /dump/easyfinance.dump
```

Comprobaciones recomendadas:

- Flyway: `SELECT version, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 1;` debe coincidir con `flyway.lastMigration` del `MANIFEST.json` (V68 con esta versión) y `success = true`.
- Conteos por tabla iguales a los del origen en el instante del respaldo (las únicas diferencias esperables son filas de `audit_events` posteriores al volcado) y `SELECT count(*) FROM pg_constraint WHERE contype='f' AND NOT convalidated;` igual a 0.
- Arrancar la aplicación contra esa base (`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`) con la misma imagen y verificar `/actuator/health` en `UP` y que Flyway diga «up to date».

Al terminar: `docker rm -fv ef-restore-pg && docker network rm ef-restore-net` y borrar el ZIP descifrado y la carpeta `respaldo/`.

Procedimiento verificado de punta a punta con la imagen construida desde esta rama (copia de laboratorio con V68): descarga, `sha256sum -c` OK, restauración en PostgreSQL 17 vacío, mismos conteos, 0 FKs sin validar, Flyway en 68 y aplicación en `UP`.
