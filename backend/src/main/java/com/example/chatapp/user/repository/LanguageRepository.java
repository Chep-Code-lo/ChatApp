package com.example.chatapp.user.repository;

import java.util.Collection;
import java.util.List;
import java.util.Set;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.example.chatapp.user.entity.Language;

@Repository
public interface LanguageRepository extends JpaRepository<Language, String> {

    List<Language> findByCodeGreaterThanOrderByCodeAsc(String code, Limit limit);

    @Query("""
            SELECT l.code
            FROM Language l
            WHERE l.code IN :codes
            """)
    Set<String> findExistingCodes(
            @Param("codes") Collection<String> codes
    );
}