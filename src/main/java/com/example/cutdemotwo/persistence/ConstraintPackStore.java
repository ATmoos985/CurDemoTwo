package com.example.cutdemotwo.persistence;

import com.example.cutdemotwo.contracts.nesting.ConstraintPackDescriptor;

import java.util.List;
import java.util.Optional;

/**
 * 企业自定义声明式契约包双模持久化端口（支持文件模式与 JDBC/MySQL 模式）。
 * 严禁触碰实物库存数据或递增库存 revision。
 */
public interface ConstraintPackStore extends AutoCloseable {

    List<ConstraintPackDescriptor> listAll();

    Optional<ConstraintPackDescriptor> find(String packId);

    ConstraintPackDescriptor save(ConstraintPackDescriptor descriptor, String actor);

    boolean delete(String packId);

    @Override
    default void close() {}
}
