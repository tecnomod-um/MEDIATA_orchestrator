package org.taniwha.tools.dto;

import jakarta.validation.constraints.Size;
import java.util.List;

public final class PlatformHelpContracts {
    private PlatformHelpContracts() { }
    public enum Topic { AUTO, OVERVIEW, PROJECTS, DISCOVERY, HARMONIZATION, TERMINOLOGY, PROVENANCE, PRIVACY, AGENT_TASKS, OPTIONAL_SERVICES, TROUBLESHOOTING }
    public record Question(Topic topic, @Size(max=500) String question) {
        public Question {
            topic=topic==null?Topic.AUTO:topic;
            question=question==null?"":question.trim();
            if(question.length()>500) throw new IllegalArgumentException("Questions are limited to 500 characters");
        }
    }
    public record Answer(Topic topic, String title, String explanation, List<String> steps,
                         List<String> limitations, List<String> relatedViews, boolean matchedQuestion,
                         boolean semanticIntegrationEnabled, boolean fhirEnabled) {
        public Answer { steps=List.copyOf(steps); limitations=List.copyOf(limitations); relatedViews=List.copyOf(relatedViews); }
    }
}
