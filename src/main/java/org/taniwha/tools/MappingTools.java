package org.taniwha.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.taniwha.dto.*;
import org.taniwha.service.SemanticCdeScoringService;
import org.taniwha.service.jobs.ProgressReporter;
import org.taniwha.service.mapping.MappingService;
import org.taniwha.service.mapping.SimilarColumnsService;

import java.util.List;
import java.util.Objects;

@Component
public class MappingTools implements ToolProvider {
    private final MappingService mappings;
    private final SimilarColumnsService similarColumns;
    private final SemanticCdeScoringService scoring;
    private final ToolAccess access;
    private final ObjectMapper json;

    public MappingTools(MappingService mappings, SimilarColumnsService similarColumns,
                        SemanticCdeScoringService scoring, ToolAccess access, ObjectMapper json) {
        this.mappings = mappings;
        this.similarColumns = similarColumns;
        this.scoring = scoring;
        this.access = access;
        this.json = json;
    }

    @ToolOperation(name = "mappings.suggest", description = "Compute draft mappings from supplied column metadata and optional target schema; never applies mappings.", effect = ToolOperation.Effect.COMPUTE)
    public MappingSuggestResponseDTO suggest(Authentication caller, MappingSuggestRequestDTO request) {
        access.requireUser(caller);
        Assert.notNull(request, "Mapping request is required");
        validateColumns(caller, request.getElementFiles());
        var hierarchy = mappings.suggestMappings(request);
        return new MappingSuggestResponseDTO(true, "Suggestions computed.", hierarchy == null ? List.of() : hierarchy);
    }

    @ToolOperation(name = "columns.rank_similar", description = "Rank at most 250 supplied columns by name and terminology label similarity, not by their values.", effect = ToolOperation.Effect.COMPUTE)
    public List<SimilarColumnScoreDTO> rankSimilar(Authentication caller, SimilarColumnsRequestDTO request) {
        access.requireUser(caller);
        Assert.notNull(request, "Similarity request is required");
        Assert.notNull(request.getAnchor(), "Anchor is required");
        validateColumns(caller, request.getCandidates());
        validateColumns(caller, List.of(request.getAnchor()));
        return similarColumns.rank(request);
    }

    @ToolOperation(name = "semantic_cde.score_candidates", description = "Score supplied registry candidates using dataset field names, with lexical fallback when embeddings are unavailable; does not execute transformations.", effect = ToolOperation.Effect.COMPUTE)
    public List<SemanticCdeCandidateScoreDTO> scoreCandidates(Authentication caller, SemanticCdeScoringRequestDTO request) {
        access.requireUser(caller);
        Assert.notNull(request, "Scoring request is required");
        return scoring.scoreCandidates(request);
    }

    @ToolOperation(name = "mappings.enrich", description = "Synchronously enrich a copy of the supplied draft hierarchy with terminology and descriptions; never saves or applies mappings.", effect = ToolOperation.Effect.COMPUTE)
    public MappingSuggestResponseDTO enrich(Authentication caller, MappingEnrichRequestDTO request) {
        access.requireUser(caller);
        Assert.notNull(request, "Enrichment request is required");
        if (request.getHierarchy() != null && request.getHierarchy().stream().filter(Objects::nonNull)
                .mapToLong(java.util.Map::size).sum() > 250) {
            throw new IllegalArgumentException("Too many mappings");
        }
        // The application service enriches in place; isolate caller-owned drafts.
        MappingEnrichRequestDTO copy = json.convertValue(request, MappingEnrichRequestDTO.class);
        if (copy.getHierarchy() == null || copy.getHierarchy().isEmpty()) {
            return new MappingSuggestResponseDTO(true, "Nothing to enrich.", List.of());
        }
        var hierarchy = mappings.enrichHierarchy(copy.getHierarchy(), copy.getSchema(), ProgressReporter.noop());
        return new MappingSuggestResponseDTO(true, "Enrichment completed.", hierarchy);
    }

    private void validateColumns(Authentication caller, List<ColumnInFileDTO> columns) {
        if (columns == null || columns.size() > 250 || columns.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Supply at most 250 non-null columns");
        }
        for (ColumnInFileDTO column : columns) {
            if (column.getColumn() == null || column.getColumn().isBlank()) {
                throw new IllegalArgumentException("Column name is required");
            }
        }
        columns.stream().map(ColumnInFileDTO::getNodeId)
                .filter(id -> id != null && !id.isBlank()).distinct()
                .forEach(id -> access.requireNode(caller, id));
    }
}
