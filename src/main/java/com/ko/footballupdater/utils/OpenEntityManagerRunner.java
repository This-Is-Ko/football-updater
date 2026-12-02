package com.ko.footballupdater.utils;

import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.orm.jpa.EntityManagerFactoryUtils;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Runs work with an EntityManager bound to the current thread, the same way Spring's open-in-view
 * does for web requests. Background threads (dashboard sync, scheduler) need this so lazy
 * collections such as Player.dataSources can load outside a request.
 */
@Component
public class OpenEntityManagerRunner {

    @FunctionalInterface
    public interface Work<T> {
        T run() throws Exception;
    }

    private final EntityManagerFactory entityManagerFactory;

    public OpenEntityManagerRunner(EntityManagerFactory entityManagerFactory) {
        this.entityManagerFactory = entityManagerFactory;
    }

    public <T> T run(Work<T> work) throws Exception {
        if (TransactionSynchronizationManager.hasResource(entityManagerFactory)) {
            // Already inside a request or transaction with an EntityManager
            return work.run();
        }
        EntityManager entityManager = entityManagerFactory.createEntityManager();
        TransactionSynchronizationManager.bindResource(entityManagerFactory, new EntityManagerHolder(entityManager));
        try {
            return work.run();
        } finally {
            TransactionSynchronizationManager.unbindResource(entityManagerFactory);
            EntityManagerFactoryUtils.closeEntityManager(entityManager);
        }
    }
}
