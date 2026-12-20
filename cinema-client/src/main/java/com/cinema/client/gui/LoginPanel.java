package com.cinema.client.gui;

import com.cinema.client.config.ClientConfig;
import com.cinema.client.controller.BookingController;
import com.cinema.shared.model.User;
import com.cinema.shared.protocol.DiscoveryProtocol;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.List;

/** Màn hình 1: Kết nối Server + Đăng nhập / Đăng ký. */
public class LoginPanel extends JPanel {

    private final MainFrame frame;
    private final ClientConfig config;

    private final JTextField hostField = new JTextField(14);
    private final JTextField portField = new JTextField(6);
    private final JCheckBox tlsCheck = new JCheckBox("Mã hóa TLS");
    private final JButton discoverButton = new JButton("Tìm Server trong LAN (UDP)");
    private final JButton connectButton = UiUtils.button("Kết nối", UiUtils.SEAT_SELECTED);
    private final JLabel statusLabel = new JLabel("Chưa kết nối");

    private final JTextField loginEmail = new JTextField(22);
    private final JPasswordField loginPassword = new JPasswordField(22);
    private final JButton loginButton = UiUtils.button("Đăng nhập", UiUtils.SUCCESS);
    private final JButton forgotButton = linkButton("Quên mật khẩu?");

    private final JTextField regName = new JTextField(22);
    private final JTextField regEmail = new JTextField(22);
    private final JTextField regPhone = new JTextField(22);
    private final JPasswordField regPassword = new JPasswordField(22);
    private final JButton registerButton = UiUtils.button("Tạo tài khoản", UiUtils.SUCCESS);

    private final JTabbedPane authTabs = new JTabbedPane();

