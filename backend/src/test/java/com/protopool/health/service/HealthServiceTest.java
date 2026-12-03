package com.protopool.health.service;

import com.protopool.health.dto.HealthStatusResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.env.MockEnvironment;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HealthServiceTest {

    @Mock
    private DataSource dataSource;

    @Mock
    private Connection connection;

    @Mock
    private PreparedStatement preparedStatement;

    @Mock
    private ResultSet resultSet;

    @Mock
    private DatabaseMetaData metaData;

    private HealthService healthService;

    @BeforeEach
    void setUp() {
        MockEnvironment environment = new MockEnvironment().withProperty("dummy", "val");
        environment.setActiveProfiles("test");
        healthService = new HealthService(dataSource, environment, "0.1.0-SNAPSHOT");
    }

    @Test
    void checkHealthReturnsUpWhenDatabaseProbeSucceeds() throws Exception {
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement("SELECT 1")).thenReturn(preparedStatement);
        when(preparedStatement.executeQuery()).thenReturn(resultSet);
        when(resultSet.next()).thenReturn(true);
        when(connection.getMetaData()).thenReturn(metaData);
        when(metaData.getDatabaseProductName()).thenReturn("MySQL");
        when(metaData.getDatabaseProductVersion()).thenReturn("8.4.0");

        HealthStatusResponse response = healthService.checkHealth();

        assertThat(response.status()).isEqualTo("UP");
        assertThat(response.application()).isEqualTo("ProtoPool");
        assertThat(response.activeProfile()).isEqualTo("test");
        assertThat(response.database().connected()).isTrue();
        assertThat(response.database().engine()).isEqualTo("MySQL");
        assertThat(response.database().productVersion()).isEqualTo("8.4.0");
    }

    @Test
    void checkHealthReturnsDegradedWhenDatabaseConnectionFails() throws Exception {
        when(dataSource.getConnection()).thenThrow(new SQLException("Connection refused"));

        HealthStatusResponse response = healthService.checkHealth();

        assertThat(response.status()).isEqualTo("DEGRADED");
        assertThat(response.database().connected()).isFalse();
        assertThat(response.database().engine()).isEqualTo("Unavailable");
        assertThat(response.database().detail()).contains("SQLException");
    }
}
