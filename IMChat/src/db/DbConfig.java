package db;

/**
 * 数据库连接参数。
 * <p>
 * 默认值与课程演示环境一致（本机 MySQL 8.4、端口 3306、root、库名 {@code imchat}）。
 * 口令通过环境变量 {@code MYTHOUGHT_DB_PASSWORD} 注入，不写进仓库。
 * 双击运行前先设置该变量，或换机器时只改这一个文件。
 * <p>
 * <b>JDBC URL 里几个参数不是可有可无的</b>：
 * <ul>
 *   <li>{@code useUnicode=true&characterEncoding=utf8}：昵称、群名、聊天内容都是中文，
 *       少了这两个参数会出现「入库变问号」；</li>
 *   <li>{@code serverTimezone=Asia/Shanghai}：MySQL 8 的驱动强制要求明确时区，
 *       缺了会直接抛 {@code The server time zone value ... is unrecognized}；</li>
 *   <li>{@code useSSL=false}：本地演示没有证书，关掉可以省掉一轮 TLS 握手与告警；</li>
 *   <li>{@code allowPublicKeyRetrieval=true}：MySQL 8 默认用 caching_sha2_password，
 *       首次连接需要取服务端公钥，不放开这个开关会报 {@code Public Key Retrieval is not allowed}。</li>
 * </ul>
 */
public final class DbConfig {

    public static final String HOST = "127.0.0.1";
    public static final int PORT = 3306;
    public static final String DATABASE = "imchat";
    public static final String user = "root";
    /** 口令：取环境变量 MYTHOUGHT_DB_PASSWORD，未设置时为空串并给出提示 */
    public static final String password = System.getenv().getOrDefault("MYTHOUGHT_DB_PASSWORD", "");

    /** 驱动类名：编译期不 import，运行时用 Class.forName 反射加载 */
    public static final String DRIVER = "com.mysql.cj.jdbc.Driver";

    private DbConfig() {
    }

    public static String jdbcUrl() {
        return "jdbc:mysql://" + HOST + ":" + PORT + "/" + DATABASE
                + "?useUnicode=true&characterEncoding=utf8"
                + "&serverTimezone=Asia/Shanghai"
                + "&useSSL=false&allowPublicKeyRetrieval=true";
    }

    /** 不带库名的 URL，建库脚本之外一般用不到，保留给「库不存在」的排查场景 */
    public static String serverUrl() {
        return "jdbc:mysql://" + HOST + ":" + PORT
                + "?useUnicode=true&characterEncoding=utf8"
                + "&serverTimezone=Asia/Shanghai"
                + "&useSSL=false&allowPublicKeyRetrieval=true";
    }

    /** 日志里展示用，隐去口令 */
    public static String describe() {
        return "mysql://" + HOST + ":" + PORT + "/" + DATABASE + " as " + user;
    }
}
