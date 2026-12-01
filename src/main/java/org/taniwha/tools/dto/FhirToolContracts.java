package org.taniwha.tools.dto;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public final class FhirToolContracts {
    private FhirToolContracts() { }

    public record ExampleClustersQuery() { }

    public enum ResultKind { EXAMPLE_FIXTURE }

    public record ExampleClustersResult(boolean isExample, ResultKind kind, String source, String limitation,
                                        Map<String, Map<String, String>> clusters) {
        public ExampleClustersResult {
            var copy = new LinkedHashMap<String, Map<String, String>>();
            clusters.forEach((name, attributes) -> copy.put(name,
                    Collections.unmodifiableMap(new LinkedHashMap<>(attributes))));
            clusters = Collections.unmodifiableMap(copy);
        }
    }
}
