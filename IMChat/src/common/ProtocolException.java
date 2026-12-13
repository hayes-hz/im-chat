package common;

/**
 * 协议层异常：出现在「字节流不符合协议约定」的场景。
 * <p>
 * 与普通 IOException 的区别在于语义：它表示<b>对端发来的数据不可解析</b>
 * （魔数错位、长度字段非法、正文超长等），属于不可恢复错误——
 * 此时字节流边界已经丢失，继续读只会读到垃圾，正确做法是断开连接重新握手，
 * 而不是像处理超时那样重试。
 */
public class ProtocolException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public ProtocolException(String message) {
        super(message);
    }
}
