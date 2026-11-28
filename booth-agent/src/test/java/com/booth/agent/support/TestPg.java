package com.booth.agent.support;

import com.booth.agent.knowledge.LocalPg;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;

/**
 * 测试环境 PostgreSQL 解析：优先复用本机 5433（Docker Compose 或 conda .pg），
 * 不可用时回退到 Testcontainers 启动一次性 pgvector 容器。
 */
public final class TestPg {

    private static final Object LOCK = new Object();
    private static volatile boolean resolved;
    private static volatile String url;
    private static volatile String username;
    private static volatile String password;
    private static PostgreSQLContainer<?> container;

    private TestPg() {
    }

    public static void ensureStarted() {
        if (resolved) {
            return;
        }
        synchronized (LOCK) {
            if (resolved) {
                return;
            }
            if (LocalPg.isAvailable() || LocalPg.hasLocalBinary()) {
                LocalPg.ensureStarted();
                url = LocalPg.jdbcUrl();
                username = LocalPg.user();
                password = LocalPg.password();
                resolved = true;
                return;
            }
            DockerImageName image = DockerImageName.parse("pgvector/pgvector:pg16")
                    .asCompatibleSubstituteFor("postgres");
            container = new PostgreSQLContainer<>(image)
                    .withDatabaseName("booth_agent")
                    .withUsername(LocalPg.USER)
                    .withPassword(LocalPg.PASSWORD);
            container.start();
            url = container.getJdbcUrl();
            username = container.getUsername();
            password = container.getPassword();
            try (Connection connection = DriverManager.getConnection(url, username, password);
                 Statement statement = connection.createStatement()) {
                statement.execute("CREATE EXTENSION IF NOT EXISTS vector");
            } catch (Exception exception) {
                throw new IllegalStateException("Testcontainers pgvector 初始化失败: " + exception.getMessage(), exception);
            }
            resolved = true;
        }
    }

    public static String jdbcUrl() {
        ensureStarted();
        return url;
    }

    public static String username() {
        ensureStarted();
        return username;
    }

    public static String password() {
        ensureStarted();
        return password;
    }
}
