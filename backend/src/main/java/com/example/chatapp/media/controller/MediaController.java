package com.example.chatapp.media.controller;

import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.media.entity.MediaFile;
import com.example.chatapp.media.repository.AttachmentGallery;
import com.example.chatapp.media.service.MediaService;
import com.example.chatapp.media.storage.LocalFileStorage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class MediaController {
    private final MediaService media;
    private final AttachmentGallery gallery;
    private final LocalFileStorage storage;

    @PostMapping(value = "/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public AttachmentDto upload(@AuthenticationPrincipal CurrentUser user, @RequestParam MultipartFile file,
                                @RequestParam(required = false) MediaFile.Kind kind,
                                @RequestParam(required = false) Long durationMs) {
        return media.upload(user.userId(), file, kind, durationMs);
    }

    @GetMapping("/files/{fileId}")
    public AttachmentDto metadata(@AuthenticationPrincipal CurrentUser user, @PathVariable long fileId) {
        return MediaService.dto(media.readable(user.userId(), fileId));
    }

    @DeleteMapping("/files/{fileId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal CurrentUser user, @PathVariable long fileId) {
        media.delete(user.userId(), fileId);
    }

    @GetMapping("/conversations/{conversationId}/attachments")
    public CursorPage<AttachmentGallery.Item> list(@AuthenticationPrincipal CurrentUser user,
            @PathVariable long conversationId, @RequestParam AttachmentDto.Kind type,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        return gallery.list(user.userId(), conversationId, type, cursor, limit);
    }

    @GetMapping("/files/{fileId}/{part:content|thumbnail}")
    public void stream(@AuthenticationPrincipal CurrentUser user, @PathVariable long fileId,
                       @PathVariable String part, HttpServletRequest request,
                       HttpServletResponse response) throws IOException {
        var file = media.readable(user.userId(), fileId);
        boolean thumbnail = part.equals("thumbnail");
        String key = thumbnail ? file.getThumbnailKey() : file.getStorageKey();
        if (key == null) throw MediaService.notFound();
        try (var channel = FileChannel.open(storage.resolve(key), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long length = channel.size();
            String tag = "\"" + fileId + "-" + part + "-" + length + "\"";
            response.setHeader("Accept-Ranges", "bytes");
            if (tag.equals(request.getHeader("If-None-Match"))) {
                cache(response, tag);
                response.setStatus(304);
                return;
            }
            var headers = Collections.list(request.getHeaders("Range"));
            String range = headers.isEmpty() ? null : String.join(",", headers);
            if (request.getHeader("If-Range") != null && !tag.equals(request.getHeader("If-Range"))) range = null;
            Slice slice;
            try {
                slice = Slice.parse(range, length);
            } catch (IllegalArgumentException ex) {
                response.setHeader("Content-Range", "bytes */" + length);
                throw new ApiException(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE,
                        "RANGE_NOT_SATISFIABLE", "Khoảng byte không hợp lệ.");
            }
            cache(response, tag);
            if (range != null) {
                response.setStatus(206);
                response.setHeader("Content-Range", "bytes " + slice.start + "-" + slice.end + "/" + length);
            }
            response.setContentType(thumbnail ? "image/jpeg" : file.getMimeType());
            if (!thumbnail && file.getKind() == MediaFile.Kind.FILE) {
                response.setHeader("Content-Disposition", ContentDisposition.attachment()
                        .filename(file.getOriginalName(), StandardCharsets.UTF_8).build().toString());
            }
            long remaining = slice.end - slice.start + 1;
            response.setContentLengthLong(remaining);
            channel.position(slice.start);
            if ("HEAD".equals(request.getMethod())) return;
            var buffer = ByteBuffer.allocate(32768);
            var output = response.getOutputStream();
            while (remaining > 0) {
                buffer.clear().limit((int) Math.min(buffer.capacity(), remaining));
                int read = channel.read(buffer);
                if (read < 0) throw new java.io.EOFException();
                output.write(buffer.array(), 0, read);
                remaining -= read;
            }
        } catch (NoSuchFileException ex) {
            throw MediaService.notFound();
        }
    }

    private static void cache(HttpServletResponse response, String etag) {
        response.setHeader("ETag", etag);
        response.setHeader("Cache-Control", "private, max-age=86400");
        response.setHeader("Vary", "Authorization");
    }

    record Slice(long start, long end) {
        static Slice parse(String range, long size) {
            if (range == null) return new Slice(0, size - 1);
            if (!range.matches("(?i)bytes=[0-9]*-[0-9]*") || size == 0) throw new IllegalArgumentException();
            int dash = range.indexOf('-');
            if (dash == 6) {
                long suffix = Long.parseLong(range.substring(7));
                if (suffix == 0) throw new IllegalArgumentException();
                return new Slice(Math.max(0, size - suffix), size - 1);
            }
            long start = Long.parseLong(range.substring(6, dash));
            long end = range.endsWith("-") ? size - 1 : Math.min(size - 1, Long.parseLong(range.substring(dash + 1)));
            if (start > end) throw new IllegalArgumentException();
            return new Slice(start, end);
        }
    }
}
