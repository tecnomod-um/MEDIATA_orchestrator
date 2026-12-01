package org.taniwha.service;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

@Service
public class FHIRService {

    // Demonstration only: the existing endpoint ignores input and returns a fixed fixture.
    public String processClusters(String jsonText) throws IOException {
        ClassPathResource resource = new ClassPathResource("static/only_clusters_resQ_sk.json");
        try (InputStream input = resource.getInputStream()) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
