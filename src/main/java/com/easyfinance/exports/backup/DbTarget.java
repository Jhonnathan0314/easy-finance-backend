package com.easyfinance.exports.backup;

import com.easyfinance.exports.shared.BackupFailedException;

import java.net.URI;
import java.util.regex.Pattern;

/** Destino de pg_dump obtenido de {@code spring.datasource.url} (host, puerto, base) y de las credenciales configuradas. La contraseña nunca va en la línea de comandos. */
record DbTarget(String host, int port, String database, String user, String password, String sslMode) {

    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9._\\-]+|\\[[0-9A-Fa-f:.]+]");
    private static final Pattern IDENT = Pattern.compile("[A-Za-z0-9._\\-]+");

    /** Interpreta {@code jdbc:postgresql://host[:port]/base[?sslmode=...]}. Rechaza todo lo que no sea un valor simple (evita inyectar opciones en pg_dump). */
    static DbTarget parse(String jdbcUrl, String user, String password) {
        if (jdbcUrl == null || !jdbcUrl.startsWith("jdbc:postgresql://")) {
            throw new BackupFailedException("BACKUP_CONFIG_INVALID", "La conexión a la base de datos no permite generar el respaldo.");
        }
        try {
            URI uri = URI.create(jdbcUrl.substring("jdbc:".length()));
            String host = uri.getHost();
            int port = uri.getPort() > 0 ? uri.getPort() : 5432;
            String path = uri.getPath() == null ? "" : uri.getPath().replaceFirst("^/", "");
            String ssl = null;
            if (uri.getQuery() != null) {
                for (String pair : uri.getQuery().split("&")) {
                    if (pair.startsWith("sslmode=")) {
                        ssl = pair.substring("sslmode=".length());
                    }
                }
            }
            if (host == null || !HOST.matcher(host).matches() || host.startsWith("-") || path.isEmpty() || !IDENT.matcher(path).matches() || path.startsWith("-")
                    || user == null || !IDENT.matcher(user).matches() || user.startsWith("-") || (ssl != null && !IDENT.matcher(ssl).matches())) {
                throw new BackupFailedException("BACKUP_CONFIG_INVALID", "La conexión a la base de datos no permite generar el respaldo.");
            }
            return new DbTarget(host.replace("[", "").replace("]", ""), port, path, user, password == null ? "" : password, ssl);
        } catch (IllegalArgumentException ex) {
            throw new BackupFailedException("BACKUP_CONFIG_INVALID", "La conexión a la base de datos no permite generar el respaldo.");
        }
    }

    /** No imprime la contraseña. */
    @Override
    public String toString() {
        return "DbTarget[host=" + host + ", port=" + port + ", database=" + database + ", user=" + user + "]";
    }
}
