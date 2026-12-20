package com.example.chatapp.auth.repository;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.stereotype.Repository;

import com.example.chatapp.auth.entity.UserTotp;

import jakarta.persistence.LockModeType;

@Repository
public interface UserTotpRepository extends JpaRepository<UserTotp, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<UserTotp> findWithLockByUserId(Long userId);
}
