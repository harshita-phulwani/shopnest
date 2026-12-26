package com.shopnest.audit;

import com.shopnest.common.Hashes;
import com.shopnest.common.Tx;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Copies committed audit events into numbered files. Each manifest digest covers the previous one, so
 * editing or removing an exported file breaks every later digest. The directory stands in for S3 Object Lock.
 */
public class AuditExporter {
    private static final int BATCH_SIZE = 500;
    private final JdbcTemplate db;
    private final Tx tx;
    private final Path directory;

    public AuditExporter(JdbcTemplate db, Tx tx, Path directory) {
        this.db = db;
        this.tx = tx;
        this.directory = directory;
    }

    private record Row(long seq, String json) {}

    /** Returns the number of events exported. */
    public int exportNext() {
        return tx.call(() -> {
            // One exporter at a time. The lock is released with the transaction.
            db.query("SELECT pg_advisory_xact_lock(7241)", rs -> {});
            List<Row> rows = db.query("""
                    SELECT e.seq, row_to_json(e)::text AS body FROM audit_event e
                     WHERE NOT EXISTS (SELECT 1 FROM audit_export x WHERE x.seq = e.seq)
                     ORDER BY e.seq LIMIT ?""",
                    (rs, i) -> new Row(rs.getLong("seq"), rs.getString("body")), BATCH_SIZE);
            if (rows.isEmpty()) {
                return 0;
            }
            long batch = db.queryForObject("SELECT COALESCE(MAX(batch), 0) + 1 FROM audit_batch", Long.class);
            String previous = batch == 1 ? "genesis" : db.queryForObject(
                    "SELECT manifest_digest FROM audit_batch WHERE batch = ?", String.class, batch - 1);
            String body = String.join("\n", rows.stream().map(Row::json).toList()) + "\n";
            String digest = Hashes.sha256(previous + "\n" + body);

            for (Row row : rows) {
                db.update("INSERT INTO audit_export (seq, batch) VALUES (?, ?)", row.seq(), batch);
            }
            db.update("INSERT INTO audit_batch (batch, events, manifest_digest) VALUES (?, ?, ?)",
                    batch, rows.size(), digest);
            // Written last: a file from a rolled-back attempt is replaced when the batch is retried.
            write(batch, digest, body);
            return rows.size();
        });
    }

    private void write(long batch, String digest, String body) {
        try {
            Files.createDirectories(directory);
            String name = "audit-%08d".formatted(batch);
            Files.writeString(directory.resolve(name + ".ndjson"), body,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            Files.writeString(directory.resolve(name + ".sha256"), digest + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
