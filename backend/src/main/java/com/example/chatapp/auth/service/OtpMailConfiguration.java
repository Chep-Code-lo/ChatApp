package com.example.chatapp.auth.service;

import java.nio.charset.StandardCharsets;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.util.Assert;

import com.example.chatapp.auth.entity.OtpPurpose;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "otp.smtp.host")
class OtpMailConfiguration {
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
                mail.send(message(from, email, purpose, code)), workers, capacity);
    }

    static SimpleMailMessage message(String from, String email, OtpPurpose purpose, String code) {
        String action = switch (purpose) {
            case REGISTER -> "xác minh đăng ký";
            case RESET_PASSWORD -> "đặt lại mật khẩu";
        };
        var message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(email);
        message.setSubject("ChatApp | Mã " + action);
        message.setText("Mã " + action + " của bạn là " + code
                + ". Mã có hiệu lực 5 phút kể từ khi yêu cầu. Không chia sẻ mã này với bất kỳ ai.");
        return message;
    }
}
