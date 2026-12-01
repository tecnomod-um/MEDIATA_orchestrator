package org.taniwha.tools;

import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.taniwha.dto.CsvCleaningRequestDTO;
import org.taniwha.dto.CsvCleaningResponseDTO;
import org.taniwha.service.DataCleaningService;

@Component
public class CsvTools implements ToolProvider {
    private final DataCleaningService cleaning;
    private final ToolAccess access;
    public CsvTools(DataCleaningService cleaning, ToolAccess access) { this.cleaning = cleaning; this.access = access; }

    @ToolOperation(name = "csv.reformat", description = "Reformat explicitly supplied CSV text, without reading any node file. Do not supply clinical rows; use node-side cleaning for clinical datasets.", effect = ToolOperation.Effect.COMPUTE)
    public CsvCleaningResponseDTO reformat(Authentication caller, CsvCleaningRequestDTO request) {
        access.requireUser(caller); Assert.notNull(request, "CSV request is required");
        if (request.getCsvText() == null || request.getCsvText().length() > 2_000_000) throw new IllegalArgumentException("CSV input is limited to 2 MB");
        return cleaning.reformatCsv(request);
    }
}
