package com.ko.footballupdater.repositories;

import com.ko.footballupdater.models.PhotoSourceAccount;
import org.springframework.data.repository.CrudRepository;

import java.util.List;
import java.util.Optional;

public interface PhotoSourceAccountRepository extends CrudRepository<PhotoSourceAccount, Long> {

    List<PhotoSourceAccount> findByEnabledTrue();

    List<PhotoSourceAccount> findAllByOrderByUsernameAsc();

    Optional<PhotoSourceAccount> findByUsername(String username);
}
