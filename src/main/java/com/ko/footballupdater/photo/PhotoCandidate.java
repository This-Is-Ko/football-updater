package com.ko.footballupdater.photo;

import com.ko.footballupdater.models.PhotoPermission;

import java.util.Date;

/**
 * A photo that might be used as a standout image background.
 *
 * @param licence    free-text licence or credit, as given by the source or the reviewer
 * @param permission whether the owner must be asked first, null when the source doesn't track it
 * @param pageUrl    page the photo was found on (e.g. the Instagram post), for the reviewer
 * @param account    Instagram username of the owner, credited in the caption, null when unknown
 */
public record PhotoCandidate(String url, String sourceName, String licence, String caption, Date takenAt,
                             PhotoPermission permission, String pageUrl, String account) {

    public PhotoCandidate(String url, String sourceName, String licence, String caption, Date takenAt) {
        this(url, sourceName, licence, caption, takenAt, null, null, null);
    }
}
