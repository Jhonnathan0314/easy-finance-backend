package com.easyfinance.exports.backup;

import com.easyfinance.exports.shared.BackupFailedException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PgDumpCommandTest {

    private static final String PASSWORD = "p@ss w0rd;$(rm -rf /)";

    @Test
    void parsesHostPortAndDatabaseFromTheJdbcUrl() {
        DbTarget t = DbTarget.parse("jdbc:postgresql://postgres:5432/easy_finance", "easy_finance", PASSWORD);
        assertThat(t.host()).isEqualTo("postgres");
        assertThat(t.port()).isEqualTo(5432);
        assertThat(t.database()).isEqualTo("easy_finance");
        assertThat(DbTarget.parse("jdbc:postgresql://db.interno/app?sslmode=require", "u", "x").port()).isEqualTo(5432);
        assertThat(DbTarget.parse("jdbc:postgresql://db.interno/app?sslmode=require", "u", "x").sslMode()).isEqualTo("require");
        assertThat(DbTarget.parse("jdbc:postgresql://[::1]:6543/app", "u", "x").host()).isEqualTo("::1");
    }

    @Test
    void argumentsAreAFixedListWithoutShellAndWithoutThePassword() {
        DbTarget t = DbTarget.parse("jdbc:postgresql://postgres:5432/easy_finance", "easy_finance", PASSWORD);
        List<String> args = PgDumpCommand.dumpArguments("/usr/bin/pg_dump", t);
        assertThat(args).containsExactly("/usr/bin/pg_dump", "-Fc", "--no-owner", "--no-privileges", "--no-password", "--host=postgres", "--port=5432", "--username=easy_finance",
                "--dbname=easy_finance");
        assertThat(String.join(" ", args)).doesNotContain(PASSWORD).doesNotContain("p@ss");
        assertThat(args).doesNotContain("sh", "-c", "bash", "/bin/sh");
        assertThat(args).noneMatch(a -> a.contains(";") || a.contains("$(") || a.contains("|") || a.contains("&"));
        assertThat(PgDumpCommand.versionArguments("pg_dump")).containsExactly("pg_dump", "--version");
    }

    @Test
    void thePasswordTravelsOnlyInThePgpasswordEnvironmentVariable() {
        DbTarget t = DbTarget.parse("jdbc:postgresql://postgres:5432/easy_finance?sslmode=disable", "easy_finance", PASSWORD);
        Map<String, String> env = PgDumpCommand.extraEnvironment(t);
        assertThat(env).containsEntry("PGPASSWORD", PASSWORD).containsEntry("PGSSLMODE", "disable");
        assertThat(t.toString()).doesNotContain(PASSWORD);
    }

    @Test
    void rejectsValuesThatCouldInjectOptionsOrCommands() {
        for (String url : List.of("jdbc:postgresql://-oops/app", "jdbc:postgresql://host/-d", "jdbc:postgresql://host/app;rm", "jdbc:postgresql://host/ap p", "jdbc:mysql://host/app", "postgres://host/app", "jdbc:postgresql://host")) {
            assertThatThrownBy(() -> DbTarget.parse(url, "u", "p")).as(url).isInstanceOf(BackupFailedException.class);
        }
        assertThatThrownBy(() -> DbTarget.parse("jdbc:postgresql://host/app", "-u", "p")).isInstanceOf(BackupFailedException.class);
        assertThatThrownBy(() -> DbTarget.parse("jdbc:postgresql://host/app", "u;x", "p")).isInstanceOf(BackupFailedException.class);
    }
}
