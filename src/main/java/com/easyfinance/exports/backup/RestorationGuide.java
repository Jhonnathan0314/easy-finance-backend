package com.easyfinance.exports.backup;

/** Texto de RESTAURACION.md. Solo NOMBRES de variables de entorno: jamás valores. */
final class RestorationGuide {

    private RestorationGuide() {
    }

    static String render(String generatedAtUtc, String postgresVersion, String pgDumpVersion, String lastMigration, String appVersion) {
        return """
                # Restauración del respaldo completo de Easy Finance

                Generado (UTC): %s
                Versión de la aplicación: %s
                PostgreSQL de origen: %s
                pg_dump utilizado: %s
                Última migración Flyway aplicada en el respaldo: %s

                > **ADVERTENCIA DE SEGURIDAD.** Este respaldo contiene TODA la base de datos, incluidos hashes de contraseñas, tokens de sesión (refresh tokens)
                > y datos financieros personales de todas las cuentas. Trátelo como un secreto: guárdelo cifrado, con acceso restringido, y no lo envíe por canales
                > no seguros. No incluye archivos `.env`, credenciales de despliegue ni claves privadas.

                ## Contenido del ZIP

                - `postgres/easyfinance.dump`: volcado de PostgreSQL en formato personalizado (`pg_dump -Fc --no-owner --no-privileges`).
                - `MANIFEST.json`: fecha, versiones, última migración y tamaño + SHA-256 de cada archivo.
                - `SHA256SUMS.txt`: sumas SHA-256 para verificar la integridad.
                - `RESTAURACION.md`: este documento.

                ## 1. Verificar la integridad

                ```bash
                unzip easy-finance-respaldo-*.zip -d respaldo && cd respaldo
                sha256sum -c SHA256SUMS.txt
                ```

                Todas las líneas deben terminar en `OK`.

                ## 2. Requisitos de PostgreSQL

                - Servidor de destino: PostgreSQL **17 o superior** (el respaldo se generó con PostgreSQL %s). Restaurar en una versión mayor anterior no está soportado.
                - Cliente: `pg_restore` de la misma versión mayor o superior.

                ## 3. Crear una base vacía y restaurar

                ```bash
                createdb -U postgres easy_finance_restaurada
                pg_restore --no-owner --no-privileges --exit-on-error \\
                  -U postgres -d easy_finance_restaurada postgres/easyfinance.dump
                ```

                `--no-owner --no-privileges` hace que todos los objetos pertenezcan al usuario que restaura; después otorgue acceso al rol que usará la aplicación
                (el mismo de `DB_USERNAME`). Use una base de datos VACÍA: no restaure encima de datos existentes.

                ## 4. Verificar Flyway

                ```bash
                psql -U postgres -d easy_finance_restaurada -c \\
                  "SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 3;"
                ```

                La última fila debe ser la versión **%s** con `success = t`. Al arrancar la aplicación contra esta base, Flyway la considerará al día (no aplicará
                migraciones si la aplicación es de la misma versión; si es más nueva aplicará solo las migraciones pendientes).

                ## 5. Requisitos externos para operar la aplicación restaurada

                Todo el estado persistente de Easy Finance está en PostgreSQL: la aplicación NO guarda archivos subidos, adjuntos ni datos en volúmenes propios (las
                importaciones de Excel se procesan en memoria y sus filas viven en la base). Pero la aplicación necesita, fuera de este respaldo, las siguientes
                variables de entorno / secretos de despliegue (solo se listan los nombres; sus valores NO están en el ZIP y deben provenir de su gestor de secretos):

                | Variable | Para qué sirve |
                |---|---|
                | `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | Conexión a la base restaurada |
                | `JWT_SECRET`, `JWT_ISSUER`, `JWT_EXPIRATION` | Firma y validez de los tokens de acceso. Si `JWT_SECRET` cambia, las sesiones activas dejan de ser válidas (los usuarios vuelven a iniciar sesión) |
                | `REFRESH_TOKEN_EXPIRATION`, `REFRESH_TOKEN_COOKIE_SECURE` | Sesiones largas (refresh tokens) |
                | `CORS_ALLOWED_ORIGINS`, `CORS_ALLOWED_METHODS`, `CORS_ALLOWED_HEADERS`, `CORS_EXPOSED_HEADERS`, `CORS_ALLOW_CREDENTIALS`, `CORS_MAX_AGE` | Orígenes permitidos del frontend (incluir `Idempotency-Key` en los encabezados permitidos) |
                | `SERVER_PORT`, `SPRING_PROFILES_ACTIVE` | Puerto y perfil |
                | `EASYFINANCE_BACKUP_ENABLED`, `EASYFINANCE_BACKUP_PG_DUMP_PATH`, `EASYFINANCE_BACKUP_TIMEOUT`, `EASYFINANCE_BACKUP_TEMP_DIR` | Solo si se desea volver a habilitar el respaldo en el nuevo entorno |

                Además, para volver a generar respaldos hace falta el cliente `pg_dump` de la misma versión mayor que la base, y un usuario con rol global
                `SUPER_ADMIN` (la tabla `user_global_roles` viaja en el respaldo).

                ## 6. Comprobaciones finales sugeridas

                - Arrancar la aplicación apuntando a la base restaurada y consultar `/actuator/health` (debe responder `UP`).
                - Iniciar sesión con un usuario existente y comparar un total conocido (por ejemplo, el patrimonio o el total de gastos de un mes).
                """.formatted(generatedAtUtc, appVersion, postgresVersion, pgDumpVersion, lastMigration, postgresVersion, lastMigration);
    }
}
