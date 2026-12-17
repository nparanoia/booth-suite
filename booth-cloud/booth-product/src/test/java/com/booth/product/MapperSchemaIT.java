package com.booth.product;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 基于 Testcontainers MySQL 8.4 运行全部 Flyway 迁移并校验实体映射。
 * 运行：mvn -pl booth-product -am verify -Dit.test=MapperSchemaIT
 */
@Testcontainers
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "spring.cloud.nacos.config.enabled=false",
        "spring.cloud.nacos.discovery.register-enabled=false",
        "spring.task.scheduling.enabled=false",
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "booth.security.allow-dev-secret=true"
})
class MapperSchemaIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
            .withDatabaseName("booth_product")
            .withUsername("booth")
            .withPassword("booth123")
            .withStartupTimeoutSeconds(240)
            .withConnectTimeoutSeconds(240);

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> MYSQL.getJdbcUrl() + "?characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true");
        registry.add("spring.datasource.username", MYSQL::getUsername);
        registry.add("spring.datasource.password", MYSQL::getPassword);
    }

    @MockitoBean
    private RedisMessageListenerContainer productCacheListener;

    @Autowired
    private ApplicationContext context;

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void everyMapperMatchesItsTable() {
        Map<String, BaseMapper> mappers = context.getBeansOfType(BaseMapper.class);
        assertThat(mappers).hasSize(11);
        mappers.forEach((name, mapper) -> assertThatCode(() -> mapper.selectList(Wrappers.query().last("LIMIT 1")))
                .as(name)
                .doesNotThrowAnyException());
    }
}
