package com.sprintwise.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sprintwise.service.TransitFeedCatalog;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Regression test for the documented {@code mvn spring-boot:run} startup failure.
 *
 * <p>Inside a servlet application context, Spring's default {@code String -> Path}
 * conversion interprets the text as a servlet-context resource and rejects any path
 * that climbs above the context root, such as the default {@code ../data/gtfs/mta}.
 * Feed paths are ordinary filesystem paths relative to the working directory.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RelativeFeedPathBindingTest {

    /** Surefire runs from {@code backend/}, so this deliberately climbs out and back in. */
    private static final String RELATIVE_FIXTURE =
        "../backend/src/test/resources/fixtures/synthetic-gtfs";

    @Autowired
    private TransitFeedCatalog catalog;

    @DynamicPropertySource
    static void relativeFeedPath(DynamicPropertyRegistry registry) {
        registry.add("sprintwise.gtfs.feeds[0].id", () -> "mta");
        registry.add("sprintwise.gtfs.feeds[0].path", () -> RELATIVE_FIXTURE);
        registry.add("sprintwise.gtfs.feeds[0].enabled", () -> "true");
        registry.add("sprintwise.gtfs.feeds[1].id", () -> "lirr");
        registry.add("sprintwise.gtfs.feeds[1].enabled", () -> "false");
        registry.add("sprintwise.walking.enabled", () -> "false");
    }

    @Test
    void bindsParentRelativeFeedPathsAsFilesystemPaths() {
        var entry = catalog.entry("mta");
        assertTrue(entry.isAvailable(), () -> entry.failure().orElseThrow().getMessage());
        assertEquals(
            Path.of(RELATIVE_FIXTURE).toAbsolutePath().normalize(),
            entry.source()
        );
    }
}
