package common;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 离线消息队列（内存版）。
 * <p>
 * <b>为什么还要内存队列，数据库不是已经存了？</b>
 * 两者职责不同：数据库里的 {@code tb_message} 是<b>永久记录</b>，用来做历史查询；
 * 这个队列是<b>待投递缓冲</b>，只解决「发送时对方不在线、上线后要立刻补发」这一小段时间差。
 * 上线补发时以数据库为准（{@code is_delivered=0} 的行），本队列用于无数据库模式与
 * 「刚入队还没来得及落库」的极端时序兜底。
 * <p>
 * 并发约束：服务端每个连接一个线程，多个线程可能同时给同一个人投递消息，
 * 因此外层用 {@code ConcurrentHashMap}、内层对每个用户的队列单独加锁，
 * 而不是对整个结构加一把大锁——不同用户之间没有竞争，锁粒度按用户切分能让吞吐更好。
 * <p>
 * <b>为什么要设容量上限？</b>
 * 一个长期不登录的账号如果被反复投递，队列会无限增长直至 OOM。
 * 这里按用户保留最近 {@link #maxPerUser} 条，溢出时丢弃<b>最旧</b>的一条：
 * 聊天场景里「看到最新消息」比「补齐半年前的每条消息」更重要。
 */
public final class OfflineQueue {

    /** 单用户最多保留的离线消息条数 */
    private final int maxPerUser;

    private final Map<String, Deque<Frame>> queues = new ConcurrentHashMap<>();

    /** 累计入队/出队条数，便于自测与运行统计 */
    private long totalEnqueued;
    private long totalDrained;
    private long totalDropped;

    public OfflineQueue() {
        this(500);
    }

    public OfflineQueue(int maxPerUser) {
        this.maxPerUser = maxPerUser <= 0 ? 500 : maxPerUser;
    }

    /**
     * 入队一条发给 {@code user} 的帧。
     *
     * @return true 表示成功入队；false 表示该用户队列已满、最旧一条被丢弃
     */
    public boolean enqueue(String user, Frame frame) {
        if (user == null || frame == null) {
            return false;
        }
        Deque<Frame> queue = queues.computeIfAbsent(user, key -> new ArrayDeque<>());
        boolean dropped = false;
        synchronized (queue) {
            if (queue.size() >= maxPerUser) {
                queue.pollFirst();
                dropped = true;
                totalDropped++;
            }
            queue.addLast(frame);
        }
        totalEnqueued++;
        return !dropped;
    }

    /**
     * 取出并清空某个用户的全部离线消息（上线补发时调用）。
     * <p>
     * 「取出即清空」而不是「读完保留」是刻意的：离线消息只应补发一次，
     * 若保留则用户每次上线都会重复收到，体验上比丢一条更糟。
     */
    public List<Frame> drain(String user) {
        if (user == null) {
            return new ArrayList<>();
        }
        Deque<Frame> queue = queues.get(user);
        if (queue == null) {
            return new ArrayList<>();
        }
        List<Frame> result;
        synchronized (queue) {
            result = new ArrayList<>(queue);
            queue.clear();
        }
        // 取空之后把条目也摘掉：否则「已经没有任何离线消息的用户」会一直留在表里，
        // pendingUsers() 统计出来的待投递用户数永远大于 0，看起来像有消息没发出去
        queues.remove(user, queue);
        totalDrained += result.size();
        return result;
    }

    /** 只看不吃：查询待投递条数（界面显示「N 条离线消息」用） */
    public int sizeOf(String user) {
        Deque<Frame> queue = queues.get(user);
        if (queue == null) {
            return 0;
        }
        synchronized (queue) {
            return queue.size();
        }
    }

    /** 待投递的用户数 */
    public int pendingUsers() {
        return queues.size();
    }

    /** 全部待投递条数 */
    public int totalPending() {
        int total = 0;
        for (Deque<Frame> queue : queues.values()) {
            synchronized (queue) {
                total += queue.size();
            }
        }
        return total;
    }

    public boolean isEmpty(String user) {
        return sizeOf(user) == 0;
    }

    /** 用户注销或彻底离线清理时移除其队列 */
    public void remove(String user) {
        queues.remove(user);
    }

    public void clear() {
        queues.clear();
    }

    public int maxPerUser() {
        return maxPerUser;
    }

    public long totalEnqueued() {
        return totalEnqueued;
    }

    public long totalDrained() {
        return totalDrained;
    }

    public long totalDropped() {
        return totalDropped;
    }
}
