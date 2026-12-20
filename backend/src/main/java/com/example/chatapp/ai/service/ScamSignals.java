package com.example.chatapp.ai.service;

import static com.example.chatapp.ai.service.AiText.*;

import com.example.chatapp.ai.dto.AiDto.Safety;
import java.util.EnumSet;
import java.util.List;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** No network access. A model may add evidence categories but cannot lower the local warning. */
enum ScamSignals {
    CREDENTIAL("Mã xác thực hoặc thông tin đăng nhập", "Verification code or sign-in details",
            "\\b(otp|password|passcode|pin|cvv|mật khẩu|mat khau|mã xác thực|mã đăng nhập|verification code)\\b"),
    MONEY("Đề nghị chuyển tiền hoặc thanh toán", "Transfer or payment request",
            "chuyển (khoản|tiền)|chuyen (khoan|tien)|nạp tiền|phí nhận|đặt cọc|wire money|send money|gift cards?|bank transfer|pay now"),
    URGENCY("Thúc ép hành động ngay", "Time pressure",
            "khẩn cấp|ngay lập tức|trong \\d+ phút|gấp|hết hạn|khóa tài khoản|urgent|act now|immediately|within \\d+ minutes|account suspended"),
    IMPERSONATION("Tự nhận đại diện tổ chức", "Claims to represent an institution",
            "ngân hàng|công an|cơ quan thuế|tòa án|bộ công an|your bank|police|tax office|bank security"),
    SUPPORT("Yêu cầu hỗ trợ hoặc truy cập thiết bị", "Support or remote access request",
            "hỗ trợ kỹ thuật|chia sẻ màn hình|điều khiển từ xa|anydesk|teamviewer|tech support|remote access|share your screen"),
    LINK("Đường dẫn rút gọn, che giấu hoặc bất thường", "Shortened, disguised or unusual link",
            "(?:https?://|www\\.)(?:[^\\s/]{0,160}@|(?:\\d{1,3}\\.){3}\\d{1,3}|[^\\s/]*xn--|bit\\.ly/|tinyurl\\.com/|t\\.co/|is\\.gd/|[^\\s/]+\\.(?:click|zip|top)(?:/|\\b))");

    private final String vi;
    private final String en;
    private final Pattern pattern;

    ScamSignals(String vi, String en, String regex) {
        this.vi = vi;
        this.en = en;
        this.pattern = Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CHARACTER_CLASS);
    }

    static EnumSet<ScamSignals> detect(String text) {
        var signals = EnumSet.noneOf(ScamSignals.class);
        for (var rule : values()) if (rule.pattern.matcher(text).find()) signals.add(rule);
        return signals;
    }

    static EnumSet<ScamSignals> parse(JsonNode body) {
        var result = EnumSet.noneOf(ScamSignals.class);
        for (var entry : array(body, "signals", 0, values().length)) {
            try {
                if (!result.add(valueOf(string(entry, 24)))) throw invalid();
            } catch (IllegalArgumentException badSignal) {
                throw invalid();
            }
        }
        return result;
    }

    static Safety report(String text, EnumSet<ScamSignals> signals, boolean hybrid, boolean english) {
        boolean unknown = signals.isEmpty() && text.codePoints().filter(Character::isLetter).limit(8).count() < 8;
        boolean high = signals.size() >= 3 || (signals.size() >= 2 &&
                (signals.contains(CREDENTIAL) || signals.contains(MONEY) || signals.contains(LINK)));
        String risk = unknown ? "UNKNOWN" : high ? "HIGH" : signals.isEmpty() ? "LOW" : "MEDIUM";
        String explanation = switch (risk) {
            case "UNKNOWN" -> english ? "Too little text to assess." : "Chưa đủ nội dung để đánh giá.";
            case "LOW" -> english ? "No clear warning signs. This does not guarantee safety."
                    : "Chưa thấy dấu hiệu rõ ràng. Kết quả này không bảo đảm an toàn.";
            default -> english ? "These signals call for caution. They are not proof of a scam."
                    : "Có dấu hiệu cần thận trọng. Chưa thể kết luận đây là lừa đảo.";
        };
        return new Safety(risk, signals.stream().map(s -> english ? s.en : s.vi).toList(), explanation,
                english ? List.of("Never share passwords or verification codes.", "Verify requests through an official channel.")
                        : List.of("Không cung cấp mật khẩu hoặc OTP.", "Xác minh yêu cầu qua kênh chính thức."),
                hybrid ? "HYBRID" : "LOCAL");
    }
}
