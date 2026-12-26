package love.crysh.btrp.integration;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.*;

class ExecutableJarIT {
    @Test
    void packagesTheCatalogWithoutThePrivateResearch() throws IOException {
        String resource = "btrp/translation-options.tsv";
        Path artifact = Path.of(System.getProperty("btrp.artifact"));
        try (var jar = new JarFile(artifact.toFile());
             var catalog = ExecutableJarIT.class.getResourceAsStream("/" + resource)) {
            assertNotNull(catalog);
            assertArrayEquals(catalog.readAllBytes(), read(jar, resource));
            assertFalse(jar.stream().anyMatch(entry -> entry.getName().startsWith("docs/")
                    || entry.getName().contains("BingTranslator-Request-Enums")));
        }
    }

    @Test
    void containsTheUnmodifiedJacksonLicenseAndMergedNotices() throws Exception {
        Path artifact = Path.of(System.getProperty("btrp.artifact"));
        try (var jar = new JarFile(artifact.toFile())) {
            byte[] license = read(jar, "META-INF/LICENSE");
            for (Class<?> type : List.of(JsonProperty.class, JsonFactory.class, ObjectMapper.class)) {
                Path dependency = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
                assertNotEquals(artifact.toRealPath(), dependency.toRealPath());
                try (var original = new JarFile(dependency.toFile())) {
                    assertArrayEquals(read(original, "META-INF/LICENSE"), license, type.getName());
                }
            }
            assertTrue(read(jar, "META-INF/NOTICE").length > 0);
            assertEquals("love.crysh.btrp.BtrpApplication",
                    jar.getManifest().getMainAttributes().getValue(Attributes.Name.MAIN_CLASS));
        }
    }

    private static byte[] read(JarFile jar, String path) throws IOException {
        var entry = jar.getJarEntry(path);
        assertNotNull(entry, () -> jar.getName() + " is missing " + path);
        try (var stream = jar.getInputStream(entry)) {
            return stream.readAllBytes();
        }
    }
}
