import client.model.ClientState;
import client.model.ConversationTarget;
import client.view.HistoryFrame;
import client.view.GroupFrame;
import client.view.LoginFrame;
import client.view.MainFrame;
import client.view.SearchUserDialog;
import common.ChatGroup;
import common.Friend;
import common.UserStatus;

import javax.swing.SwingUtilities;

/**
 * 界面层冒烟测试（临时脚手架，验证完成后删除）。
 * <p>
 * 只<b>构造</b>各个窗口组件、不调用 {@code setVisible(true)}，因此屏幕上不会出现窗口，
 * 但布局代码、事件注册代码、字体应用代码都会被真正执行一遍——
 * 这是验证 Swing 界面能否正常实例化的最经济方式（不依赖人工点击）。
 */
public class SmokeUi {

    public static void main(String[] args) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            LoginFrame login = new LoginFrame();
            System.out.println("LoginFrame 构造成功：" + login.getTitle());
            login.dispose();

            ClientState state = new ClientState();
            state.bindUser("alice", "爱丽丝", "");
            state.putFriend(new Friend(1, 1, 2, "bob", "同学", "2026-09-02 10:00:00", "鲍勃",
                    UserStatus.ONLINE));
            state.putGroup(new ChatGroup(1, "Java课程设计交流群", 1, "爱丽丝", "公告内容",
                    "2026-09-05 09:00:00", 3));

            MainFrame main = new MainFrame(state);
            System.out.println("MainFrame 构造成功：" + main.describeConversations());
            main.requestInitialData();
            main.openDirectChat("bob");
            main.openGroupChat(1);
            System.out.println("打开两个会话后：" + main.describeConversations()
                    + "，会话数 " + main.openConversationCount());
            main.dispose();

            GroupFrame group = new GroupFrame(state);
            System.out.println("GroupFrame 构造成功：" + group.getTitle());
            group.dispose();

            HistoryFrame history = new HistoryFrame(state);
            System.out.println("HistoryFrame 构造成功：" + history.getTitle());
            history.dispose();

            SearchUserDialog search = new SearchUserDialog(null, state);
            System.out.println("SearchUserDialog 构造成功：" + search.getTitle());
            search.dispose();

            System.out.println("会话目标："
                    + ConversationTarget.ofUser("bob", "鲍勃") + " / "
                    + ConversationTarget.ofGroup(1, "群"));
            System.out.println("界面冒烟测试通过");
        });
        // 让 Swing 有机会回收窗口资源后再退出
        Thread.sleep(300);
        System.exit(0);
    }
}
