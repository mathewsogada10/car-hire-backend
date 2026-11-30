package ke.carhire.export;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import ke.carhire.models.Row;

public final class RecordLabels {
  public record Reference(String kind, String heading) {}

  public static final Map<String, Reference> REFERENCES =
      Map.of(
          "vehicleId", new Reference("vehicles", "Vehicle"),
          "customerId", new Reference("customers", "Customer"),
          "hireId", new Reference("hires", "Hire"),
          "categoryId", new Reference("categories", "Category"),
          "providerId", new Reference("providers", "Provider"),
          "expenseId", new Reference("expenses", "Linked expense"),
          "originalPaymentId", new Reference("payments", "Original payment"));

  private final Map<UUID, Row> rows;
  private final ZoneId zone;

  public RecordLabels(Map<UUID, Row> rows, ZoneId zone) {
    this.rows = rows;
    this.zone = zone;
  }

  public String reference(String field, JsonNode value) {
    String id = value == null || value.isNull() ? "" : value.asText();
    if (id.isBlank()) return null;
    var reference = REFERENCES.get(field);
    var row = rows.get(UUID.fromString(id));
    if (row == null || !row.kind().equals(reference.kind()) || row.data().isEmpty())
      return reference.heading() + " unavailable (" + id + ")";
    return label(row);
  }

  public String label(Row row) {
    var data = row.data();
    if (data.hasNonNull("registration")) return data.path("registration").asText();
    if (data.hasNonNull("name")) return data.path("name").asText();
    if (row.kind().equals("hires")) {
      String registration =
          Optional.ofNullable(rows.get(UUID.fromString(data.path("vehicleId").asText())))
              .filter(vehicle -> vehicle.kind().equals("vehicles"))
              .map(vehicle -> vehicle.data().path("registration").asText("Vehicle unavailable"))
              .orElse("Vehicle unavailable");
      return registration
          + " | "
          + instant(data.path("plannedStart").asText())
          + " - "
          + instant(data.path("plannedEnd").asText())
          + " | "
          + String.format(
              Locale.ROOT, "KES %,.2f", BigDecimal.valueOf(data.path("chargeMinor").asLong(), 2));
    }
    String date = data.path("date").asText("");
    return (date.isBlank() ? "" : date + " | ") + row.id().toString().substring(0, 8);
  }

  private String instant(String value) {
    if (value.isBlank()) return "Not recorded";
    var time = Instant.parse(value).atZone(zone);
    String text = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT).format(time);
    int millis = time.getNano() / 1_000_000;
    if (time.getSecond() != 0 || millis != 0)
      text +=
          String.format(Locale.ROOT, ":%02d", time.getSecond())
              + (millis == 0 ? "" : String.format(Locale.ROOT, ".%03d", millis));
    return text;
  }
}
