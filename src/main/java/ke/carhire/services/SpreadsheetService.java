package ke.carhire.services;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import ke.carhire.exceptions.ApiError;
import ke.carhire.export.Spreadsheet;
import ke.carhire.repositories.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
public class SpreadsheetService {
  private final RecordRepository records;
  private final AuditRepository audit;

  public SpreadsheetService(RecordRepository records, AuditRepository audit) {
    this.records = records;
    this.audit = audit;
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public byte[] records(RecordRepository.Filter filter) throws IOException {
    if (!DomainPolicy.KINDS.contains(filter.kind())) throw ApiError.invalid("Unknown record type");
    if (!filter.from().isBlank()) LocalDate.parse(filter.from());
    if (!filter.to().isBlank()) LocalDate.parse(filter.to());
    if (!filter.ids().isEmpty() && records.count(filter) != filter.ids().size())
      throw ApiError.invalid(
          "Some displayed records changed. Refresh the list before exporting this page.");
    var fields = records.exportFields(filter);
    List<String> headers =
        new ArrayList<>(List.of("Record ID", "Created at (UTC)", "Updated at (UTC)", "Revision"));
    for (String field : fields)
      headers.add(
          field.endsWith("Minor")
              ? heading(field.substring(0, field.length() - 5)) + " (KES)"
              : heading(field));
    try (var source = records.matching(filter)) {
      Iterable<List<Object>> rows =
          () ->
              source
                  .map(
                      row -> {
                        List<Object> values =
                            new ArrayList<>(
                                List.of(
                                    row.id().toString(),
                                    row.createdAt().toString(),
                                    row.updatedAt().toString(),
                                    row.revision()));
                        for (String field : fields)
                          values.add(value(row.data().get(field), field.endsWith("Minor")));
                        return values;
                      })
                  .iterator();
      return write(headers, rows);
    }
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public byte[] audit() throws IOException {
    var keys =
        List.of(
            "id",
            "created_at",
            "actor",
            "action",
            "entity_id",
            "before_hash",
            "after_hash",
            "reason");
    try (var source = audit.all()) {
      Iterable<List<Object>> rows =
          () ->
              source
                  .map(
                      row ->
                          keys.stream()
                              .map(
                                  key -> {
                                    Object value = row.get(key);
                                    return value instanceof java.sql.Timestamp time
                                        ? time.toInstant().toString()
                                        : value;
                                  })
                              .toList())
                  .iterator();
      return write(
          List.of(
              "ID",
              "Created at (UTC)",
              "Actor",
              "Action",
              "Record ID",
              "Before hash",
              "After hash",
              "Reason"),
          rows);
    }
  }

  public byte[] write(List<String> headers, Iterable<? extends List<?>> rows) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try {
      Spreadsheet.write(bytes, headers, rows);
    } catch (IllegalArgumentException error) {
      throw ApiError.invalid(error.getMessage());
    }
    return bytes.toByteArray();
  }

  private static Object value(JsonNode node, boolean money) {
    if (node == null || node.isNull()) return null;
    if (money && node.isIntegralNumber()) return BigDecimal.valueOf(node.longValue(), 2);
    if (node.isBoolean()) return node.booleanValue();
    if (node.isIntegralNumber()) return node.bigIntegerValue();
    if (node.isNumber()) return node.decimalValue();
    return node.isTextual() ? node.textValue() : node.toString();
  }

  private static String heading(String key) {
    return key.replaceAll("([a-z])([A-Z])", "$1 $2").replace('_', ' ');
  }
}
