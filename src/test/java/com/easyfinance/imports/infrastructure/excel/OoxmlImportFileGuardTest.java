package com.easyfinance.imports.infrastructure.excel;

import com.easyfinance.imports.support.TestWorkbooks;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OoxmlImportFileGuardTest {

    private final OoxmlFileGuard guard = new OoxmlFileGuard(1_000_000, 300);

    @Test
    void acceptsARealWorkbook() {
        byte[] ok = TestWorkbooks.workbook(List.of("A"), List.of(List.of("x")));
        assertThatCode(() -> guard.verify(ok)).doesNotThrowAnyException();
    }

    @Test
    void rejectsNonZipContentRenamedAsXlsx() {
        assertThatThrownBy(() -> guard.verify("no soy un excel".getBytes())).hasMessageContaining(".xlsx");
    }

    @Test
    void rejectsZipWithoutOoxmlParts() throws Exception {
        assertThatThrownBy(() -> guard.verify(zip("otro.txt", 10))).isInstanceOf(RuntimeException.class);
    }

    @Test
    void rejectsZipBombByUncompressedSize() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            z.putNextEntry(new ZipEntry("[Content_Types].xml"));
            z.write("<x/>".getBytes());
            z.putNextEntry(new ZipEntry("xl/workbook.xml"));
            z.write(new byte[5_000_000]);
        }
        assertThatThrownBy(() -> guard.verify(out.toByteArray())).isInstanceOf(RuntimeException.class);
    }

    private static byte[] zip(String name, int size) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            z.putNextEntry(new ZipEntry(name));
            z.write(new byte[size]);
        }
        return out.toByteArray();
    }
}
