package com.example.cutdemotwo.contracts.common;

import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

/**
 * 全仓共享只读 Jackson {@link JsonMapper} 单例与常用 {@link TypeReference} 常量。
 * <p>
 * {@link #DEFAULT} 显式关闭 {@code FAIL_ON_NULL_FOR_PRIMITIVES}，以兼容缺失 {@code revision} 等基本字段的历史快照文件。
 * 各实例均为构建后只读单例，线程安全且零运行期重复分配开销。
 */
public final class JsonMapperSupport {
    private JsonMapperSupport() {}

    /** 默认业务/持久化 Mapper：兼容旧快照缺失基本类型字段（如 revision -> 0L）。 */
    public static final JsonMapper DEFAULT = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    /** 美化缩进输出 Mapper（如 MCP 客户端配置文件渲染）。 */
    public static final JsonMapper PRETTY = JsonMapper.builder()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .build();

    /** 严格文件持久化 Mapper：拒绝未知字段与尾部垃圾 Token。 */
    public static final JsonMapper STRICT_PERSISTENCE = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    /** 严格接口 Mapper（拒绝 null 基本字段、未知字段、尾部 Token 与浮点转整数）。 */
    public static final JsonMapper STRICT_NO_FLOAT_TO_INT = JsonMapper.builder()
            .enable(
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES
            )
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .build();

    /** 报工宽松字段接口 Mapper：忽略未知字段但拒绝尾部 Token 与浮点转整数。 */
    public static final JsonMapper STRICT_REPORT = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT, DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    /** 严格质检复检接口 Mapper：额外强制非空基本类型、必需构造器参数及禁用标量强转。 */
    public static final JsonMapper STRICT_QUALITY = JsonMapper.builder()
            .enable(
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES
            )
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    /** 严格 HTTP API 契约 Mapper：禁止未知字段、尾部 Token、null 基本类型、重复键、浮点转整数及标量强转。 */
    public static final JsonMapper STRICT_API = JsonMapper.builder()
            .enable(
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES
            )
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    /** 严格盘点/移库 API Mapper：在 {@link #STRICT_API} 基础上额外启用 {@code FAIL_ON_MISSING_CREATOR_PROPERTIES}。 */
    public static final JsonMapper STRICT_API_MISSING_CREATOR = JsonMapper.builder()
            .enable(
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES
            )
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    public static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    public static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};
}
