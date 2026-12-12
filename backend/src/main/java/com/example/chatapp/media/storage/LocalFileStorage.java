package com.example.chatapp.media.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.config.StorageProperties;

import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
public class LocalFileStorage {
    private final Path root;
    public LocalFileStorage(StorageProperties properties) throws IOException{
        this.root = properties.root().toAbsolutePath().normalize();
        Files.createDirectories(root);
    }
    public String store(MultipartFile file){
        if(file.isEmpty()){
            throw new ApiException(HttpStatus.BAD_REQUEST, "EMPTY_FILE","File tải lên không được rỗng");
        }
        Path destination = null;
        try{
            destination = Files.createTempFile(root, "upload-", ".bin");
            try(InputStream input = file.getInputStream()){
                Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING);
            }
            return destination.getFileName().toString();
        } catch(IOException exception){
            if(destination != null){
                try{
                    Files.deleteIfExists(destination);
                } catch (IOException cleanuException){
                    exception.addSuppressed(cleanuException);
                }
            }
            log.error("Không thể lưu file upload", exception);
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "FILE_STORAGE_ERROR", "Không thể lưu file. Vui lòng thử lại sau.");
        }
    }

    public void deleteIfExists(String storageKey){
        if(storageKey == null || storageKey.isBlank()){return ;}
        if(!storageKey.matches("upload-[a-zA-Z0-9_-]+\\\\.bin")){
            throw new IllegalArgumentException("Storage key không hợp lệ");
        }

        Path target = root.resolve(storageKey).normalize();

        if(!target.startsWith(root)){
            throw new IllegalArgumentException("Đường dẫn không hợp lệ");
        }
        try{ Files.deleteIfExists(target); }
        catch (IOException exception){
            log.error("Không thể xóa file: {}", storageKey, exception);
        }
    }
}
