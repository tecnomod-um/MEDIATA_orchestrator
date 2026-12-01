package org.taniwha.tools;

import org.taniwha.service.SystemService;
import org.taniwha.dto.SystemCapabilitiesDTO;
import static org.mockito.Mockito.*;

final class ToolTestSupport {
    private ToolTestSupport() { }
    private static org.springframework.validation.beanvalidation.LocalValidatorFactoryBean createValidator() {
        var validator=new org.springframework.validation.beanvalidation.LocalValidatorFactoryBean();
        validator.afterPropertiesSet();
        return validator;
    }
    static jakarta.validation.Validator validator() { return createValidator(); }
    static ToolAvailability availability() {
        var system=mock(SystemService.class);
        when(system.getCapabilities()).thenReturn(new SystemCapabilitiesDTO(true,true));
        return new ToolAvailability(system);
    }

    static org.taniwha.tools.dto.ProcessingToolContracts.MappingSpec mappingSpec() {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readValue("""
                    {"specVersion":"2.0.0","ruleLanguage":"json-logic","targetSchema":{"type":"object"},
                     "sources":[],"mappings":[{"id":"m1","targetField":"Age","inputs":[],
                      "rules":[{"id":"r1","logic":{"==":[1,1]},"then":{"kind":"constant","value":"1"}}]}]}
                    """, org.taniwha.tools.dto.ProcessingToolContracts.MappingSpec.class);
        } catch (Exception failure) { throw new AssertionError(failure); }
    }
}
