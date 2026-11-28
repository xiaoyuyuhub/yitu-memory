package com.yitu.common.mybatis;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedTypes;

/**
 * 把应用 UUID 映射为 PostgreSQL UUID。
 * 原生类型保持索引比较语义，
 * 查询无需逐行转换成文本。
 * 此处理器只参与 SQL 绑定与结果读取，
 * 业务层仍可直接使用 UUID。
 *
 * 浏览器把 UUID 当作不透明字符串。
 * Spring MVC 负责把输入转换为 UUID。
 * 领域服务不用重复验证字符串格式。
 * DAO 向 PostgreSQL 绑定 JDBC 对象。
 * 主键和外键共用同一个类型处理器。
 * 按列名和按序号读取遵循相同规则。
 * 映射层不负责判断值是否属于用户。
 * 数据归属来自每条查询的 owner 条件。
 */
@MappedTypes(UUID.class)
public class UuidTypeHandler extends BaseTypeHandler<UUID> {
    /**
     * 驱动按 UUID 对象传递参数，
     * 避免 varchar 与 uuid 运算符不匹配。
     */
    @Override
    public void setNonNullParameter(PreparedStatement statement, int index, UUID id, JdbcType type)
            throws SQLException {
        statement.setObject(index, id);
    }

    /**
     * 使用 SQL 别名取值时，
     * 保留可空关联的 null。
     */
    @Override
    public UUID getNullableResult(ResultSet rows, String column) throws SQLException {
        return rows.getObject(column, UUID.class);
    }

    /** 按列序号构造记录时使用同一类型。 */
    @Override
    public UUID getNullableResult(ResultSet rows, int index) throws SQLException {
        return rows.getObject(index, UUID.class);
    }

    /** 保持 MyBatis 对可调用语句的标准类型处理契约。 */
    @Override
    public UUID getNullableResult(CallableStatement statement, int index) throws SQLException {
        return statement.getObject(index, UUID.class);
    }
}
