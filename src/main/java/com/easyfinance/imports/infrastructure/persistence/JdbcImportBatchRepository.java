package com.easyfinance.imports.infrastructure.persistence;

import com.easyfinance.imports.application.port.out.ImportBatchRepositoryPort;
import com.easyfinance.imports.domain.model.ImportBatch;
import com.easyfinance.imports.domain.model.ImportBatchStatus;
import com.easyfinance.imports.domain.model.ImportType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;

@Repository
public class JdbcImportBatchRepository implements ImportBatchRepositoryPort {

    private static final String COLUMNS = """
            id, account_id, import_type, file_name, file_sha256, status, file_bytes, created_by, created_at, expires_at, confirmed_at,
            confirmed_by, idempotency_key, request_hash, total_rows, valid_rows, invalid_rows, possible_duplicate_rows,
            preview_rows::text AS preview_rows, result::text AS result
            """;

    private final JdbcTemplate jdbc;

    public JdbcImportBatchRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public ImportBatch insert(ImportBatch b) {
        Long id = jdbc.queryForObject("""
                INSERT INTO import_batches (account_id, import_type, file_name, file_sha256, status, file_bytes, created_by, created_at, expires_at,
                                            total_rows, valid_rows, invalid_rows, possible_duplicate_rows, preview_rows)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb)) RETURNING id
                """, Long.class,
                b.accountId(), b.type().name(), b.fileName(), b.fileSha256(), b.status().name(), b.fileBytes(), b.createdBy(),
                Timestamp.from(b.createdAt()), b.expiresAt() == null ? null : Timestamp.from(b.expiresAt()),
                b.totalRows(), b.validRows(), b.invalidRows(), b.possibleDuplicateRows(), b.previewRowsJson());
        return new ImportBatch(id, b.accountId(), b.type(), b.fileName(), b.fileSha256(), b.status(), b.fileBytes(), b.createdBy(), b.createdAt(),
                b.expiresAt(), null, null, null, null, b.totalRows(), b.validRows(), b.invalidRows(), b.possibleDuplicateRows(), b.previewRowsJson(), null);
    }

    @Override
    public Optional<ImportBatch> find(Long accountId, ImportType type, Long batchId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM import_batches WHERE account_id = ? AND import_type = ? AND id = ?",
                MAPPER, accountId, type.name(), batchId).stream().findFirst();
    }

    @Override
    public Optional<ImportBatch> findForUpdate(Long accountId, ImportType type, Long batchId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM import_batches WHERE account_id = ? AND import_type = ? AND id = ? FOR UPDATE",
                MAPPER, accountId, type.name(), batchId).stream().findFirst();
    }

    @Override
    public Optional<ConfirmedRef> findConfirmedByHash(Long accountId, ImportType type, String fileSha256, Long excludingBatchId) {
        return jdbc.query("""
                SELECT id, confirmed_at FROM import_batches
                WHERE account_id = ? AND import_type = ? AND file_sha256 = ? AND status = 'CONFIRMED' AND id <> ?
                ORDER BY confirmed_at DESC LIMIT 1
                """, (rs, i) -> new ConfirmedRef(rs.getLong("id"), rs.getTimestamp("confirmed_at").toInstant()),
                accountId, type.name(), fileSha256, excludingBatchId == null ? 0L : excludingBatchId).stream().findFirst();
    }

    @Override
    public boolean idempotencyKeyUsedByOtherBatch(Long accountId, String idempotencyKey, Long batchId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM import_batches WHERE account_id = ? AND idempotency_key = ? AND id <> ?",
                Integer.class, accountId, idempotencyKey, batchId);
        return count != null && count > 0;
    }

    @Override
    public void markConfirmed(Long batchId, Instant confirmedAt, Long confirmedBy, String idempotencyKey, String requestHash, String resultJson) {
        int updated = jdbc.update("""
                UPDATE import_batches SET status = 'CONFIRMED', confirmed_at = ?, confirmed_by = ?, idempotency_key = ?, request_hash = ?,
                       result = CAST(? AS jsonb), file_bytes = NULL, expires_at = NULL
                WHERE id = ? AND status = 'PREVIEW'
                """, Timestamp.from(confirmedAt), confirmedBy, idempotencyKey, requestHash, resultJson, batchId);
        if (updated != 1) {
            throw new IllegalStateException("Import batch " + batchId + " could not be confirmed (status is not PREVIEW).");
        }
    }

    @Override
    public int expirePreviews(Instant now) {
        return jdbc.update("UPDATE import_batches SET status = 'EXPIRED', file_bytes = NULL, preview_rows = NULL WHERE status = 'PREVIEW' AND expires_at <= ?",
                Timestamp.from(now));
    }

    @Override
    public int deleteExpiredBefore(Instant threshold) {
        return jdbc.update("DELETE FROM import_batches WHERE status = 'EXPIRED' AND created_at < ?", Timestamp.from(threshold));
    }

    private static final RowMapper<ImportBatch> MAPPER = (ResultSet rs, int i) -> map(rs);

    private static ImportBatch map(ResultSet rs) throws SQLException {
        Timestamp expires = rs.getTimestamp("expires_at");
        Timestamp confirmed = rs.getTimestamp("confirmed_at");
        return new ImportBatch(
                rs.getLong("id"), rs.getLong("account_id"), ImportType.valueOf(rs.getString("import_type")), rs.getString("file_name"),
                rs.getString("file_sha256"), ImportBatchStatus.valueOf(rs.getString("status")), rs.getBytes("file_bytes"),
                (Long) rs.getObject("created_by"), rs.getTimestamp("created_at").toInstant(), expires == null ? null : expires.toInstant(),
                confirmed == null ? null : confirmed.toInstant(), (Long) rs.getObject("confirmed_by"), rs.getString("idempotency_key"),
                rs.getString("request_hash"), rs.getInt("total_rows"), rs.getInt("valid_rows"), rs.getInt("invalid_rows"),
                rs.getInt("possible_duplicate_rows"), rs.getString("preview_rows"), rs.getString("result"));
    }
}
