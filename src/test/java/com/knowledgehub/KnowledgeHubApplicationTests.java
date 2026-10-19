package com.knowledgehub;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class KnowledgeHubApplicationTests {

    @Autowired
    private DataSource dataSource;

    @Test
    void contextLoads() {
        // 能启动 = 自动配置、@RestControllerAdvice、Filter 注册全部成功
    }

    @Test
    void flywayV1_shouldCreateCoreTables() throws Exception {
        // 启动时 Flyway 对 H2 执行了生产同源的 V1__init_core_tables.sql，
        // 两张表必须存在且为空。这条同时守住「测试库结构 = 生产结构」。
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet =
                     statement.executeQuery("SELECT COUNT(*) FROM users")) {
            assertTrue(resultSet.next());
            assertEquals(0, resultSet.getInt(1));
        }

        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet =
                     statement.executeQuery("SELECT COUNT(*) FROM knowledge_bases")) {
            assertTrue(resultSet.next());
            assertEquals(0, resultSet.getInt(1));
        }
    }
}
