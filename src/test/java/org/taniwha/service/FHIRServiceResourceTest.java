package org.taniwha.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

class FHIRServiceResourceTest {
    @TempDir
    Path directory;

    @Test
    void archiveBackedFixtureIsReturnedUnchangedWithoutFilesystemResourceAccess() throws Exception {
        String fixture = "{\"Cluster example\":{\"attribute\":\"description\"}}\n";
        Path archive = directory.resolve("fixtures.jar");
        try (var jar = new JarOutputStream(Files.newOutputStream(archive))) {
            jar.putNextEntry(new JarEntry("static/only_clusters_resQ_sk.json"));
            jar.write(fixture.getBytes(StandardCharsets.UTF_8));
            jar.closeEntry();
        }
        var thread = Thread.currentThread();
        var previousLoader = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(new URL[] { archive.toUri().toURL() }, null)) {
            thread.setContextClassLoader(loader);
            var service = new FHIRService();
            assertThat(service.processClusters("{\"input\":\"first\"}")).isEqualTo(fixture);
            assertThat(service.processClusters("different input")).isEqualTo(fixture);
        } finally {
            thread.setContextClassLoader(previousLoader);
        }
    }
}
