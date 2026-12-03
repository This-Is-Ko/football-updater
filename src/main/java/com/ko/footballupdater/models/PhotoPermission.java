package com.ko.footballupdater.models;

/**
 * Whether photos from an Instagram account can be used without asking.
 */
public enum PhotoPermission {
    /**
     * Club, league and national team accounts. Used automatically with a credit line.
     */
    OFFICIAL,
    /**
     * Photographers or fans who have given blanket permission. Used automatically with a credit line.
     */
    GRANTED,
    /**
     * Ask the owner before posting. The draft can't be approved until permission is marked as given.
     */
    ASK_FIRST
}
