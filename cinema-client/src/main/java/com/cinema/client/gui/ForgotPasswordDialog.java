package com.cinema.client.gui;

import com.cinema.client.controller.BookingController;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JTextField;
import javax.swing.Timer;
import java.awt.Color;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.Arrays;
import java.util.function.Consumer;

public class ForgotPasswordDialog extends JDialog {

    private static final int RESEND_SECONDS = 60;

    private final MainFrame frame;
    private final Consumer<String> onSuccess;

    private final JTextField emailField = new JTextField(22);
    private final JButton sendOtpButton = UiUtils.button("Gửi mã OTP", UiUtils.SEAT_SELECTED);
    private final JTextField otpField = new JTextField(8);
    private final JPasswordField newPassword = new JPasswordField(22);
    private final JPasswordField confirmPassword = new JPasswordField(22);
    private final JButton resetButton = UiUtils.button("Đặt lại mật khẩu", UiUtils.SUCCESS);
    private final JLabel statusLabel = new JLabel(" ");

    private Timer resendTimer;
    private int resendLeft;

    public ForgotPasswordDialog(Window owner, MainFrame frame, String prefillEmail, Consumer<String> onSuccess) {
        super(owner, "Quên mật khẩu", ModalityType.APPLICATION_MODAL);
        this.frame = frame;
        this.onSuccess = onSuccess;

        emailField.setText(prefillEmail == null ? "" : prefillEmail.trim());
        setStep2Enabled(false);

        JPanel p = UiUtils.padding(new JPanel(new GridBagLayout()), 16);
        GridBagConstraints c = new GridBagConstraints();
        c.gridx = 0;
        c.gridy = 0;
        c.gridwidth = 2;
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.insets = new Insets(4, 0, 4, 0);

        p.add(UiUtils.header("Bước 1. Nhận mã OTP qua email"), c);
        c.gridwidth = 1;
        addRow(p, c, "Email đã đăng ký:", emailField);
        c.gridy++;
        c.gridx = 1;
        p.add(sendOtpButton, c);

        c.gridy++;
        c.gridx = 0;
        c.gridwidth = 2;
        c.insets = new Insets(14, 0, 4, 0);
        p.add(UiUtils.header("Bước 2. Nhập mã OTP và mật khẩu mới"), c);
        c.gridwidth = 1;
        addRow(p, c, "Mã OTP (6 số):", otpField);
        addRow(p, c, "Mật khẩu mới:", newPassword);
        addRow(p, c, "Nhập lại mật khẩu:", confirmPassword);
        c.gridy++;
        c.gridx = 1;
        p.add(resetButton, c);

        c.gridy++;
        c.gridx = 0;
        c.gridwidth = 2;
        c.insets = new Insets(10, 0, 0, 0);
        statusLabel.setForeground(UiUtils.MUTED);
        p.add(statusLabel, c);

        setContentPane(p);
        sendOtpButton.addActionListener(e -> sendOtp());
        emailField.addActionListener(e -> sendOtp());
        resetButton.addActionListener(e -> resetPassword());
        confirmPassword.addActionListener(e -> resetPassword());

        pack();
        setResizable(false);
        setLocationRelativeTo(owner);
    }

    private void sendOtp() {
        BookingController ctrl = frame.getController();
        if (ctrl == null) {
            setStatus("Mất kết nối tới Server, hãy kết nối lại", UiUtils.DANGER);
            return;
        }
        String email = emailField.getText().trim();
        if (email.isEmpty() || !email.contains("@")) {
            setStatus("Vui lòng nhập đúng email đã đăng ký", UiUtils.DANGER);
            return;
        }
        sendOtpButton.setEnabled(false);
        setStatus("Đang gửi yêu cầu...", UiUtils.MUTED);
        frame.call(this, "FORGOT_PASSWORD",
                () -> ctrl.requestPasswordReset(email),
                (String message) -> {
                    setStatus(wrap(message), UiUtils.SUCCESS);
                    emailField.setEditable(false);
                    setStep2Enabled(true);
                    otpField.requestFocusInWindow();
                    startResendCountdown();
                    pack();
                },
                err -> {
                    sendOtpButton.setEnabled(true);
                    setStatus(wrap(UiUtils.errorText(err)), UiUtils.DANGER);
                    pack();
                });
    }

    private void resetPassword() {
        BookingController ctrl = frame.getController();
        if (ctrl == null) {
            setStatus("Mất kết nối tới Server, hãy kết nối lại", UiUtils.DANGER);
            return;
        }
        String email = emailField.getText().trim();
        String otp = otpField.getText().trim();
        char[] pw = newPassword.getPassword();
        char[] pw2 = confirmPassword.getPassword();
        try {
            if (!otp.matches("\\d{6}")) {
                setStatus("Mã OTP gồm đúng 6 chữ số", UiUtils.DANGER);
                return;
            }
            if (pw.length < 6) {
                setStatus("Mật khẩu mới phải có ít nhất 6 ký tự", UiUtils.DANGER);
                return;
            }
            if (!Arrays.equals(pw, pw2)) {
                setStatus("Hai lần nhập mật khẩu không khớp", UiUtils.DANGER);
                return;
            }
            String password = new String(pw);
            resetButton.setEnabled(false);
            setStatus("Đang đặt lại mật khẩu...", UiUtils.MUTED);
            frame.call(this, "RESET_PASSWORD",
                    () -> ctrl.resetPassword(email, otp, password),
                    (String message) -> {
                        stopResendCountdown();
                        UiUtils.showInfo(this, message);
                        dispose();
                        if (onSuccess != null) {
                            onSuccess.accept(email);
                        }
                    },
                    err -> {
                        resetButton.setEnabled(true);
                        otpField.selectAll();
                        setStatus(wrap(UiUtils.errorText(err)), UiUtils.DANGER);
                        pack();
                    });
        } finally {
            Arrays.fill(pw, '\0');
            Arrays.fill(pw2, '\0');
        }
    }

    private void startResendCountdown() {
        stopResendCountdown();
        resendLeft = RESEND_SECONDS;
        sendOtpButton.setText("Gửi lại mã (" + resendLeft + "s)");
        resendTimer = new Timer(1000, e -> {
            resendLeft--;
            if (resendLeft <= 0) {
                stopResendCountdown();
                sendOtpButton.setText("Gửi lại mã OTP");
                sendOtpButton.setEnabled(true);
                emailField.setEditable(true);
            } else {
                sendOtpButton.setText("Gửi lại mã (" + resendLeft + "s)");
            }
        });
        resendTimer.start();
    }

    private void stopResendCountdown() {
        if (resendTimer != null) {
            resendTimer.stop();
            resendTimer = null;
        }
    }

    @Override
    public void dispose() {
        stopResendCountdown();
        super.dispose();
    }

    private void setStep2Enabled(boolean enabled) {
        for (JComponent comp : new JComponent[]{otpField, newPassword, confirmPassword, resetButton}) {
            comp.setEnabled(enabled);
        }
    }

    private static String wrap(String text) {
        String safe = text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        return "<html><body style='width:300px'>" + safe + "</body></html>";
    }

    private void setStatus(String text, Color color) {
        statusLabel.setText(text);
        statusLabel.setForeground(color);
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
