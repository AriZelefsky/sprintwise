package com.sprintwise.config;

import java.nio.file.Path;
import org.springframework.core.convert.converter.Converter;

/**
 * Binds configuration text as an ordinary filesystem path.
 *
 * <p>Without this converter, Spring falls back to its resource-oriented
 * {@code PathEditor}. Inside the embedded servlet container that editor treats
 * {@code ../data/gtfs/mta} as a servlet-context resource and rejects it for
 * climbing above the context root, so {@code mvn spring-boot:run} failed with the
 * documented defaults. Relative paths resolve against the process working
 * directory, exactly like {@link Path#of(String, String...)}.</p>
 *
 * <p>This must be a concrete class rather than a lambda so Spring can read its
 * generic source and target types.</p>
 */
public final class FilesystemPathConverter implements Converter<String, Path> {

    @Override
    public Path convert(String source) {
        return Path.of(source.trim());
    }
}
