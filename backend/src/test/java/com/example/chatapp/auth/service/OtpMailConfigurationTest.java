package com.example.chatapp.auth.service;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import com.example.chatapp.auth.entity.OtpPurpose;

class OtpMailConfigurationTest {
    @Test
    void retriesAfterLocalServerDoesNotSendSmtpGreeting() throws Exception {
        var loopback = java.net.InetAddress.getByName("127.0.0.1");
        try (var server = new java.net.ServerSocket(0, 2, loopback);
             var queue = new OtpMailConfiguration().otpMailQueue("127.0.0.1", server.getLocalPort(),
                     "demo@example.invalid", "test-only", "demo@example.invalid", 1, 1)) {
            server.setSoTimeout(15000);
            queue.enqueue("recipient@example.invalid", OtpPurpose.REGISTER, "012345");
            try (var first = server.accept()) {
                long start = System.nanoTime();
                // Keep the first connection open and silent while waiting for the retry.
                try (var retry = server.accept()) {
                    assertTrue(retry.isConnected());
                    assertTrue(System.nanoTime() - start >= java.util.concurrent.TimeUnit.SECONDS.toNanos(4));
                }
            }
        }
    }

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
    void formatsBothPurposesWithoutPuttingCodeInSubject() throws Exception {
        var sender = new JavaMailSenderImpl();
        for (var purpose : OtpPurpose.values()) {
            String from = "sender@example.invalid";
            String to = "demo@example.invalid";
            var mime = OtpMailConfiguration.message(sender, from, to, purpose, "012345");
            String expectedAction = purpose == OtpPurpose.REGISTER ? "xác minh đăng ký" : "đặt lại mật khẩu";
            assertEquals("QALL <" + from + ">", mime.getFrom()[0].toString());
            assertEquals(to, mime.getAllRecipients()[0].toString());
            assertEquals("QALL | Mã " + expectedAction, mime.getSubject());
            assertFalse(mime.getSubject().contains("012345"));

            String plain = OtpMailConfiguration.plainText(purpose, "012345");
            assertTrue(plain.contains("QALL"));
            assertTrue(plain.contains("012345"));
            assertTrue(plain.contains("5 phút"));
            assertTrue(plain.contains(expectedAction));

            String html = OtpMailConfiguration.html(to, purpose, "012345");
            assertTrue(html.contains("QALL"));
            assertTrue(html.contains(to));
            assertTrue(html.contains("012345"));
            assertTrue(html.contains("5 phút"));
            assertTrue(html.contains(expectedAction));
        }
    }

    @Test
    void escapesHtmlInRecipientEmail() {
        String html = OtpMailConfiguration.html("user+<script>@example.invalid", OtpPurpose.REGISTER, "012345");
        assertFalse(html.contains("<script>"));
        assertTrue(html.contains("&lt;script&gt;"));
    }
}
