package com.ko.footballupdater.request;


import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
public class UpdatePlayerRequest {

    private List<RequestDataSource> dataSources;
    private ArrayList<String> alternativeNames;
    private ArrayList<String> additionalHashtags;
    private Integer shirtNumber;

    /**
     * e.g. "she/her", "he/him" or "they/them". An empty string clears it, so the account default is used.
     */
    private String pronouns;

}
