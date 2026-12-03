package org.taniwha.dto;

import lombok.Getter;

import java.util.List;
import java.util.Map;

@Getter
public class MappingSuggestResponseDTO {
    private boolean success;
    private String message;
    private List<Map<String, SuggestedMappingDTO>> hierarchy;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    private List<ColumnInFileDTO> sourceColumns;

    public MappingSuggestResponseDTO(boolean success, String message, List<Map<String, SuggestedMappingDTO>> hierarchy) {
        this(success,message,hierarchy,null);
    }

    public MappingSuggestResponseDTO(boolean success, String message, List<Map<String, SuggestedMappingDTO>> hierarchy,
                                     List<ColumnInFileDTO> sourceColumns) {
        this.success=success; this.message=message; this.hierarchy=hierarchy;
        this.sourceColumns=sourceColumns==null?null:List.copyOf(sourceColumns);
    }
}
