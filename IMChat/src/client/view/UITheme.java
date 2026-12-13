package client.view;

import javax.swing.BorderFactory;
import javax.swing.UIManager;
import javax.swing.border.Border;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Font;

/**
 * 界面外观与字体：整个客户端的视觉「单一来源」。
 * <p>
 * <b>为什么要统一字体？</b>
 * Java Swing 的默认字体在中文 Windows 上渲染中文会偏小、偏细（默认是 Dialog 12pt），
 * 而且不同组件用的字体族可能不一致，界面看起来「拼凑感」很强。
 * 这里统一改成「微软雅黑 14pt」，并递归应用到所有子组件。
 * <p>
 * <b>为什么用 {@code UIManager.put} 给组件设默认值？</b>
 * 直接遍历设置字体只能在创建后生效，新建的组件又会回到默认字体。
 * 通过 UIManager 的 {@code *Font} 键设置，可以让之后<b>每一个</b>新建的 Swing 组件
 * 自动带上统一字体，配合递归应用兜住已经创建过的组件。
 */
public final class UITheme {

    /** 全局界面字体 */
    public static final Font UI_FONT = new Font("Microsoft YaHei", Font.PLAIN, 14);
    public static final Font TITLE_FONT = UI_FONT.deriveFont(Font.BOLD, 16f);
    public static final Font CHAT_FONT = new Font("Microsoft YaHei", Font.PLAIN, 14);

    /** 主题色：主色用于标题栏与强调文本，浅灰用于分区背景 */
    public static final Color PRIMARY = new Color(0x2D7FF9);
    public static final Color BACKGROUND = new Color(0xF5F6F8);
    public static final Color BORDER = new Color(0xD8DCE3);
    public static final Color ONLINE = new Color(0x2FA84F);
    public static final Color OFFLINE = new Color(0x9AA1AC);
    public static final Color SYSTEM_TEXT = new Color(0x7A8290);

    private UITheme() {
    }

    /** 安装外观：设置系统外观、统一字体、统一控件边距 */
    public static void install() {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception e) {
            // 拿不到系统外观就退回默认（Metal），功能不受影响
            System.out.println("[界面] 使用默认外观：" + e.getMessage());
        }
        String[] fontKeys = {
                "Label.font", "Button.font", "TextField.font", "PasswordField.font",
                "TextArea.font", "TextPane.font", "EditorPane.font", "List.font",
                "ComboBox.font", "CheckBox.font", "RadioButton.font", "Menu.font",
                "MenuItem.font", "MenuBar.font", "Table.font", "TableHeader.font",
                "TabbedPane.font", "OptionPane.messageFont", "OptionPane.buttonFont", "TitledBorder.font"
        };
        for (String key : fontKeys) {
            UIManager.put(key, UI_FONT);
        }
    }

    /** 递归把字体应用到容器下的所有组件 */
    public static void applyFont(Component component) {
        if (component == null) {
            return;
        }
        component.setFont(UI_FONT);
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                applyFont(child);
            }
        }
    }

    /** 统一的分区边框（标题式），界面各处一致 */
    public static Border titledBorder(String title) {
        return BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(BORDER),
                BorderFactory.createTitledBorder(title));
    }

    /** 带内边距的空边框 */
    public static Border padding(int top, int left, int bottom, int right) {
        return BorderFactory.createEmptyBorder(top, left, bottom, right);
    }

    /** 在线状态 → 颜色 */
    public static Color colorOfStatus(String status) {
        return common.UserStatus.visibleAsOnline(status) ? ONLINE : OFFLINE;
    }
}
