package org.taniwha.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.taniwha.dto.*;
import org.taniwha.tools.dto.MappingPreparationContracts.*;
import org.taniwha.tools.dto.NodeToolContracts.*;
import java.util.List;
import java.util.Map;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class MappingPreparationToolsTest {
    private final ObjectMapper json=new ObjectMapper();
    private final NodeDatasetTools datasets=mock(NodeDatasetTools.class);
    private final MappingTools mappings=mock(MappingTools.class);
    private final MappingPreparationTools tools=new MappingPreparationTools(datasets,mappings);
    private final ToolCallContext context=ToolCallContext.readOnly(new TestingAuthenticationToken("user","", "ROLE_USER"));
    private Draft request(List<Annotation> annotations) throws Exception {
        return new Draft(new Node("n","p"),List.of("input.csv"),json.readTree("{\"type\":\"object\"}"),annotations);
    }
    @Test void extractsReleasedMetadataAndPreservesExplicitTerminologyWithoutApplyingAnything() throws Exception {
        when(datasets.elements(eq(context),any())).thenReturn(json.readTree("[{\"fileName\":\"input.csv\",\"elements\":[{\"column\":\"Sex\",\"values\":[\"F\",\"M\"]}]}]"));
        var expected=new MappingSuggestResponseDTO(true,"draft",List.of());
        when(mappings.suggest(eq(context.authentication()),any())).thenReturn(expected);
        var result=tools.draft(context,request(List.of(new Annotation("input.csv","Sex","SCT sex",Map.of("F","Female")))));
        assertThat(result.getHierarchy()).isEqualTo(expected.getHierarchy());
        assertThat(result.getSourceColumns()).singleElement().satisfies(source->{
            assertThat(source.getFileName()).isEqualTo("input.csv");
            assertThat(source.getColumn()).isEqualTo("Sex");
            assertThat(source.getTerminology()).isEqualTo("SCT sex");
            assertThat(source.getValues()).containsExactly("F","M");
        });
        var capture=org.mockito.ArgumentCaptor.forClass(MappingSuggestRequestDTO.class);
        verify(mappings).suggest(eq(context.authentication()),capture.capture());
        var column=capture.getValue().getElementFiles().get(0);
        assertThat(column.getNodeId()).isEqualTo("n");
        assertThat(column.getTerminology()).isEqualTo("SCT sex");
        assertThat(column.getValueTerminologies()).containsEntry("F","Female");
        assertThat(column.getValues()).containsExactly("F","M");
        verify(datasets).elements(eq(context),any());
        verifyNoMoreInteractions(datasets,mappings);
    }
    @Test void rejectsUnexpectedFileAndNeverSuggestsFromIt() throws Exception {
        when(datasets.elements(any(),any())).thenReturn(json.readTree("[{\"fileName\":\"other.csv\",\"elements\":[]}]"));
        assertThatThrownBy(()->tools.draft(context,request(List.of()))).isInstanceOf(ToolException.class);
        verifyNoInteractions(mappings);
    }
    @Test void rejectsAnnotationsThatAreNotInReleasedMetadata() throws Exception {
        when(datasets.elements(any(),any())).thenReturn(json.readTree("[{\"fileName\":\"input.csv\",\"elements\":[{\"column\":\"Sex\",\"values\":[\"F\",\"M\"]}]}]"));
        var annotations=List.of(new Annotation("input.csv","Sex",null,Map.of("unknown","x")));
        assertThatThrownBy(()->tools.draft(context,request(annotations))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(mappings);
    }
    @Test void rejectsDuplicateVariablesAndOversizedDomains() throws Exception {
        var data=json.createArrayNode(); var file=data.addObject().put("fileName","input.csv");
        var elements=file.putArray("elements"); var values=elements.addObject().put("column","Age").putArray("values");
        for(int i=0;i<501;i++) values.add("v"+i);
        when(datasets.elements(any(),any())).thenReturn(data);
        assertThatThrownBy(()->tools.draft(context,request(List.of()))).isInstanceOf(ToolException.class);
        values.removeAll(); values.add("a"); elements.add(elements.get(0).deepCopy());
        assertThatThrownBy(()->tools.draft(context,request(List.of()))).isInstanceOf(ToolException.class);
        verifyNoInteractions(mappings);
    }
}
