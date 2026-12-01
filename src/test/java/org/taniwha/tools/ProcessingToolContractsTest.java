package org.taniwha.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.taniwha.tools.dto.ProcessingToolContracts.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class ProcessingToolContractsTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void exposesEveryNodeCleaningFieldWithoutRenamingAcronyms() {
        Set<String> expected = Set.of(("removeDuplicates removeEmptyRows trimWhitespace standardizeDates dateOutputFormat extractDateComponents "
                + "standardizeNumeric numericColumns numericMode removeLeadingZeros roundDecimals decimalPlaces standardizeCsvFormat csvDelimiter decimalSeparator "
                + "standardizeCase caseMode normalizeText removeSpecialCharacters specialCharColumnsPattern removePunctuation removeExtraSpaces removeLineBreaks "
                + "fillMissingValues fillStrategy fillConstantValue fillColumns replaceValues replacementMap stripPrefix prefixToStrip stripSuffix suffixToStrip "
                + "padValues padDirection padLength padCharacter convertDataTypes typeConversionMap extractEmailDomain validateEmails extractURLComponents normalizeURLs "
                + "standardizePhoneNumbers phoneFormat defaultCountryCode fixEncoding removeNonPrintableChars normalizeUnicode unicodeNormalization "
                + "splitColumn columnToSplit splitDelimiter newColumnNames mergeColumns columnsToMerge mergeDelimiter mergedColumnName removeRowsWithPattern rowFilterPattern rowFilterColumn "
                + "keepOnlyNumericRows numericValidationColumns normalizeData normalizeColumns normalizationColumnMode normalizationScope normalizationInvalidValuePolicy normalizationBounds "
                + "standardizeData standardizeColumns binData binColumn binEdges binLabels mergeSimilarValues fuzzyMatchColumns mergeSimilarityAlgorithm mergeSimilarityThreshold "
                + "mergeCaseInsensitive mergeTrimValues mergePreferredValue").split(" "));
        JsonNode json = mapper.valueToTree(new CleaningOptions());
        Set<String> actual = new java.util.HashSet<>();
        json.fieldNames().forEachRemaining(actual::add);
        assertEquals(expected, actual);
    }

    @Test
    void cleaningDefaultsAndAllEnumValuesUseNodeWireSpellings() throws Exception {
        CleaningOptions options = mapper.readValue("{}", CleaningOptions.class);
        assertDoesNotThrow(options::validate);
        JsonNode json = mapper.valueToTree(options);
        assertTrue(json.path("numericMode").isNull());
        assertTrue(json.path("caseMode").isNull());
        assertTrue(json.path("fillStrategy").isNull());
        assertEquals(0,json.path("decimalPlaces").asInt());
        assertFalse(json.path("mergeCaseInsensitive").asBoolean());
        assertFalse(json.path("mergeTrimValues").asBoolean());
        assertEquals("national", json.path("phoneFormat").asText());
        assertEquals("specified", json.path("normalizationColumnMode").asText());
        assertEquals("per_file", json.path("normalizationScope").asText());
        assertEquals("fail", json.path("normalizationInvalidValuePolicy").asText());
        assertEquals(0.85, json.path("mergeSimilarityThreshold").asDouble());
        for (Class<?> type : org.taniwha.tools.dto.ProcessingToolContracts.class.getDeclaredClasses()) {
            if (!type.isEnum()) continue;
            for (Object value : type.getEnumConstants()) {
                String encoded = mapper.writeValueAsString(value);
                assertEquals(value, mapper.readValue(encoded, type));
            }
        }
        assertEquals("\"source-value\"", mapper.writeValueAsString(ResultKind.SOURCE_VALUE));
        assertEquals("\"one-hot\"", mapper.writeValueAsString(MappingType.ONE_HOT));
        assertThrows(Exception.class, () -> mapper.readValue("{\"numericMode\":\"DOUBLE\"}", CleaningOptions.class));
        assertThrows(Exception.class, () -> mapper.readValue("{\"fillStrategy\":\"unknown\"}", CleaningOptions.class));
    }

    @Test
    void csvOptionsPreserveSupportedTabSpellingsAndRejectInvalidSeparators() throws Exception {
        var options=new CleaningOptions(); options.setStandardizeCsvFormat(true);
        for(String delimiter:List.of("TAB","tab","\\t","\t",";",",")) {
            options.setCsvDelimiter(delimiter);
            assertDoesNotThrow(options::validate);
            if(delimiter.equals("\t")) assertEquals("TAB",mapper.valueToTree(options).path("csvDelimiter").asText());
        }
        options.setDecimalSeparator(":");
        assertThrows(IllegalArgumentException.class,options::validate);
        options.setDecimalSeparator("."); options.setCsvDelimiter(" ");
        assertThrows(IllegalArgumentException.class,options::validate);
    }

    @Test
    void validatesConditionalCleaningAndNumericBounds() {
        CleaningOptions options = new CleaningOptions();
        options.setNormalizeData(true);
        assertThrows(IllegalArgumentException.class, options::validate);
        options.setNormalizationColumnMode(NormalizationColumnMode.ALL_NUMERIC);
        assertDoesNotThrow(options::validate);
        options.setMergeSimilarityThreshold(Double.NaN);
        assertThrows(IllegalArgumentException.class, options::validate);
        options.setMergeSimilarityThreshold(0.85);
        options.setBinData(true);
        options.setBinColumn("age");
        options.setBinEdges(List.of(0d, 10d, 10d));
        assertThrows(IllegalArgumentException.class, options::validate);
        options.setBinEdges(List.of(0d, 10d, 20d));
        options.setBinLabels(List.of("young"));
        assertThrows(IllegalArgumentException.class, options::validate);
        options.setBinLabels(List.of("young", "older"));
        assertDoesNotThrow(options::validate);
        assertThrows(IllegalArgumentException.class, () -> new NormalizationBounds(2, 1));
        assertThrows(IllegalArgumentException.class, () -> new NormalizationBounds(0, Double.POSITIVE_INFINITY));
        assertDoesNotThrow(() -> new NormalizationBounds(1, 1));
    }

    @Test
    void beanValidationMatchesDocumentedLimits() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            CleaningOptions options = new CleaningOptions();
            assertTrue(validator.validate(options).isEmpty());
            options.setDecimalPlaces(-1);
            options.setMergeSimilarityThreshold(1.1);
            options.setCsvDelimiter("too long");
            assertEquals(Set.of("decimalPlaces", "mergeSimilarityThreshold", "csvDelimiter"), validator.validate(options).stream()
                    .map(v -> v.getPropertyPath().toString()).collect(Collectors.toSet()));
        }
    }

    @Test
    void mappingRoundTripPreservesDynamicJsonLogicAndSchema() throws Exception {
        String input = """
                {"specVersion":"2.0.0","ruleLanguage":"json-logic",
                 "targetSchema":{"type":"object","properties":{"age":{"type":"number"}},"x-domain":{"anything":[true,null,3]}},
                 "sources":[{"sourceId":"n::elements.csv","nodeId":"n","fileName":"elements.csv"}],
                 "datasetBindings":[{"sourceId":"n::elements.csv","nodeId":"n","elementFileName":"elements.csv","datasets":["data.csv"]}],
                 "mappings":[{"id":"age","targetField":"age","mappingType":"standard","inputs":[{"sourceId":"n::elements.csv","column":"Age"}],
                  "rules":[{"id":"r","logic":{"and":[{">=":[{"var":"n::elements.csv::Age"},0]},{"custom-op":[null,true,"x"]}]},
                            "then":{"kind":"source-value","sourceId":"n::elements.csv","column":"Age"}}]}]}
                """;
        MappingSpec spec = mapper.readValue(input, MappingSpec.class);
        assertDoesNotThrow(spec::validate);
        JsonNode roundTrip = mapper.valueToTree(spec);
        JsonNode original = mapper.readTree(input);
        assertEquals(original.path("targetSchema"), roundTrip.path("targetSchema"));
        assertEquals(original.at("/mappings/0/rules/0/logic"), roundTrip.at("/mappings/0/rules/0/logic"));
        assertEquals("source-value", roundTrip.at("/mappings/0/rules/0/then/kind").asText());
        assertThrows(UnsupportedOperationException.class, () -> spec.sources().clear());
    }

    @Test
    void mappingRejectsMissingStructureAndAcceptsOneHotAndDefaults() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new MappingSpec("1", null, Map.of(), List.of(), null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new RuleResult(ResultKind.SOURCE_VALUE, null, "n", null));
        assertThrows(IllegalArgumentException.class, () -> new MappingSource("n::a", "n", "../a"));
        MappingSpec spec = mapper.readValue("""
                {"targetSchema":{},"sources":[],"mappings":[{"id":"one","mappingType":"one-hot","groupName":"flags","inputs":[],
                "outputs":[{"targetField":"flag","logic":{"==":[1,1]},"trueValue":"1","falseValue":"0"}]}]}
                """, MappingSpec.class);
        assertEquals("2.0.0", spec.specVersion());
        assertEquals(RuleLanguage.JSON_LOGIC, spec.ruleLanguage());
        assertEquals(List.of(), spec.datasetBindings());
        assertEquals(MappingType.ONE_HOT, spec.mappings().get(0).mappingType());
        assertDoesNotThrow(spec::validate);
    }
}
