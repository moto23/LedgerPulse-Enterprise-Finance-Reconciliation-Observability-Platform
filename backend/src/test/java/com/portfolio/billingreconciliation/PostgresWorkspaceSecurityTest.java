package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import com.portfolio.billingreconciliation.workspace.WorkspaceCatalog;
import java.util.ArrayList;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@EnabledIfSystemProperty(named = "testcontainers.enabled", matches = "true")
class PostgresWorkspaceSecurityTest extends WorkspaceSecurityTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired WorkspaceCatalog catalog;
    @Autowired @Qualifier("physicalDataSource") DataSource physical;

    @Test
    void admissionReclaimsOnlyAnExpiredDemoPastItsGracePeriod() {
        var sql = new JdbcTemplate(physical);
        var fixtures = new ArrayList<String>();
        String old = "demo_11111111111111111111111111111111";
        String recent = "demo_22222222222222222222222222222222";
        String activeFixture = "demo_33333333333333333333333333333333";
        try {
            for (String schema : new String[] {old, recent, activeFixture}) {
                sql.execute("create schema " + schema);
                fixtures.add(schema);
                int minutes = schema.equals(old) ? 10 : schema.equals(recent) ? 1 : -60;
                sql.update("""
                        insert into public.workspace_catalog (schema_name, expires_at)
                        values (?, current_timestamp - (? * interval '1 minute'))
                        """, schema, minutes);
            }
            var active = catalog.createDemo("4081659e0be8471386d4ec16b15a7bfa");
            fixtures.add(active.schema());
            assertThat(catalog.createDemo("4081659e0be8471386d4ec16b15a7bfa").schema()).isEqualTo(active.schema());
            assertThat(catalog.schemas()).contains("public", recent, activeFixture, active.schema()).doesNotContain(old);
            assertThat(sql.queryForList("select schema_name from information_schema.schemata", String.class))
                    .contains(recent, activeFixture, active.schema()).doesNotContain(old);
        } finally {
            for (String schema : fixtures) {
                sql.execute("drop schema if exists " + schema + " cascade");
                sql.update("delete from public.workspace_catalog where schema_name=?", schema);
            }
        }
    }

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", postgres::getJdbcUrl);
        properties.add("spring.datasource.username", postgres::getUsername);
        properties.add("spring.datasource.password", postgres::getPassword);
        properties.add("spring.datasource.driver-class-name", postgres::getDriverClassName);
        properties.add("spring.jpa.properties.hibernate.dialect", () -> "org.hibernate.dialect.PostgreSQLDialect");
        properties.add("app.security.reclaim-expired-demos", () -> true);
        properties.add("app.security.demo-capacity", () -> 8);
    }
}
