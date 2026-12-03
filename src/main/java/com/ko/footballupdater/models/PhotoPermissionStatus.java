package com.ko.footballupdater.models;

/**
 * Permission state of the standout photo on a post. Null when no permission is needed.
 */
public enum PhotoPermissionStatus {
    /**
     * The photo owner has to be asked before the post can be approved.
     */
    PENDING,
    /**
     * The reviewer marked that the owner said yes.
     */
    GRANTED
}
