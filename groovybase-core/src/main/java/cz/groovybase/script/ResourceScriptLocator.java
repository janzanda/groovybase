package cz.groovybase.script;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;

/**
 * Loads scripts from Spring resource patterns such as {@code classpath*:/groovybase/*.groovy} or
 * {@code file:/etc/app/scripts/*.groovy}.
 *
 * <p>Every resource matched by a pattern must be a valid script; a file that does not follow the
 * naming convention is an error rather than being silently skipped.
 */
public class ResourceScriptLocator implements ScriptLocator {

    private static final Logger log = LoggerFactory.getLogger(ResourceScriptLocator.class);

    private final ResourcePatternResolver resolver;

    private final List<String> locations;

    public ResourceScriptLocator(ResourcePatternResolver resolver, List<String> locations) {
        this.resolver = resolver;
        this.locations = List.copyOf(locations);
    }

    @Override
    public List<MigrationScript> locate() {
        // The same resource can be matched by several patterns; it is still one script.
        Map<String, MigrationScript> byLocation = new LinkedHashMap<>();
        for (String pattern : this.locations) {
            Resource[] resources;
            try {
                resources = this.resolver.getResources(pattern);
            }
            catch (IOException ex) {
                throw new ScriptValidationException("Cannot resolve script location '" + pattern + "'", ex);
            }
            int found = 0;
            for (Resource resource : resources) {
                if (!resource.isReadable()) {
                    continue;
                }
                String location = describe(resource);
                if (!byLocation.containsKey(location)) {
                    byLocation.put(location, read(resource, location));
                }
                found++;
            }
            log.debug("Location '{}' contains {} script(s)", pattern, found);
        }
        return new ArrayList<>(byLocation.values());
    }

    private MigrationScript read(Resource resource, String location) {
        try (InputStream in = resource.getInputStream()) {
            return MigrationScript.of(resource.getFilename(), location, in.readAllBytes());
        }
        catch (IOException ex) {
            throw new ScriptValidationException("Cannot read script " + location, ex);
        }
    }

    private static String describe(Resource resource) {
        try {
            return resource.getURL().toString();
        }
        catch (IOException ex) {
            return resource.getDescription();
        }
    }
}
