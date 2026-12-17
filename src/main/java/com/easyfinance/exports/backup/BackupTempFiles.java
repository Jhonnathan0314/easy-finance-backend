package com.easyfinance.exports.backup;

import com.easyfinance.exports.BackupProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.stream.Stream;

/** Directorios temporales del respaldo: creación privada (0700), borrado recursivo garantizado y barrido de huérfanos al arrancar. */
@Component
public class BackupTempFiles {

    static final String PREFIX = "ef-backup-";
    private static final Logger log = LoggerFactory.getLogger(BackupTempFiles.class);

    private final BackupProperties properties;

    public BackupTempFiles(BackupProperties properties) {
        this.properties = properties;
    }

    Path create() throws IOException {
        Path base = Path.of(properties.tempDir());
        Files.createDirectories(base);
        try {
            return Files.createTempDirectory(base, PREFIX, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } catch (UnsupportedOperationException ex) {
            return Files.createTempDirectory(base, PREFIX);
        }
    }

    static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.deleteIfExists(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                    Files.deleteIfExists(d);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            log.warn("No se pudo borrar por completo el temporal de respaldo {}: {}", dir.getFileName(), ex.getClass().getSimpleName());
        }
    }

    /** Al arrancar, cualquier directorio {@code ef-backup-*} es huérfano de una ejecución anterior (la instancia nueva no tiene respaldos en curso). */
    @EventListener(ApplicationReadyEvent.class)
    public void sweepOnStartup() {
        if (properties.enabled()) {
            sweep();
        }
    }

    int sweep() {
        Path base = Path.of(properties.tempDir());
        if (!Files.isDirectory(base)) {
            return 0;
        }
        int removed = 0;
        try (Stream<Path> entries = Files.list(base)) {
            for (Path p : (Iterable<Path>) entries.filter(x -> x.getFileName().toString().startsWith(PREFIX) && Files.isDirectory(x))::iterator) {
                deleteQuietly(p);
                removed++;
            }
        } catch (IOException ex) {
            log.warn("No se pudo barrer el directorio temporal de respaldos: {}", ex.getClass().getSimpleName());
        }
        if (removed > 0) {
            log.info("Barrido de temporales de respaldo huérfanos: {} eliminados", removed);
        }
        return removed;
    }
}
