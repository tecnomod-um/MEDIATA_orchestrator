package org.taniwha.tools.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;

import java.util.List;
import java.util.Map;

/** Orchestrator-owned wire models matching the node's processing DTOs. */
public final class ProcessingToolContracts {
    private ProcessingToolContracts() { }

    public enum NumericMode { @JsonProperty("double") DOUBLE, @JsonProperty("int_round") INT_ROUND, @JsonProperty("int_trunc") INT_TRUNC }
    public enum CaseMode { @JsonProperty("upper") UPPER, @JsonProperty("lower") LOWER, @JsonProperty("title") TITLE, @JsonProperty("sentence") SENTENCE }
    public enum FillStrategy { @JsonProperty("mean") MEAN, @JsonProperty("median") MEDIAN, @JsonProperty("mode") MODE, @JsonProperty("constant") CONSTANT, @JsonProperty("forward") FORWARD, @JsonProperty("backward") BACKWARD, @JsonProperty("interpolate") INTERPOLATE }
    public enum PadDirection { @JsonProperty("left") LEFT, @JsonProperty("right") RIGHT }
    public enum DataType { @JsonProperty("string") STRING, @JsonProperty("integer") INTEGER, @JsonProperty("float") FLOAT, @JsonProperty("boolean") BOOLEAN }
    public enum PhoneFormat { @JsonProperty("international") INTERNATIONAL, @JsonProperty("national") NATIONAL, @JsonProperty("e164") E164 }
    public enum UnicodeNormalization { NFC, NFD, NFKC, NFKD }
    public enum NormalizationColumnMode { @JsonProperty("specified") SPECIFIED, @JsonProperty("all_numeric") ALL_NUMERIC }
    public enum NormalizationScope { @JsonProperty("selection") SELECTION, @JsonProperty("per_file") PER_FILE }
    public enum InvalidValuePolicy { @JsonProperty("fail") FAIL, @JsonProperty("keep") KEEP }
    public enum SimilarityAlgorithm { @JsonProperty("levenshtein") LEVENSHTEIN, @JsonProperty("jaro_winkler") JARO_WINKLER, @JsonProperty("cosine") COSINE }
    public enum PreferredValue { @JsonProperty("most_frequent") MOST_FREQUENT, @JsonProperty("shortest") SHORTEST, @JsonProperty("longest") LONGEST, @JsonProperty("first") FIRST, @JsonProperty("alphabetical") ALPHABETICAL }

