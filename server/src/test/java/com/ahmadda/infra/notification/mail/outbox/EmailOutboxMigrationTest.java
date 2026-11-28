package com.ahmadda.infra.notification.mail.outbox;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.HashSet;

import static org.assertj.core.api.Assertions.assertThat;

class EmailOutboxMigrationTest {

    @Test
    void 기존_이력은_자동발송_예약없이_보존하고_독립적인_요청_ID를_설정한다() throws Exception {
        try (var connection = DriverManager.getConnection("jdbc:h2:mem:outbox-migration;MODE=MySQL");
             var statement = connection.createStatement()) {
            statement.execute("""
                    create table email_outbox (
                        email_outbox_id bigint auto_increment primary key,
                        status varchar(20) not null,
                        created_at datetime(6) not null
                    )
                    """);
            statement.execute("""
                    insert into email_outbox (status, created_at) values
                    ('PENDING', '2026-11-28 10:00:00'),
                    ('FAILED', '2026-11-28 10:00:01'),
                    ('SENT', '2026-11-28 10:00:02'),
                    ('DEAD_LETTER', '2026-11-28 10:00:03')
                    """);
            String migration = Files.readString(Path.of(
                    "src/main/resources/db/migration/V202611281600__schedule_email_outbox_retries.sql"
            ));
            for (String sql : migration.split(";")) {
                if (!sql.isBlank()) {
                    statement.execute(sql);
                }
            }

            var requestIds = new HashSet<String>();
            try (var rows = statement.executeQuery("select * from email_outbox order by email_outbox_id")) {
                while (rows.next()) {
                    assertThat(rows.getInt("attempt_count")).isZero();
                    assertThat(rows.getBoolean("failover_enabled")).isTrue();
                    assertThat(rows.getString("request_id")).startsWith("legacy-");
                    requestIds.add(rows.getString("request_id"));
                    assertThat(rows.getTimestamp("next_attempt_at")).isNull();
                    assertThat(rows.getString("status")).isEqualTo(
                            java.util.List.of("PENDING", "FAILED", "SENT", "DEAD_LETTER")
                                    .get(rows.getInt("email_outbox_id") - 1)
                    );
                }
            }
            assertThat(requestIds).hasSize(4);
        }
    }
}
