package com.example.chatapp.media.validation;

import java.io.IOException;
import java.util.Locale;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import com.example.chatapp.common.exception.ApiException;

@Component
public class ImageValidator {
    private static final long MAX_SIZE_BYTES = 10L * 1024 * 1024;
    private static final long MAX_PIXELS = 16_000_000L;

    public record ImageInfo(String mimeTye, int width, int height) {
    }

    public ImageInfo validate(MultipartFile file) {
        if (file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "EMPTY_FILE", "Vui lòng chọn ảnh");
        }
        if (file.getSize() > MAX_SIZE_BYTES) {
            throw new ApiException(HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", "Ảnh không được vượt quá 10 MB");
        }
        try (
                var input = file.getInputStream();
                var imageInput = new MemoryCacheImageInputStream(input);) {
            var readers = ImageIO.getImageReaders(imageInput);
            if (!readers.hasNext()) {
                throw unsupportedImageType();
            }
            var reader = readers.next();
            try {
                reader.setInput(imageInput, true, true);
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                String mimeType = switch (format) {
                    case "jpeg", "jpg" -> "image/jpeg";
                    case "png" -> "image/png";
                    default -> throw unsupportedImageType();
                };
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "IMAGE_DIMENSIONS_EXCEEDED",
                            "Ảnh phải có kích thước hợp lệ và không quá 16 triệu pixel");
                }
                var image = reader.read(0);
                image.flush();
                return new ImageInfo(mimeType, width, height);
            } finally {
                reader.dispose();
            }
        } catch (IOException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "IMAGE_READ_FAILED",
                    "Không thể đọc ảnh. Vui lòng chọn ảnh khác.");
        }
    }

    private static ApiException unsupportedImageType() {
        return new ApiException(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "UNSUPPORTED_MEDIA_TYPE",
                "Định dạng ảnh không được hỗ trợ.");
    }
}
