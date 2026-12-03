package com.ko.footballupdater.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.util.Date;

/**
 * An Instagram account the INSTAGRAM_FEED photo source reads match photos from.
 */
@Getter
@Setter
@Entity
@Table(name = "photo_source_accounts")
public class PhotoSourceAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * Instagram username without the @.
     */
    @Column(name = "username", nullable = false, length = 64, unique = true)
    private String username;

    @Enumerated(EnumType.STRING)
    @Column(name = "permission", nullable = false, length = 16)
    private PhotoPermission permission;

    /**
     * Only checked for players of this team. Null for accounts that cover every player, like the national team
     * or a photographer.
     */
    @Column(name = "team_id")
    private Integer teamId;

    @Column(name = "note", length = 500)
    private String note;

    @Column(name = "enabled", nullable = false)
    private boolean enabled = true;

    @Column(name = "created_at", nullable = false)
    private Date createdAt = new Date();

    public PhotoSourceAccount() {
    }

    public PhotoSourceAccount(String username, PhotoPermission permission, Integer teamId) {
        this.username = username;
        this.permission = permission;
        this.teamId = teamId;
    }
}