    @Getter
    @Setter
    @Schema(description = "Node cleaning options. Operations default to disabled. Explicit modes are required when enabling numeric, case or missing-value transformations; other defaults preserve node behavior.")
    public static class CleaningOptions {
        private boolean removeDuplicates;
        private boolean removeEmptyRows;
        private boolean trimWhitespace;
        private boolean standardizeDates;
        @Schema(defaultValue = "YYYY-MM-DD") private String dateOutputFormat = "YYYY-MM-DD";
        private boolean extractDateComponents;
        private boolean standardizeNumeric;
        @Size(max = 10000) private List<@NotBlank String> numericColumns;
        private NumericMode numericMode;
        private boolean removeLeadingZeros;
        private boolean roundDecimals;
        @Min(0) @Max(15) @Schema(defaultValue = "0") private int decimalPlaces;
        private boolean standardizeCsvFormat;
        @Size(min = 1, max = 3) @Pattern(regexp="[^\\s\\p{Cntrl}]|(?i:TAB)|\\\\t") @Schema(defaultValue = ";", description="One non-whitespace character, TAB, or the escaped tab string \\t") private String csvDelimiter = ";";
        @Size(min = 1, max = 1) @Schema(defaultValue = ".", allowableValues={".",","}) private String decimalSeparator = ".";
        private boolean standardizeCase;
        private CaseMode caseMode;
        private boolean normalizeText;
        private boolean removeSpecialCharacters;
        private String specialCharColumnsPattern;
        private boolean removePunctuation;
        private boolean removeExtraSpaces;
        private boolean removeLineBreaks;
        private boolean fillMissingValues;
        private FillStrategy fillStrategy;
        private String fillConstantValue;
        @Size(max = 10000) private List<@NotBlank String> fillColumns;
        private boolean replaceValues;
        private Map<String, String> replacementMap;
        private boolean stripPrefix;
        private String prefixToStrip;
        private boolean stripSuffix;
        private String suffixToStrip;
        private boolean padValues;
        @Schema(defaultValue = "right") private PadDirection padDirection = PadDirection.RIGHT;
        @Min(0) @Max(100000) private int padLength;
        @Size(min = 1, max = 1) @Schema(defaultValue = " ") private String padCharacter = " ";
        private boolean convertDataTypes;
        private Map<@NotBlank String, @NotNull DataType> typeConversionMap;
        private boolean extractEmailDomain;
        private boolean validateEmails;
        private boolean extractURLComponents;
        private boolean normalizeURLs;
        private boolean standardizePhoneNumbers;
        @Schema(defaultValue = "national") private PhoneFormat phoneFormat = PhoneFormat.NATIONAL;
        @Schema(defaultValue = "+1") private String defaultCountryCode = "+1";
        private boolean fixEncoding;
        private boolean removeNonPrintableChars;
        private boolean normalizeUnicode;
        @Schema(defaultValue = "NFC") private UnicodeNormalization unicodeNormalization = UnicodeNormalization.NFC;
        private boolean splitColumn;
        private String columnToSplit;
        @Schema(defaultValue = ",") private String splitDelimiter = ",";
        @Size(max = 10000) private List<@NotBlank String> newColumnNames;
        private boolean mergeColumns;
        @Size(max = 10000) private List<@NotBlank String> columnsToMerge;
        @Schema(defaultValue = " ") private String mergeDelimiter = " ";
        @Schema(defaultValue = "merged_column") private String mergedColumnName = "merged_column";
        private boolean removeRowsWithPattern;
        private String rowFilterPattern;
        private String rowFilterColumn;
        private boolean keepOnlyNumericRows;
        @Size(max = 10000) private List<@NotBlank String> numericValidationColumns;
        private boolean normalizeData;
        @Size(max = 10000) private List<@NotBlank String> normalizeColumns;
        @Schema(defaultValue = "specified") private NormalizationColumnMode normalizationColumnMode = NormalizationColumnMode.SPECIFIED;
        @Schema(defaultValue = "per_file") private NormalizationScope normalizationScope = NormalizationScope.PER_FILE;
        @Schema(defaultValue = "fail") private InvalidValuePolicy normalizationInvalidValuePolicy = InvalidValuePolicy.FAIL;
        @Valid private Map<@NotBlank String, @NotNull NormalizationBounds> normalizationBounds;
        private boolean standardizeData;
        @Size(max = 10000) private List<@NotBlank String> standardizeColumns;
        private boolean binData;
        private String binColumn;
        @Size(max = 10001) private List<@NotNull Double> binEdges;
        @Size(max = 10000) private List<@NotBlank String> binLabels;
        private boolean mergeSimilarValues;
        @Size(max = 10000) private List<@NotBlank String> fuzzyMatchColumns;
        @Schema(defaultValue = "levenshtein") private SimilarityAlgorithm mergeSimilarityAlgorithm = SimilarityAlgorithm.LEVENSHTEIN;
        @DecimalMin("0") @DecimalMax("1") @Schema(defaultValue = "0.85") private double mergeSimilarityThreshold = 0.85;
        @Schema(defaultValue = "false") private boolean mergeCaseInsensitive;
        @Schema(defaultValue = "false") private boolean mergeTrimValues;
        @Schema(defaultValue = "most_frequent") private PreferredValue mergePreferredValue = PreferredValue.MOST_FREQUENT;

        public void setCsvDelimiter(String value) { csvDelimiter = "\t".equals(value) ? "TAB" : value; }

