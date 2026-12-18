package com.easyfinance.exports;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Copia los dobles de pg_dump de src/test/resources/exports a un directorio temporal ejecutable (Maven no conserva el bit de ejecución). */
public final class FakePgDump {

    private static final Path DIR = create();

    private FakePgDump() {
    }

    private static Path create() {
        try {
            Path dir = Files.createTempDirectory("ef-fake-pgdump-");
            for (String n : new String[]{"fake-pg-dump-ok.sh", "fake-pg-dump-fail.sh", "fake-pg-dump-slow.sh"}) {
                try (InputStream in = FakePgDump.class.getResourceAsStream("/exports/" + n)) {
                    Path target = dir.resolve(n);
                    Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
                    target.toFile().setExecutable(true);
                }
            }
            dir.toFile().deleteOnExit();
            return dir;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String ok() {
        return DIR.resolve("fake-pg-dump-ok.sh").toString();
    }

    public static String fail() {
        return DIR.resolve("fake-pg-dump-fail.sh").toString();
    }

    public static String slow() {
        return DIR.resolve("fake-pg-dump-slow.sh").toString();
    }
}
