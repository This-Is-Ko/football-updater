package com.ko.footballupdater.services;

import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One review action at a time per draft. Approving, using a photo, rejecting and the photo re-scan each load the
 * whole post and save it back, so two at once could undo each other (or put a posted draft back in the queue).
 */
@Component
public class DraftLocks {

    private final Set<Integer> locked = ConcurrentHashMap.newKeySet();

    /**
     * @return false when another action holds the draft
     */
    public boolean tryLock(Integer postId) {
        return locked.add(postId);
    }

    public void unlock(Integer postId) {
        locked.remove(postId);
    }

    public boolean isLocked(Integer postId) {
        return locked.contains(postId);
    }
}
