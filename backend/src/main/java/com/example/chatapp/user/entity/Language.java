package com.example.chatapp.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "languages")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Language {

    @Id
    @Column(
            name = "code",
            nullable = false,
            length = 35,
            updatable = false
    )
    private String code;

    @Column(
            name = "display_name",
            nullable = false,
            length = 100
    )
    private String displayName;
}