package org.taniwha.tools;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.taniwha.dto.FieldMetadataDTO;
import org.taniwha.dto.OntologyTermDTO;
import org.taniwha.service.RDFService;
import org.taniwha.service.DependencyServiceException;
import org.taniwha.service.SystemService;
import org.taniwha.tools.dto.TerminologyToolRequests.ClassFields;
import org.taniwha.tools.dto.TerminologyToolRequests.Search;

import java.util.List;

@Component
public class TerminologyTools implements ToolProvider {
    private final RDFService terminology;
    private final ToolAccess access;
    private final SystemService system;

    public TerminologyTools(RDFService terminology, ToolAccess access, SystemService system) {
        this.terminology = terminology;
        this.access = access;
        this.system = system;
    }

    @ToolOperation(name = "terminology.search_snomed", description = "Search SNOMED CT concepts.", capability = ToolOperation.Capability.SNOMED)
    public List<OntologyTermDTO> searchSnomed(Authentication caller, Search request) {
        access.requireUser(caller);
        Assert.notNull(request, "Search is required");
        return terminology.getSNOMEDTermSuggestionsStrict(request.query());
    }

    @ToolOperation(name = "ontology.search_classes", description = "Search RDF-builder ontology classes.", capability = ToolOperation.Capability.RDF_BUILDER)
    public List<OntologyTermDTO> searchClasses(Authentication caller, Search request) {
        access.requireUser(caller);
        Assert.notNull(request, "Search is required");
        requireOntologyEnabled();
        return terminology.getClassSuggestionsStrict(request.query());
    }

    @ToolOperation(name = "ontology.class_fields", description = "List the fields of an RDF-builder class.", capability = ToolOperation.Capability.RDF_BUILDER)
    public List<FieldMetadataDTO> classFields(Authentication caller, ClassFields request) {
        access.requireUser(caller);
        Assert.notNull(request, "Class type is required");
        requireOntologyEnabled();
        return terminology.getClassFieldsStrict(request.type());
    }

    private void requireOntologyEnabled() {
        if (!system.getCapabilities().isSemanticIntegration()) {
            throw new DependencyServiceException(DependencyServiceException.Kind.DISABLED);
        }
    }
}
