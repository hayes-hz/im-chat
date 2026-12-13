package db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/**
 * 数据库连接管理（单例）。
 * <p>
 * <b>核心设计：无数据库时程序必须照常可用。</b>
 * 演示环境不一定装了 MySQL、也不一定把驱动放进了 {@code lib}。如果一上来就抛异常，
 * 服务端会直接起不来，客户端连登录窗口都看不到。因此这里采用「探测 + 降级」：
 * 启动时尝试连一次，连不上就把 {@code available} 置为 false 并打印一行提示，
 * 之后所有 DAO 调用都会走<b>内存兜底实现</b>（见 {@code server.db.MemoryStore}），
 * 界面与网络功能完全不受影响。这样「有没有数据库」从一个硬依赖变成了可选增强。
 * <p>
 * <b>为什么不用连接池？</b>
 * 本系统的数据库访问模型是「每次操作一条短 SQL」，并发压力来自几十个长连接上的
 * 低频消息，热点不在连接建立上。引入连接池会多出配置、归还与关闭逻辑，
 * 收益不成正比。这里每次操作新建连接、用完即关（try-with-resources），
 * 更简单也更不容易出连接泄漏。
 * <p>
 * <b>编译期零依赖</b>：JDBC 驱动由 {@link #initialize()} 用 {@code Class.forName} 反射加载，
 * 因此源码里没有任何 {@code import com.mysql.*}，编译不需要驱动 jar。
 */
public final class DatabaseManager {

    /** 在「有连接」的上下文中执行 SQL，并显式声明失败时的兜底返回值 */
    @FunctionalInterface
    public interface SqlFunction<T> {
        T apply(Connection connection) throws SQLException;
    }

    private static final DatabaseManager INSTANCE = new DatabaseManager();

    private boolean available;
    private String lastError = "";
    private boolean initialized;

    private DatabaseManager() {
    }

    public static DatabaseManager getInstance() {
        return INSTANCE;
    }

    /**
     * 初始化：加载驱动并探测一次连接。
     * <p>
     * 可重复调用，重复调用只探测一次，避免每开一个界面就重连一次。
     */
    public synchronized void initialize() {
        if (initialized) {
            return;
        }
        initialized = true;

        try {
            Class.forName(DbConfig.DRIVER);
        } catch (ClassNotFoundException e) {
            available = false;
            lastError = "未找到 MySQL 驱动，请把 mysql-connector 的 jar 放入 lib/ 目录";
            System.out.println("[数据库] " + lastError + " —— 已进入内存兜底模式");
            return;
        }

        try (Connection connection = openConnection()) {
            available = connection != null && !connection.isClosed();
            if (available) {
                System.out.println("[数据库] 连接成功：" + DbConfig.describe());
            }
        } catch (SQLException e) {
            available = false;
            lastError = e.getMessage();
            System.out.println("[数据库] 连接失败：" + lastError + " —— 已进入内存兜底模式");
        }
    }

    /** 数据库是否可用；不可用时 DAO 会切换到内存实现 */
    public synchronized boolean isAvailable() {
        return available;
    }

    public synchronized String lastError() {
        return lastError;
    }

    /** 手动重新探测（改完 DbConfig 后调用） */
    public synchronized void reconnect() {
        initialized = false;
        initialize();
    }

    public Connection openConnection() throws SQLException {
        return DriverManager.getConnection(DbConfig.jdbcUrl(), DbConfig.user, DbConfig.password);
    }

    /**
     * 在连接上下文中执行操作。
     * <p>
     * 这是 DAO 的唯一入口：不可用时直接返回 {@code fallback}，
     * 出现 SQLException 时打印日志并返回 {@code fallback}。
     * 调用方因此永远不需要写 try/catch，也不会因为一次数据库抖动让业务线程崩溃。
     * <p>
     * 注意：这里<b>不自带事务</b>。需要「要么全成功、要么全回滚」的操作
     * （例如同意好友申请要同时写两条好友关系）必须走 {@link #inTransaction}。
     */
    public <T> T withConnection(SqlFunction<T> action, T fallback) {
        if (!isAvailable()) {
            return fallback;
        }
        try (Connection connection = openConnection()) {
            return action.apply(connection);
        } catch (SQLException e) {
            lastError = e.getMessage();
            System.out.println("[数据库] 操作失败：" + e.getMessage());
            return fallback;
        }
    }

    /**
     * 在单个事务里执行操作：正常结束自动 commit，抛异常自动 rollback。
     * <p>
     * DAO 内部的更新方法都接收外部传入的 Connection、不自己管理事务，
     * 正是为了能被这里组合起来做原子操作。
     *
     * @param action   事务体
     * @param fallback 数据库不可用或事务失败时的返回值
     */
    public <T> T inTransaction(SqlFunction<T> action, T fallback) {
        if (!isAvailable()) {
            return fallback;
        }
        try (Connection connection = openConnection()) {
            connection.setAutoCommit(false);
            try {
                T result = action.apply(connection);
                connection.commit();
                return result;
            } catch (SQLException e) {
                connection.rollback();
                lastError = e.getMessage();
                System.out.println("[数据库] 事务回滚：" + e.getMessage());
                return fallback;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException e) {
            lastError = e.getMessage();
            System.out.println("[数据库] 事务连接失败：" + e.getMessage());
            return fallback;
        }
    }
}
