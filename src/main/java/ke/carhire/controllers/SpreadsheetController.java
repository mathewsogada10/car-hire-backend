package ke.carhire.controllers;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.*;
import ke.carhire.exceptions.ApiError;
import ke.carhire.export.Spreadsheet;
import ke.carhire.repositories.RecordRepository;
import ke.carhire.services.SpreadsheetService;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class SpreadsheetController {
  private final SpreadsheetService sheets;

  public SpreadsheetController(SpreadsheetService sheets) {
    this.sheets = sheets;
  }

  public record Table(List<String> headers, List<List<Object>> rows) {}

  @GetMapping("/records/{kind}/export.xlsx")
  ResponseEntity<byte[]> records(
      @PathVariable String kind,
      @RequestParam(defaultValue = "") String q,
      @RequestParam(defaultValue = "") String status,
      @RequestParam(required = false) UUID vehicleId,
      @RequestParam(defaultValue = "") String from,
      @RequestParam(defaultValue = "") String to,
      @RequestParam(defaultValue = "all") String scope,
      @RequestParam(defaultValue = "Africa/Nairobi") String timeZone,
      @RequestParam(required = false) List<UUID> ids)
      throws IOException {
    if (!List.of("page", "all").contains(scope))
      throw ApiError.invalid("Choose page or all export scope");
    if (scope.equals("page") && (ids == null || ids.isEmpty() || ids.size() > 10))
      throw ApiError.invalid("Select 1 to 10 page records");
    return response(
        sheets.records(
            new RecordRepository.Filter(
                kind,
                q,
                status,
                vehicleId,
                from,
                to,
                scope.equals("page") ? List.copyOf(ids) : List.of()),
            timeZone));
  }

  @GetMapping("/audit/export.xlsx")
  ResponseEntity<byte[]> audit() throws IOException {
    return response(sheets.audit());
  }

  @PostMapping("/spreadsheets")
  ResponseEntity<byte[]> table(@RequestBody Table table) throws IOException {
    if (table.headers() == null
        || table.rows() == null
        || table.headers().isEmpty()
        || table.headers().stream().anyMatch(Objects::isNull)
        || table.headers().size() > 200
        || table.rows().size() > 1048575) throw ApiError.invalid("Invalid Excel table dimensions");
    for (var row : table.rows()) {
      if (row == null || row.size() != table.headers().size())
        throw ApiError.invalid("Excel row does not match columns");
      for (int i = 0; i < row.size(); i++) {
        Object value = row.get(i);
        if (value instanceof Double || value instanceof Float)
          row.set(i, new BigDecimal(value.toString()));
        else if (value != null
            && !(value instanceof String || value instanceof Number || value instanceof Boolean))
          throw ApiError.invalid("Invalid Excel cell type");
      }
    }
    return response(sheets.write(table.headers(), table.rows()));
  }

  private static ResponseEntity<byte[]> response(byte[] bytes) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .contentType(MediaType.parseMediaType(Spreadsheet.MIME))
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=car-hire-records.xlsx")
        .body(bytes);
  }
}
