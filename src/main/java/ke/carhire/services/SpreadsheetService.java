package ke.carhire.services;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import ke.carhire.exceptions.ApiError;
import ke.carhire.export.RecordLabels;
import ke.carhire.export.Spreadsheet;
import ke.carhire.models.Row;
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
    return records(filter, "Africa/Nairobi");
  }

  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public byte[] records(RecordRepository.Filter filter, String timeZone) throws IOException {
    ZoneId zone;
    try {
      zone = ZoneId.of(timeZone);
    } catch (DateTimeException error) {
      throw ApiError.invalid("Unknown export time zone");
    }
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
          RecordLabels.REFERENCES.containsKey(field)
              ? RecordLabels.REFERENCES.get(field).heading()
              : field.endsWith("Minor")
                  ? heading(field.substring(0, field.length() - 5)) + " (KES)"
                  : heading(field));
    try (var source = records.matching(filter)) {
      Iterable<List<Object>> rows =
          () ->
              new Iterator<>() {
                private final Iterator<Row> input = source.iterator();
                private Iterator<Row> batch = Collections.emptyIterator();
                private RecordLabels labels;

                public boolean hasNext() {
                  return batch.hasNext() || input.hasNext();
                }

                public List<Object> next() {
                  if (!batch.hasNext()) {
                    List<Row> chunk = new ArrayList<>(200);
                    while (chunk.size() < 200 && input.hasNext()) chunk.add(input.next());
                    if (chunk.isEmpty()) throw new NoSuchElementException();
                    batch = chunk.iterator();
                    labels = new RecordLabels(references(chunk), zone);
                  }
                  Row row = batch.next();
                  List<Object> values =
                      new ArrayList<>(
                          List.of(
                              row.id().toString(),
                              row.createdAt().toString(),
                              row.updatedAt().toString(),
                              row.revision()));
                  for (String field : fields)
                    values.add(
                        RecordLabels.REFERENCES.containsKey(field)
                            ? labels.reference(field, row.data().get(field))
                            : value(row.data().get(field), field.endsWith("Minor")));
                  return values;
                }
              };
      return write(headers, rows);
    }
  }

  private Map<UUID, Row> references(List<Row> rows) {
    Map<UUID, Row> known = new HashMap<>();
    rows.forEach(row -> known.put(row.id(), row));
    Set<UUID> ids = new HashSet<>();
    for (Row row : rows)
      for (String field : RecordLabels.REFERENCES.keySet()) {
        String id = row.data().path(field).asText("");
        if (!id.isBlank() && !known.containsKey(UUID.fromString(id))) ids.add(UUID.fromString(id));
      }
    if (!ids.isEmpty()) records.findAll(ids).forEach(row -> known.put(row.id(), row));
    Set<UUID> vehicles = new HashSet<>();
    for (Row row : known.values())
      if (row.kind().equals("hires")) {
        String id = row.data().path("vehicleId").asText("");
        if (!id.isBlank() && !known.containsKey(UUID.fromString(id)))
          vehicles.add(UUID.fromString(id));
      }
    if (!vehicles.isEmpty()) records.findAll(vehicles).forEach(row -> known.put(row.id(), row));
    return known;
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
