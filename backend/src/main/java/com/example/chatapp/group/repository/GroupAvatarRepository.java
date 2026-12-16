package com.example.chatapp.group.repository;

import com.example.chatapp.group.entity.GroupAvatarFile;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.*;

public interface GroupAvatarRepository extends JpaRepository<GroupAvatarFile, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from GroupAvatarFile f where f.id = :id")
    Optional<GroupAvatarFile> lockById(long id);
}
