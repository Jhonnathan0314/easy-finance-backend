package com.easyfinance.exports.backup;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Construye la invocación de pg_dump como LISTA de argumentos fija (sin shell, sin concatenar texto del usuario). La contraseña viaja solo en la variable de
 * entorno {@code PGPASSWORD} del proceso hijo.
 */
final class PgDumpCommand {

    private PgDumpCommand() {
    }

    /** pg_dump -Fc --no-owner --no-privileges, volcado a la salida estándar (el servicio lo escribe a disco en streaming). */
    static List<String> dumpArguments(String pgDumpPath, DbTarget target) {
        List<String> args = new ArrayList<>();
        args.add(pgDumpPath);
        args.add("-Fc");
        args.add("--no-owner");
        args.add("--no-privileges");
        args.add("--no-password");
        args.add("--host=" + target.host());
        args.add("--port=" + target.port());
        args.add("--username=" + target.user());
        args.add("--dbname=" + target.database());
        return List.copyOf(args);
    }

    static List<String> versionArguments(String pgDumpPath) {
        return List.of(pgDumpPath, "--version");
    }

    /** Variables de entorno EXTRA del proceso hijo (la contraseña va aquí y nunca en los argumentos). */
    static Map<String, String> extraEnvironment(DbTarget target) {
        Map<String, String> env = new java.util.LinkedHashMap<>();
        env.put("PGPASSWORD", target.password());
        if (target.sslMode() != null) {
            env.put("PGSSLMODE", target.sslMode());
        }
        return env;
    }
}
