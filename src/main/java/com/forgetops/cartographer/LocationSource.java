package com.forgetops.cartographer;

import com.forgetops.cartographer.CartographerModel.LocationProfile;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Where the Cartographer can look: the company's tables and data files. Read-only. */
public interface LocationSource {

    /** Every table and file that might hold data, minus the places registered stores already cover. */
    List<LocationProfile> candidates(Set<String> knownLocations);

    /** Every row or line of one place: locator -> text. */
    Map<String, String> contents(String locationName);
}