    public LoginPanel(MainFrame frame, ClientConfig config) {
        this.frame = frame;
        this.config = config;

        hostField.setText(config.getServerHost());
        portField.setText(String.valueOf(config.getServerPort()));
        tlsCheck.setSelected(config.isTlsEnabled());

        setLayout(new GridBagLayout()); // đặt khung đăng nhập ở giữa màn hình
        JPanel card = new JPanel(new GridBagLayout());
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(0x4A5060)),
                BorderFactory.createEmptyBorder(24, 32, 24, 32)));

        GridBagConstraints c = gbc();
        JLabel title = new JLabel("ĐẶT VÉ XEM PHIM QUA MẠNG");
        title.setFont(UiUtils.TITLE_FONT);
        c.gridwidth = 2;
        card.add(title, c);

        c.gridy++;
        card.add(UiUtils.header("1. Kết nối Server"), c);
        c.gridy++;
        card.add(buildConnectRow(), c);
        c.gridy++;
        card.add(statusLabel, c);

        c.gridy++;
        c.insets = new Insets(18, 0, 6, 0);
        card.add(UiUtils.header("2. Tài khoản"), c);
        c.insets = new Insets(4, 0, 4, 0);
        c.gridy++;
        authTabs.addTab("Đăng nhập", buildLoginTab());
        authTabs.addTab("Đăng ký", buildRegisterTab());
        card.add(authTabs, c);

        add(card);

        discoverButton.addActionListener(e -> discoverServer());
        connectButton.addActionListener(e -> connect());
        loginButton.addActionListener(e -> login());
        loginPassword.addActionListener(e -> login());
        forgotButton.addActionListener(e -> openForgotPassword());
        registerButton.addActionListener(e -> register());

        setAuthEnabled(false);
    }

    private JComponent buildConnectRow() {
        JPanel row = new JPanel();
        row.add(new JLabel("Host:"));
        row.add(hostField);
        row.add(new JLabel("Port:"));
        row.add(portField);
        row.add(tlsCheck);
        row.add(discoverButton);
        row.add(connectButton);
        return row;
    }

    private JComponent buildLoginTab() {
        JPanel p = UiUtils.padding(new JPanel(new GridBagLayout()), 12);
        GridBagConstraints c = gbc();
        addRow(p, c, "Email:", loginEmail);
        addRow(p, c, "Mật khẩu:", loginPassword);
        c.gridx = 1;
        c.gridy++;
        p.add(loginButton, c);
        c.gridy++;
        p.add(forgotButton, c);
        return p;
    }

    private JComponent buildRegisterTab() {
        JPanel p = UiUtils.padding(new JPanel(new GridBagLayout()), 12);
        GridBagConstraints c = gbc();
        addRow(p, c, "Họ tên:", regName);
        addRow(p, c, "Email:", regEmail);
        addRow(p, c, "Số điện thoại:", regPhone);
        addRow(p, c, "Mật khẩu:", regPassword);
        c.gridx = 1;
        c.gridy++;
        p.add(registerButton, c);
        return p;
    }

    /** Gửi gói UDP broadcast để tìm Server trong mạng LAN, tự điền host/port. */
    private void discoverServer() {
        setStatus("Đang quét mạng LAN...", UiUtils.MUTED);
        discoverButton.setEnabled(false);
        UiUtils.runAsync(this,
                () -> BookingController.discoverLanServers(
                        config.getDiscoveryUdpPort(),
                        config.getDiscoveryTimeoutMs(),
                        config.isDiscoveryIncludeLoopback()),
                (List<DiscoveryProtocol.DiscoveredServer> servers) -> {
                    discoverButton.setEnabled(true);
                    if (servers.isEmpty()) {
                        setStatus("Không tìm thấy Server nào trong LAN", UiUtils.DANGER);
                        return;
                    }
                    DiscoveryProtocol.DiscoveredServer best = servers.get(0); // đã sắp theo độ trễ
                    hostField.setText(best.host());
                    portField.setText(String.valueOf(best.tcpPort()));
                    tlsCheck.setSelected(best.tlsEnabled());
                    setStatus("Tìm thấy " + servers.size() + " Server. Chọn: " + best.host() + ":" + best.tcpPort(),
                            UiUtils.SUCCESS);
                },
                err -> {
                    discoverButton.setEnabled(true);
                    setStatus("Lỗi quét LAN: " + UiUtils.errorText(err), UiUtils.DANGER);
                });
    }

    private void connect() {
        String host = hostField.getText().trim();
        int port;
        try {
            port = Integer.parseInt(portField.getText().trim());
        } catch (NumberFormatException e) {
            setStatus("Port phải là số", UiUtils.DANGER);
            return;
        }
        boolean tls = tlsCheck.isSelected();

        connectButton.setEnabled(false);
        setStatus("Đang kết nối " + host + ":" + port + "...", UiUtils.MUTED);
        UiUtils.runAsync(this,
                () -> frame.connect(host, port, tls),
                ctrl -> reset(true, null),
                err -> {
                    connectButton.setEnabled(true);
                    setStatus("Kết nối thất bại: " + UiUtils.errorText(err), UiUtils.DANGER);
                });
    }

    private void login() {
        BookingController ctrl = frame.getController();
        if (ctrl == null) {
            return;
        }
        String email = loginEmail.getText().trim();
        String password = new String(loginPassword.getPassword());
        if (email.isEmpty() || password.isEmpty()) {
            UiUtils.showInfo(this, "Vui lòng nhập email và mật khẩu");
            return;
        }
        loginButton.setEnabled(false);
        frame.call(this, "LOGIN",
                () -> ctrl.login(email, password),
                (User user) -> {
                    loginButton.setEnabled(true);
                    loginPassword.setText("");
                    frame.showBookingScreen(user);
                },
                err -> {
                    loginButton.setEnabled(true);
                    UiUtils.showError(this, err);
                });
    }

    private void openForgotPassword() {
        if (frame.getController() == null) {
            UiUtils.showInfo(this, "Hãy kết nối tới Server trước");
            return;
        }
        new ForgotPasswordDialog(SwingUtilities.getWindowAncestor(this), frame, loginEmail.getText(),
                email -> {
                    loginEmail.setText(email);
                    loginPassword.setText("");
                    loginPassword.requestFocusInWindow();
                }).setVisible(true);
    }

    private void register() {
        BookingController ctrl = frame.getController();
        if (ctrl == null) {
            return;
        }
        String name = regName.getText().trim();
        String email = regEmail.getText().trim();
        String phone = regPhone.getText().trim();
        String password = new String(regPassword.getPassword());
        if (name.isEmpty() || email.isEmpty() || phone.isEmpty() || password.isEmpty()) {
            UiUtils.showInfo(this, "Vui lòng nhập đầy đủ thông tin");
            return;
        }
        registerButton.setEnabled(false);
        frame.call(this, "REGISTER",
                () -> ctrl.register(name, email, phone, password),
                (User user) -> {
                    registerButton.setEnabled(true);
                    regPassword.setText("");
                    frame.showBookingScreen(user);
                },
                err -> {
                    registerButton.setEnabled(true);
                    UiUtils.showError(this, err);
                });
    }

    /** Cập nhật màn hình theo trạng thái kết nối; {@code message} (nếu có) hiện dưới dạng thông báo. */
    public void reset(boolean connected, String message) {
        connectButton.setEnabled(!connected);
        hostField.setEnabled(!connected);
        portField.setEnabled(!connected);
        tlsCheck.setEnabled(!connected);
        discoverButton.setEnabled(!connected);
        setAuthEnabled(connected);

        BookingController ctrl = frame.getController();
        if (connected && ctrl != null) {
            setStatus("Đã kết nối | ClientId = " + ctrl.getClientId()
                    + " | TLS = " + (ctrl.isTlsEnabled() ? "BẬT" : "TẮT"), UiUtils.SUCCESS);
        } else {
            setStatus("Chưa kết nối", UiUtils.MUTED);
        }
        if (message != null) {
            UiUtils.showInfo(this, message);
        }
    }

    public void setStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
    }

    private void setAuthEnabled(boolean enabled) {
        authTabs.setEnabled(enabled);
        for (JComponent comp : new JComponent[]{loginEmail, loginPassword, loginButton, forgotButton,
                regName, regEmail, regPhone, regPassword, registerButton}) {
            comp.setEnabled(enabled);
        }
    }

    private static JButton linkButton(String text) {
        JButton b = new JButton("<html><u>" + text + "</u></html>");
        b.setBorderPainted(false);
        b.setContentAreaFilled(false);
        b.setFocusPainted(false);
        b.setForeground(UiUtils.SEAT_SELECTED);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setHorizontalAlignment(SwingConstants.LEFT);
        return b;
    }

    private static GridBagConstraints gbc() {
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = 0;
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(4, 0, 4, 0);
        return c;
    }

    private static void addRow(JPanel panel, GridBagConstraints c, String label, JComponent field) {
        c.gridy++;
        c.gridx = 0;
        c.insets = new Insets(4, 0, 4, 10);
        panel.add(new JLabel(label), c);
        c.gridx = 1;
        c.insets = new Insets(4, 0, 4, 0);
        panel.add(field, c);
    }
}
