package ru.enzolu.invest.storage

import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.testcontainers.postgresql.PostgreSQLContainer

/** Shared PostgreSQL container for integration tests in any module. */
@TestConfiguration(proxyBeanMethods = false)
class PostgresTestcontainer {

    @Bean
    @ServiceConnection
    fun postgres(): PostgreSQLContainer = PostgreSQLContainer("postgres:17-alpine")
}
