package com.example.cutdemotwo.persistence;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.nio.file.Path;

/**
 * 企业自定义契约包双模存储装配：
 * 跟随库存存储模式自动启用独立文件目录或数据库表，先解析 {@link InventoryStore} 确保 MySQL 模式下 Flyway V18 已执行。
 */
@Configuration
public class ConstraintPackStoreConfiguration {

    @Bean(destroyMethod = "close")
    public ConstraintPackStore constraintPackStore(
            InventoryStore inventory,
            ObjectProvider<DataSource> dataSourceProvider,
            @Value("${cutdemo.constraint-packs.path:${cutdemo.state.path:data/cutdemo-state.json}.constraint-packs}") String packPath
    ) {
        if (inventory.shared()) {
            return new JdbcConstraintPackStore(dataSourceProvider.getObject());
        }
        return new FileConstraintPackStore(Path.of(packPath));
    }
}
