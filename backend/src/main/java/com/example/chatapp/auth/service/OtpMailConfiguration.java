package com.example.chatapp.auth.service;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.util.Assert;
import org.springframework.web.util.HtmlUtils;

import com.example.chatapp.auth.entity.OtpPurpose;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "otp.smtp.host")
class OtpMailConfiguration {
    private static final String BRAND = "QALL";

    @Bean(destroyMethod = "close")
    OtpMailQueue otpMailQueue(
            @Value("${otp.smtp.host}") String host,
            @Value("${otp.smtp.port:587}") int port,
            @Value("${otp.smtp.username}") String username,
            @Value("${otp.smtp.password}") String password,
            @Value("${otp.smtp.from:${otp.smtp.username}}") String from,
            @Value("${otp.mail.workers:2}") int workers,
            @Value("${otp.mail.capacity:100}") int capacity) {
        Assert.hasText(host, "OTP SMTP host required");
        Assert.hasText(username, "OTP SMTP username required");
        Assert.hasText(password, "OTP SMTP password required");
        Assert.hasText(from, "OTP sender address required");
        var mail = new JavaMailSenderImpl();
        mail.setDefaultEncoding(StandardCharsets.UTF_8.name());
        mail.setHost(host);
        mail.setPort(port);
        mail.setUsername(username);
        mail.setPassword(password);
        var props = mail.getJavaMailProperties();
        props.setProperty("mail.smtp.auth", "true");
        props.setProperty("mail.smtp.starttls.enable", "true");
        props.setProperty("mail.smtp.starttls.required", "true");
        props.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        props.setProperty("mail.smtp.connectiontimeout", "5000");
        props.setProperty("mail.smtp.timeout", "5000");
        props.setProperty("mail.smtp.writetimeout", "5000");
        return new OtpMailQueue((email, purpose, code) ->
                mail.send(message(mail, from, email, purpose, code)), workers, capacity);
    }

    static MimeMessage message(JavaMailSender sender, String from, String email, OtpPurpose purpose, String code) {
        try {
            MimeMessage mime = sender.createMimeMessage();
            var helper = new MimeMessageHelper(mime, true, StandardCharsets.UTF_8.name());
            helper.setFrom(from, BRAND);
            helper.setTo(email);
            helper.setSubject(subject(purpose));
            helper.setText(plainText(purpose, code), html(email, purpose, code));
            return mime;
        } catch (MessagingException | UnsupportedEncodingException ex) {
            throw new MailPreparationException("Failed to prepare OTP email", ex);
        }
    }

    static String subject(OtpPurpose purpose) {
        return BRAND + " | Mã " + action(purpose);
    }

    static String plainText(OtpPurpose purpose, String code) {
        String action = action(purpose);
        return "Cảm ơn bạn đã sử dụng " + BRAND + ". Mã " + action + " của bạn là " + code
                + ". Mã có hiệu lực 5 phút kể từ khi yêu cầu. Không chia sẻ mã này với bất kỳ ai.";
    }

    static String html(String email, OtpPurpose purpose, String code) {
        String action = action(purpose);
        String safeEmail = HtmlUtils.htmlEscape(email);
        String safeCode = HtmlUtils.htmlEscape(code);
        return """
                <!DOCTYPE html>
                <html lang="vi">
                <head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1.0"></head>
                <body style="margin:0;padding:0;background-color:#F5F6F4;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif;color:#172027;">
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" style="background-color:#F5F6F4;padding:24px 12px;">
                  <tr>
                    <td align="center">
                      <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" style="max-width:540px;background-color:#FFFFFF;border-radius:20px;overflow:hidden;border:1px solid #DDE3E8;">
                        <tr>
                          <td style="background-color:#0B1014;background:linear-gradient(135deg,#0B1014 0%%,#1B2818 60%%,#A3D644 100%%);padding:26px 28px;text-align:center;">
                            <div style="display:inline-block;background-color:#A3D644;color:#0B1014;font-size:20px;font-weight:800;letter-spacing:2px;padding:6px 18px;border-radius:999px;">QALL</div>
                            <div style="margin-top:10px;color:#FFFFFF;font-size:13px;letter-spacing:0.3px;">Gần nhau hơn. Mỗi ngày.</div>
                          </td>
                        </tr>
                        <tr>
                          <td style="padding:28px 28px 24px 28px;">
                            <p style="margin:0 0 16px 0;font-size:20px;font-weight:700;color:#172027;">Kính gửi: <span style="color:#4C6B17;">%s</span></p>
                            <p style="margin:0 0 22px 0;font-size:15px;line-height:1.6;color:#33414B;">
                              Cảm ơn bạn đã lựa chọn sử dụng <strong>QALL</strong>. Để hoàn thành việc <strong>%s</strong>, vui lòng nhập mã xác minh sau:
                            </p>
                            <table role="presentation" cellpadding="0" cellspacing="0" style="margin:0 0 24px 0;">
                              <tr>
                                <td style="background-color:#A3D644;color:#0B1014;font-size:28px;font-weight:800;letter-spacing:6px;padding:14px 36px;border-radius:999px;text-align:center;">
                                  %s
                                </td>
                              </tr>
                            </table>
                            <p style="margin:0 0 18px 0;font-size:15px;font-weight:700;line-height:1.5;color:#172027;">
                              Lưu ý: mã xác minh có hiệu lực 5 phút kể từ khi yêu cầu, không chia sẻ mã này cho bất kỳ ai.
                            </p>
                            <p style="margin:0 0 14px 0;font-size:14px;line-height:1.6;color:#5C6973;">
                              Nếu bạn không thực hiện yêu cầu này, vui lòng bỏ qua email này để đảm bảo an toàn cho tài khoản của bạn.
                            </p>
                            <hr style="border:none;border-top:1px solid #EDF1F4;margin:20px 0 16px 0;">
                            <p style="margin:0;font-size:13px;line-height:1.5;color:#5C6973;">
                              Cảm ơn bạn đã tin tưởng và đồng hành cùng <strong>QALL</strong>.
                            </p>
                          </td>
                        </tr>
                      </table>
                    </td>
                  </tr>
                </table>
                </body>
                </html>
                """.formatted(safeEmail, action, safeCode);
    }

    private static String action(OtpPurpose purpose) {
        return switch (purpose) {
            case REGISTER -> "xác minh đăng ký";
            case RESET_PASSWORD -> "đặt lại mật khẩu";
        };
    }
}
