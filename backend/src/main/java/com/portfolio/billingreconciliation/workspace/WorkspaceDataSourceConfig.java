package com.portfolio.billingreconciliation.workspace;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.flyway.FlywayDataSource;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.DelegatingDataSource;

@Configuration(proxyBeanMethods = false)
class WorkspaceDataSourceConfig {
    @Bean
    @FlywayDataSource
    @ConfigurationProperties("spring.datasource.hikari")
    HikariDataSource physicalDataSource(DataSourceProperties properties) {
        HikariDataSource pool = properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
        pool.setSchema(WorkspaceContext.LEGACY);
        return pool;
    }

    @Bean
    @Primary
    DataSource dataSource(@Qualifier("physicalDataSource") DataSource physical) {
        return new DelegatingDataSource(physical) {
            @Override
            public Connection getConnection() throws SQLException {
                return scope(super.getConnection());
            }

            @Override
            public Connection getConnection(String username, String password) throws SQLException {
                return scope(super.getConnection(username, password));
            }

            private Connection scope(Connection connection) throws SQLException {
                try {
                    connection.setSchema(WorkspaceContext.schema());
                    return connection;
                } catch (SQLException ex) {
                    connection.close();
                    throw ex;
                }
            }
        };
    }

    @Bean
    FlywayMigrationStrategy migrateWorkspaces(WorkspaceCatalog catalog,
            @org.springframework.beans.factory.annotation.Value("${app.security.private-training:false}") boolean training) {
        return flyway -> {
            flyway.migrate();
            if (training || catalog.schemas().contains(WorkspaceContext.TRAINING)) {
                catalog.migrate(WorkspaceContext.TRAINING);
                catalog.registerTraining();
            }
            catalog.activeEventSchemas().stream()
                    .filter(schema -> WorkspaceContext.isDemoSchema(schema) || WorkspaceContext.isNamedSchema(schema))
                    .forEach(catalog::migrate);
        };
    }
}