        /** Called by enclosing tool request constructors after Jackson has populated the bean. */
        public void validate() {
            if (decimalPlaces < 0 || decimalPlaces > 15 || padLength < 0 || padLength > 100000)
                throw new IllegalArgumentException("Invalid decimalPlaces or padLength");
            if (!Double.isFinite(mergeSimilarityThreshold) || mergeSimilarityThreshold < 0 || mergeSimilarityThreshold > 1)
                throw new IllegalArgumentException("mergeSimilarityThreshold must be between 0 and 1");
            if (standardizeDates) text(dateOutputFormat, "dateOutputFormat");
            if (standardizeNumeric) present(numericMode, "numericMode");
            if (standardizeCase) present(caseMode, "caseMode");
            if (standardizeCsvFormat) {
                if(csvDelimiter==null || !csvDelimiter.matches("[^\\s\\p{Cntrl}]|(?i:TAB)|\\\\t"))
                    throw new IllegalArgumentException("CSV delimiter must be one character or TAB");
                if(!".".equals(decimalSeparator) && !",".equals(decimalSeparator)) throw new IllegalArgumentException("Decimal separator must be '.' or ','");
            }
            if (fillMissingValues) { present(fillStrategy, "fillStrategy"); if (fillStrategy == FillStrategy.CONSTANT) present(fillConstantValue, "fillConstantValue"); }
            if (replaceValues) nonempty(replacementMap, "replacementMap");
            if (stripPrefix) text(prefixToStrip, "prefixToStrip");
            if (stripSuffix) text(suffixToStrip, "suffixToStrip");
            if (padValues) { present(padDirection, "padDirection"); character(padCharacter, "padCharacter"); if (padLength == 0) throw new IllegalArgumentException("padLength must be positive"); }
            if (convertDataTypes) nonempty(typeConversionMap, "typeConversionMap");
            if (standardizePhoneNumbers) present(phoneFormat, "phoneFormat");
            if (normalizeUnicode) present(unicodeNormalization, "unicodeNormalization");
            if (splitColumn) { text(columnToSplit, "columnToSplit"); text(splitDelimiter, "splitDelimiter"); strings(newColumnNames, "newColumnNames", true); }
            if (mergeColumns) { strings(columnsToMerge, "columnsToMerge", true); text(mergedColumnName, "mergedColumnName"); present(mergeDelimiter, "mergeDelimiter"); }
            if (removeRowsWithPattern) { text(rowFilterColumn, "rowFilterColumn"); text(rowFilterPattern, "rowFilterPattern"); }
            if (normalizeData) {
                present(normalizationColumnMode, "normalizationColumnMode"); present(normalizationScope, "normalizationScope"); present(normalizationInvalidValuePolicy, "normalizationInvalidValuePolicy");
                if (normalizationColumnMode == NormalizationColumnMode.SPECIFIED) strings(normalizeColumns, "normalizeColumns", true);
            }
            if (binData) {
                text(binColumn, "binColumn");
                if (binEdges == null || binEdges.size() < 2 || binEdges.size() > 10001) throw new IllegalArgumentException("Supply 2 to 10001 binEdges");
                double previous = Double.NEGATIVE_INFINITY;
                for (Double edge : binEdges) {
                    if (edge == null || !Double.isFinite(edge) || edge <= previous) throw new IllegalArgumentException("binEdges must be finite and strictly increasing");
                    previous = edge;
                }
                if (binLabels != null && !binLabels.isEmpty() && binLabels.size() != binEdges.size() - 1) throw new IllegalArgumentException("One bin label is required per interval");
            }
            if (mergeSimilarValues) { strings(fuzzyMatchColumns, "fuzzyMatchColumns", true); present(mergeSimilarityAlgorithm, "mergeSimilarityAlgorithm"); present(mergePreferredValue, "mergePreferredValue"); }
            for (List<String> columns : java.util.Arrays.asList(numericColumns, fillColumns, newColumnNames, columnsToMerge, numericValidationColumns, normalizeColumns, standardizeColumns, binLabels, fuzzyMatchColumns))
                strings(columns, "columns/labels", false);
            if (normalizationBounds != null) normalizationBounds.forEach((column, bounds) -> { text(column, "normalizationBounds column"); present(bounds, "normalizationBounds value"); });
            if (typeConversionMap != null) typeConversionMap.forEach((column, type) -> { text(column, "typeConversionMap column"); present(type, "typeConversionMap type"); });
        }
    }

