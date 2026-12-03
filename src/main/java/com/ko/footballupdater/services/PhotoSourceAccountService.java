package com.ko.footballupdater.services;

import com.ko.footballupdater.models.PhotoPermission;
import com.ko.footballupdater.models.PhotoSourceAccount;
import com.ko.footballupdater.repositories.PhotoSourceAccountRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Instagram accounts the INSTAGRAM_FEED photo source reads, with their permission level.
 */
@Slf4j
@Service
public class PhotoSourceAccountService {

    private static final Pattern USERNAME = Pattern.compile("[a-z0-9._]{1,30}");

    @Autowired
    private PhotoSourceAccountRepository repository;

    public List<PhotoSourceAccount> getAccounts() {
        return repository.findAllByOrderByUsernameAsc();
    }

    public PhotoSourceAccount addAccount(String username, PhotoPermission permission, Integer teamId, String note) {
        String normalised = normaliseUsername(username);
        if (normalised == null) {
            throw new IllegalArgumentException("Enter a valid Instagram username");
        }
        if (permission == null) {
            throw new IllegalArgumentException("Choose a permission level");
        }
        if (repository.findByUsername(normalised).isPresent()) {
            throw new IllegalArgumentException("@" + normalised + " is already in the list");
        }
        PhotoSourceAccount account = new PhotoSourceAccount(normalised, permission, teamId);
        account.setNote(note != null && !note.isBlank() ? note.trim() : null);
        return repository.save(account);
    }

    public void updateAccount(Long id, PhotoPermission permission, boolean enabled) {
        PhotoSourceAccount account = repository.findById(id).orElseThrow(() -> new IllegalArgumentException("Account not found"));
        if (permission != null) {
            account.setPermission(permission);
        }
        account.setEnabled(enabled);
        repository.save(account);
    }

    public void deleteAccount(Long id) {
        repository.deleteById(id);
    }

    /**
     * Mark an account as having given blanket permission, adding it for all players when it isn't listed yet.
     */
    public void allowAlways(String username) {
        String normalised = normaliseUsername(username);
        if (normalised == null) {
            return;
        }
        Optional<PhotoSourceAccount> existing = repository.findByUsername(normalised);
        if (existing.isPresent()) {
            if (existing.get().getPermission() == PhotoPermission.ASK_FIRST) {
                existing.get().setPermission(PhotoPermission.GRANTED);
                repository.save(existing.get());
            }
            return;
        }
        PhotoSourceAccount account = new PhotoSourceAccount(normalised, PhotoPermission.GRANTED, null);
        account.setNote("Added when permission was given on the review page");
        repository.save(account);
    }

    /**
     * Lower case, without @ or a profile URL around it. Null when it isn't a valid username.
     */
    public static String normaliseUsername(String username) {
        if (username == null) {
            return null;
        }
        String value = username.trim().toLowerCase(Locale.ROOT);
        value = value.replaceFirst("^https?://(www\\.)?instagram\\.com/", "");
        value = value.replaceFirst("^@", "");
        value = value.replaceAll("/.*$", "");
        return USERNAME.matcher(value).matches() ? value : null;
    }
}
