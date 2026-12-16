package com.example.chatapp.auth.service;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.example.chatapp.auth.entity.OtpPurpose;

class OtpMailConfigurationTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(OtpMailConfiguration.class);

    @Test
    void noQueueWithoutHost() {
        context.run(app -> assertTrue(app.getBeansOfType(OtpService.MailQueue.class).isEmpty()));
    }

    @Test
    void registersQueueWithoutOpeningConnectionAtStartup() {
        context.withPropertyValues("otp.smtp.host=smtp.example.invalid",
                "otp.smtp.username=sender@example.invalid", "otp.smtp.password=test-only")
                .run(app -> assertInstanceOf(OtpMailQueue.class, app.getBean(OtpService.MailQueue.class)));
    }

    @Test
    void formatsBothPurposesWithoutPuttingCodeInSubject() {
        for (var purpose : OtpPurpose.values()) {
            String from = "sender@example.invalid";
            String to = "demo@example.invalid";
            var message = OtpMailConfiguration.message(from, to, purpose, "012345");
            assertEquals(from, message.getFrom());
            assertArrayEquals(new String[]{to}, message.getTo());
            assertFalse(message.getSubject().contains("012345"));
            assertTrue(message.getText().contains("012345"));
            assertTrue(message.getText().contains("5 phút"));
            assertTrue(message.getText().contains(purpose == OtpPurpose.REGISTER
                    ? "xác minh đăng ký" : "đặt lại mật khẩu"));
        }
    }
}
