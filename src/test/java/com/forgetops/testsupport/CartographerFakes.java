package com.forgetops.testsupport;

import com.forgetops.cartographer.CartographerModel.DiscoveredLocation;
import com.forgetops.cartographer.CartographerModel.LocationProfile;
import com.forgetops.cartographer.DiscoveredLocationRepository;
import com.forgetops.cartographer.LocationSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public final class CartographerFakes {

    private CartographerFakes() {
    }

    /** Tables and files that only exist in memory: name -> (locator -> text), plus their profiles. */
    public static class InMemoryLocationSource implements LocationSource {

        public final Map<String, LocationProfile> profiles = new LinkedHashMap<>();
        public final Map<String, Map<String, String>> contents = new LinkedHashMap<>();

        public void put(LocationProfile profile, Map<String, String> rows) {
            profiles.put(profile.name(), profile);
            contents.put(profile.name(), new LinkedHashMap<>(rows));
        }

        @Override
        public List<LocationProfile> candidates(Set<String> knownLocations) {
            return profiles.values().stream().filter(p -> !knownLocations.contains(p.name())).toList();
        }

        @Override
        public Map<String, String> contents(String locationName) {
            return contents.getOrDefault(locationName, Map.of());
        }
    }

    public static class InMemoryDiscoveredLocations extends DiscoveredLocationRepository {

        private final Map<String, DiscoveredLocation> byName = new LinkedHashMap<>();

        public InMemoryDiscoveredLocations() {
            super(null);
        }

        @Override
        public void save(DiscoveredLocation d) {
            byName.put(d.name(), d);
        }

        @Override
        public List<DiscoveredLocation> findAll() {
            return new ArrayList<>(byName.values());
        }

        @Override
        public List<DiscoveredLocation> findPersonal() {
            return byName.values().stream().filter(DiscoveredLocation::personal).toList();
        }

        @Override
        public Optional<DiscoveredLocation> find(String name) {
            return Optional.ofNullable(byName.get(name));
        }
    }
}
