package com.easyfinance.exports.report;

import org.apache.poi.xssf.streaming.SXSSFWorkbook;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Map;

/** Informe ya construido (las hojas viven en archivos temporales de POI, no en memoria). {@link #close()} libera los permisos y borra los temporales. */
public final class ReportHandle implements AutoCloseable {

    private final SXSSFWorkbook workbook;
    private final Runnable release;
    private final String filename;
    private final Map<String, Long> rowCounts;
    private boolean closed;

    ReportHandle(SXSSFWorkbook workbook, Runnable release, String filename, Map<String, Long> rowCounts) {
        this.workbook = workbook;
        this.release = release;
        this.filename = filename;
        this.rowCounts = rowCounts;
    }

    public String filename() {
        return filename;
    }

    public Map<String, Long> rowCounts() {
        return rowCounts;
    }

    public void writeTo(OutputStream out) throws IOException {
        workbook.write(out);
        out.flush();
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            workbook.dispose();
            workbook.close();
        } catch (IOException ignored) {
            // el temporal ya no es utilizable; no hay nada más que hacer
        } finally {
            release.run();
        }
    }
}
