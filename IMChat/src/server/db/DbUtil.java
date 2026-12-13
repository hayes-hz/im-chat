package server.db;

import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * JDBC 结果集读取辅助。
 * <p>
 * 存在的唯一理由是<b>把 {@code null} 挡在 DAO 之外</b>：数据库里的
 * {@code nickname}、{@code last_login}、{@code announcement} 等列都允许为 NULL，
 * 而实体里我们希望它们永远是空串。如果在每个 DAO 里手写 {@code rs.getString(...) == null ? "" : ...}，
 * 十几处重复且容易漏。集中成工具方法后，实体构造代码就是一行一个字段。
 */
final class DbUtil {

    private DbUtil() {
    }

    /** 取字符串，NULL 变空串并去掉首尾空白 */
    static String str(ResultSet rs, String column) throws SQLException {
        String value = rs.getString(column);
        return value == null ? "" : value.trim();
    }

    /** 取字符串，保留原样（聊天正文不该被 trim 掉尾随空格） */
    static String raw(ResultSet rs, String column) throws SQLException {
        String value = rs.getString(column);
        return value == null ? "" : value;
    }

    /** 取 long，NULL 当 0 */
    static long lng(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? 0L : value;
    }

    /** 取 int，NULL 当 0 */
    static int intVal(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? 0 : value;
    }

    /** 取布尔：MySQL 的 TINYINT(1) 用 getBoolean 读最直观 */
    static boolean bool(ResultSet rs, String column) throws SQLException {
        boolean value = rs.getBoolean(column);
        return !rs.wasNull() && value;
    }

    /** 取 DATETIME 并格式化成统一字符串 */
    static String time(ResultSet rs, String column) throws SQLException {
        return common.TimeUtil.format(rs.getTimestamp(column));
    }
}
