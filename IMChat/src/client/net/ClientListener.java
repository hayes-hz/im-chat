package client.net;

import common.Frame;

/**
 * 客户端帧监听器：把「网络层收到的帧」交给界面层处理。
 * <p>
 * <b>为什么要这个接口？</b>
 * 网络层不应该认识 Swing 组件，界面层也不应该自己起线程读 Socket
 * （Swing 组件只能在事件分发线程 EDT 里更新）。用监听器回调把两层解耦：
 * 网络层只负责「收到什么帧」，界面层决定「收到之后怎么显示」。
 * <p>
 * <b>线程注意</b>：回调发生在读线程上，不是 EDT。实现方若要更新界面，
 * 必须用 {@code SwingUtilities.invokeLater} 切回 EDT——这是 Swing 编程的硬性约束，
 * 在非 EDT 线程上改组件会出现「随机闪烁 / 死锁 / 状态丢失」这类极难复现的 bug。
 */
public interface ClientListener {

    /** 收到一个完整帧 */
    void onFrame(Frame frame);

    /** 连接断开（对端关闭或网络异常）；实现方通常用来提示用户并禁用发送 */
    default void onDisconnected(String reason) {
    }

    /** 连接建立成功 */
    default void onConnected() {
    }
}
