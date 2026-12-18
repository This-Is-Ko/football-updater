package com.ko.footballupdater.photo;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;

/**
 * The vision model's check of a square crop: is the main player's head inside it, and if not, which edge cuts it.
 */
public record CropCheckResponse(
        @JsonPropertyDescription("True when the main player's whole head, from the top of the hair to the chin, is inside the image")
        Boolean headInFrame,
        @JsonPropertyDescription("The edge of the image that cuts the main player's head: TOP, BOTTOM, LEFT or RIGHT. NONE when the head is fully inside")
        CropEdge cutEdge
) {

    public enum CropEdge {
        NONE, TOP, BOTTOM, LEFT, RIGHT
    }
}
