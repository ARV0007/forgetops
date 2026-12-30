package com.forgetops.cartographer;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/** Day 23: canary/privacy-map.json is the one list of all tables; the Cartographer's own list must agree with it. */
class PrivacyMapTest {

    @Test
    void theCartographerKnowsWhichTablesBelongToForgetOps() throws Exception {
        JsonNode tables = JsonMapper.builder().build().readTree(Files.readString(Path.of("canary/privacy-map.json"))).get("tables");
        Set<String> ours = new TreeSet<>(tables.propertyNames());
        ours.removeIf(name -> name.startsWith("company_"));         // the shop's tables: those it must look at
        assertThat(new TreeSet<>(CompanyDataSources.FORGETOPS_TABLES)).isEqualTo(ours);
    }
}
