package com.ko.footballupdater.unit.services;

import com.ko.footballupdater.models.PhotoPermission;
import com.ko.footballupdater.models.PhotoSourceAccount;
import com.ko.footballupdater.repositories.PhotoSourceAccountRepository;
import com.ko.footballupdater.services.PhotoSourceAccountService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class PhotoSourceAccountServiceTest {

    @InjectMocks
    private PhotoSourceAccountService service;

    @Mock
    private PhotoSourceAccountRepository repository;

    @BeforeEach
    public void setup() {
        MockitoAnnotations.openMocks(this);
        when(repository.findByUsername(any())).thenReturn(Optional.empty());
    }

    @Test
    public void normaliseUsername_acceptsHandlesAndProfileUrls() {
        assertEquals("matildas", PhotoSourceAccountService.normaliseUsername(" @Matildas "));
        assertEquals("some.photographer_1", PhotoSourceAccountService.normaliseUsername("https://www.instagram.com/some.photographer_1/"));
        assertNull(PhotoSourceAccountService.normaliseUsername("not a handle"));
        assertNull(PhotoSourceAccountService.normaliseUsername(""));
    }

    @Test
    public void addAccount_duplicate_throws() {
        when(repository.findByUsername("matildas")).thenReturn(Optional.of(new PhotoSourceAccount("matildas", PhotoPermission.OFFICIAL, null)));

        assertThrows(IllegalArgumentException.class, () -> service.addAccount("@matildas", PhotoPermission.OFFICIAL, null, null));
        verify(repository, never()).save(any());
    }

    @Test
    public void allowAlways_upgradesAskFirstAccount() {
        PhotoSourceAccount existing = new PhotoSourceAccount("fan", PhotoPermission.ASK_FIRST, null);
        when(repository.findByUsername("fan")).thenReturn(Optional.of(existing));

        service.allowAlways("@fan");

        assertEquals(PhotoPermission.GRANTED, existing.getPermission());
        verify(repository).save(existing);
    }

    @Test
    public void allowAlways_unknownAccount_addsGrantedForAllPlayers() {
        service.allowAlways("newfan");

        ArgumentCaptor<PhotoSourceAccount> captor = ArgumentCaptor.forClass(PhotoSourceAccount.class);
        verify(repository).save(captor.capture());
        assertEquals("newfan", captor.getValue().getUsername());
        assertEquals(PhotoPermission.GRANTED, captor.getValue().getPermission());
        assertNull(captor.getValue().getTeamId());
    }
}
