package com.ko.footballupdater.unit.utils;

import com.ko.footballupdater.utils.OpenEntityManagerRunner;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class OpenEntityManagerRunnerTest {

    public static EntityManagerFactory mockEntityManagerFactory() {
        EntityManagerFactory factory = mock(EntityManagerFactory.class);
        EntityManager entityManager = mock(EntityManager.class);
        when(factory.createEntityManager()).thenReturn(entityManager);
        when(entityManager.isOpen()).thenReturn(true);
        return factory;
    }

    @Test
    public void run_bindsEntityManagerDuringWorkThenClosesIt() throws Exception {
        EntityManagerFactory factory = mockEntityManagerFactory();
        EntityManager entityManager = factory.createEntityManager();
        OpenEntityManagerRunner runner = new OpenEntityManagerRunner(factory);

        String result = runner.run(() -> {
            EntityManagerHolder holder = (EntityManagerHolder) TransactionSynchronizationManager.getResource(factory);
            assertSame(entityManager, holder.getEntityManager());
            return "ok";
        });

        assertEquals("ok", result);
        assertFalse(TransactionSynchronizationManager.hasResource(factory));
        verify(entityManager).close();
    }

    @Test
    public void run_workThrows_stillUnbindsAndCloses() {
        EntityManagerFactory factory = mockEntityManagerFactory();
        EntityManager entityManager = factory.createEntityManager();
        OpenEntityManagerRunner runner = new OpenEntityManagerRunner(factory);

        assertThrows(IllegalStateException.class, () -> runner.run(() -> {
            throw new IllegalStateException("boom");
        }));

        assertFalse(TransactionSynchronizationManager.hasResource(factory));
        verify(entityManager).close();
    }

    @Test
    public void run_alreadyBound_reusesExisting() throws Exception {
        EntityManagerFactory factory = mockEntityManagerFactory();
        EntityManager existing = mock(EntityManager.class);
        TransactionSynchronizationManager.bindResource(factory, new EntityManagerHolder(existing));
        try {
            new OpenEntityManagerRunner(factory).run(() -> null);
            assertSame(existing, ((EntityManagerHolder) TransactionSynchronizationManager.getResource(factory)).getEntityManager());
            verify(existing, never()).close();
        } finally {
            TransactionSynchronizationManager.unbindResource(factory);
        }
    }
}
