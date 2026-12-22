package com.example.chatapp.media.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockMultipartFile;

import com.example.chatapp.common.exception.ApiException;

class ImageValidatorTest {

    private final ImageValidator validator = new ImageValidator();

    @ParameterizedTest
    @CsvSource({
            "jpeg, fake.png, image/png, image/jpeg",
            "png, fake.jpg, image/jpeg, image/png"
    })
    void detectsMimeFromContent(
            String format,
            String name,
            String declaredMime,
            String expectedMime) throws IOException {

        var bytes = new ByteArrayOutputStream();

        var image = new BufferedImage(
                3,
                2,
                BufferedImage.TYPE_INT_RGB);

        assertTrue(ImageIO.write(image, format, bytes));

        var file = new MockMultipartFile(
                "file",
                name,
                declaredMime,
                bytes.toByteArray());

        var info = validator.validate(file);

        assertEquals(expectedMime, info.mimeType());
        assertEquals(3, info.width());
        assertEquals(2, info.height());
    }

    @Test
    void rejectsNonImageDeclaredAsPng() {
        var file = new MockMultipartFile(
                "file",
                "fake.png",
                "image/png",
                new byte[] {1, 2, 3, 4});

        var error = assertThrows(
                ApiException.class,
                () -> validator.validate(file));

        assertEquals(415, error.getStatus().value());
        assertEquals("UNSUPPORTED_MEDIA_TYPE", error.getCode());
    }

    @Test
    void rejectsOversizedImageBeforeOpeningStream() {
        var file = new MockMultipartFile(
                "file",
                new byte[] {1}) {

            @Override
            public long getSize() {
                return 10L * 1024 * 1024 + 1;
            }

            @Override
            public InputStream getInputStream() {
                throw new AssertionError(
                        "Không được mở stream của ảnh quá lớn");
            }
        };

        var error = assertThrows(
                ApiException.class,
                () -> validator.validate(file));

        assertEquals(413, error.getStatus().value());
        assertEquals("FILE_TOO_LARGE", error.getCode());
    }
}