    public record NormalizationBounds(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) double min,
                                      @Schema(requiredMode = Schema.RequiredMode.REQUIRED) double max) {
        public NormalizationBounds {
            if (!Double.isFinite(min) || !Double.isFinite(max) || min > max) throw new IllegalArgumentException("Normalization bounds must be finite and min <= max");
        }
        public void validate() {
            if (!Double.isFinite(min) || !Double.isFinite(max) || min > max) throw new IllegalArgumentException("Normalization bounds must be finite and min <= max");
        }
    }

    public enum RuleLanguage { @JsonProperty("json-logic") JSON_LOGIC }
    public enum MappingType { @JsonProperty("standard") STANDARD, @JsonProperty("one-hot") ONE_HOT }
    public enum ResultKind { @JsonProperty("constant") CONSTANT, @JsonProperty("source-value") SOURCE_VALUE }

    public record MappingSpec(
            @NotBlank @Schema(defaultValue = "2.0.0", allowableValues = "2.0.0", requiredMode = Schema.RequiredMode.REQUIRED) String specVersion,
            @NotNull @Schema(defaultValue = "json-logic", requiredMode = Schema.RequiredMode.REQUIRED) RuleLanguage ruleLanguage,
            @NotNull @Schema(type = "object", description = "Target JSON Schema document. Keywords, property names and nested schema values are intentionally open.", additionalProperties = Schema.AdditionalPropertiesValue.TRUE, requiredMode = Schema.RequiredMode.REQUIRED) Map<String, JsonNode> targetSchema,
            @NotNull @Valid @Size(max = 10000) List<MappingSource> sources,
            @Valid @Size(max = 10000) List<DatasetBinding> datasetBindings,
            @NotEmpty @Valid @Size(min = 1, max = 10000) List<MappingDefinition> mappings) {
        public MappingSpec {
            specVersion = specVersion == null ? "2.0.0" : specVersion;
            if (!specVersion.equals("2.0.0")) throw new IllegalArgumentException("Supported specVersion is 2.0.0");
            ruleLanguage = ruleLanguage == null ? RuleLanguage.JSON_LOGIC : ruleLanguage;
            present(targetSchema, "targetSchema");
            targetSchema = Map.copyOf(targetSchema);
            sources = list(sources, "sources", false);
            datasetBindings = datasetBindings == null ? List.of() : list(datasetBindings, "datasetBindings", false);
            mappings = list(mappings, "mappings", true);
        }
        public void validate() {
            if (!"2.0.0".equals(specVersion)) throw new IllegalArgumentException("Supported specVersion is 2.0.0");
            present(ruleLanguage, "ruleLanguage"); present(targetSchema, "targetSchema");
            sources.forEach(MappingSource::validate);
            datasetBindings.forEach(DatasetBinding::validate);
            if (mappings.isEmpty()) throw new IllegalArgumentException("mappings are required");
            mappings.forEach(MappingDefinition::validate);
        }
    }

    public record MappingSource(@NotBlank String sourceId, @NotBlank String nodeId, @NotBlank @Size(max = 255) String fileName) {
        public MappingSource { text(sourceId, "sourceId"); text(nodeId, "nodeId"); fileName = NodeToolContracts.fileName(fileName); }
        public void validate() { text(sourceId, "sourceId"); text(nodeId, "nodeId"); NodeToolContracts.fileName(fileName); }
    }
    public record DatasetBinding(@NotBlank String sourceId, @NotBlank String nodeId, @NotBlank @Size(max = 255) String elementFileName,
                                 @NotEmpty @Size(min = 1, max = 10000) List<@NotBlank String> datasets) {
        public DatasetBinding { text(sourceId, "sourceId"); text(nodeId, "nodeId"); elementFileName = NodeToolContracts.fileName(elementFileName); datasets = list(datasets, "datasets", true).stream().map(NodeToolContracts::fileName).toList(); }
        public void validate() { text(sourceId, "sourceId"); text(nodeId, "nodeId"); NodeToolContracts.fileName(elementFileName); datasets.forEach(NodeToolContracts::fileName); }
    }
    public record MappingInput(@NotBlank String sourceId, @NotBlank String column) {
        public MappingInput { text(sourceId, "sourceId"); text(column, "column"); }
        public void validate() { text(sourceId, "sourceId"); text(column, "column"); }
    }
    public record MappingMetadata(String terminology, String description) {
        public void validate() { /* Both free-text metadata fields are optional. */ }
    }
    public record MappingDefinition(@NotBlank String id, String targetField, String groupName,
                                    @NotNull @Schema(defaultValue = "standard") MappingType mappingType,
                                    @NotNull @Valid @Size(max = 10000) List<MappingInput> inputs,
                                    @Valid @Size(max = 10000) List<MappingRule> rules,
                                    @Valid @Size(max = 10000) List<OneHotOutput> outputs,
                                    @Valid MappingMetadata metadata, String sourceConfigFile, boolean removeSourceColumns) {
        public MappingDefinition {
            text(id, "id"); mappingType = mappingType == null ? MappingType.STANDARD : mappingType;
            inputs = list(inputs, "inputs", false);
            rules = rules == null ? List.of() : list(rules, "rules", false);
            outputs = outputs == null ? List.of() : list(outputs, "outputs", false);
            if (mappingType == MappingType.STANDARD) { text(targetField, "targetField"); if (rules.isEmpty()) throw new IllegalArgumentException("Standard mappings require rules"); }
            else { text(groupName, "groupName"); if (outputs.isEmpty()) throw new IllegalArgumentException("One-hot mappings require outputs"); }
        }
        public void validate() {
            text(id, "id"); present(mappingType, "mappingType"); inputs.forEach(MappingInput::validate);
            if (mappingType == MappingType.STANDARD) { text(targetField, "targetField"); if (rules.isEmpty()) throw new IllegalArgumentException("Standard mappings require rules"); }
            else { text(groupName, "groupName"); if (outputs.isEmpty()) throw new IllegalArgumentException("One-hot mappings require outputs"); }
            rules.forEach(MappingRule::validate); outputs.forEach(OneHotOutput::validate);
        }
    }
    public record MappingRule(@NotBlank String id,
                              @NotNull @Schema(type = "object", description = "JSONLogic expression: operator keys map to arbitrary JSON arguments, including nested expressions, arrays, scalars and null. Node-supported operators are evaluated by the node.", additionalProperties = Schema.AdditionalPropertiesValue.TRUE) Map<String, JsonNode> logic,
                              @NotNull @Valid RuleResult then, @Valid MappingMetadata metadata) {
        public MappingRule { text(id, "id"); logic = expression(logic); present(then, "then"); }
        public void validate() { text(id, "id"); present(logic, "logic"); then.validate(); }
    }
    public record OneHotOutput(@NotBlank String targetField,
                               @NotNull @Schema(type = "object", description = "Open JSONLogic expression, with operator names as keys and arbitrary JSON arguments as values.", additionalProperties = Schema.AdditionalPropertiesValue.TRUE) Map<String, JsonNode> logic,
                               @NotNull String trueValue, @NotNull String falseValue, @Valid MappingMetadata metadata) {
        public OneHotOutput { text(targetField, "targetField"); logic = expression(logic); present(trueValue, "trueValue"); present(falseValue, "falseValue"); }
        public void validate() { text(targetField, "targetField"); present(logic, "logic"); present(trueValue, "trueValue"); present(falseValue, "falseValue"); }
    }
    public record RuleResult(@NotNull ResultKind kind, String value, String sourceId, String column) {
        public RuleResult { present(kind, "kind"); if (kind == ResultKind.CONSTANT) present(value, "value"); else { text(sourceId, "sourceId"); text(column, "column"); } }
        public void validate() { present(kind, "kind"); if (kind == ResultKind.CONSTANT) present(value, "value"); else { text(sourceId, "sourceId"); text(column, "column"); } }
    }
    public record MappingCase(@NotBlank String id,
                              @NotNull @Schema(type = "object", description = "Open JSONLogic condition; arbitrary operator arguments and nested JSON are permitted.", additionalProperties = Schema.AdditionalPropertiesValue.TRUE) Map<String, JsonNode> when,
                              String outputValue, String outputValueFrom, @Valid MappingMetadata metadata) {
        public MappingCase { text(id, "id"); when = expression(when); }
        public void validate() { text(id, "id"); present(when, "when"); }
    }
    public record MappingMatcher(@NotBlank String sourceId, @NotBlank String column, @NotBlank String matchType,
                                 String value, String valueType,
                                 @Schema(description = "Dynamic scalar range bound, such as a number or date string") JsonNode minValue,
                                 @Schema(description = "Dynamic scalar range bound, such as a number or date string") JsonNode maxValue) {
        public MappingMatcher { text(sourceId, "sourceId"); text(column, "column"); text(matchType, "matchType"); }
        public void validate() { text(sourceId, "sourceId"); text(column, "column"); text(matchType, "matchType"); }
    }

    private static Map<String, JsonNode> expression(Map<String, JsonNode> value) {
        present(value, "JSONLogic expression");
        // JsonNode represents explicit JSON null as NullNode, preserving all JSONLogic values.
        return Map.copyOf(value);
    }
    private static void present(Object value, String name) { if (value == null) throw new IllegalArgumentException(name + " is required"); }
    private static void text(String value, String name) { if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " is required"); }
    private static void character(String value, String name) { if (value == null || value.length() != 1) throw new IllegalArgumentException(name + " must be one character"); }
    private static void nonempty(Map<?, ?> value, String name) { if (value == null || value.isEmpty()) throw new IllegalArgumentException(name + " is required"); }
    private static void strings(List<String> value, String name, boolean required) {
        if (value == null) { if (required) throw new IllegalArgumentException(name + " is required"); return; }
        if ((required && value.isEmpty()) || value.size() > 10000) throw new IllegalArgumentException("Invalid " + name + " size");
        value.forEach(item -> text(item, name));
    }
    private static <T> List<T> list(List<T> value, String name, boolean required) {
        present(value, name);
        if ((required && value.isEmpty()) || value.size() > 10000 || value.stream().anyMatch(java.util.Objects::isNull)) throw new IllegalArgumentException("Invalid " + name);
        return List.copyOf(value);
    }
}
