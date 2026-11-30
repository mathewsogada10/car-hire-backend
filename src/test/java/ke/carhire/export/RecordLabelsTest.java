package ke.carhire.export;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import ke.carhire.models.Row;
import org.junit.jupiter.api.Test;

class RecordLabelsTest {
  private final ObjectMapper json = new ObjectMapper();

  @Test
  void resolvesNamesAndRegistrationsIncludingDeletedReferences() {
    Map<UUID, Row> rows = new HashMap<>();
    for (var entry :
        Map.of(
                "vehicles",
                "KAA 123A",
                "customers",
                "Alex Customer",
                "categories",
                "Repairs & parts",
                "providers",
                "East Garage",
                "expenses",
                "Oil service")
            .entrySet()) {
      var row =
          new Row(
              UUID.randomUUID(),
              entry.getKey(),
              1,
              json.createObjectNode()
                  .put(
                      entry.getKey().equals("vehicles") ? "registration" : "name",
                      entry.getValue()),
              Instant.EPOCH,
              Instant.EPOCH,
              Instant.EPOCH);
      rows.put(row.id(), row);
    }
    var labels = new RecordLabels(rows, ZoneId.of("Africa/Nairobi"));
    for (Row row : rows.values()) {
      String field =
          RecordLabels.REFERENCES.entrySet().stream()
              .filter(entry -> entry.getValue().kind().equals(row.kind()))
              .findFirst()
              .orElseThrow()
              .getKey();
      assertEquals(
          row.data().elements().next().asText(),
          labels.reference(field, json.valueToTree(row.id().toString())));
    }
  }

  @Test
  void leavesOptionalReferencesBlankAndMakesMissingPurgedAndWrongKindsExplicit() {
    var customer =
        new Row(
            UUID.randomUUID(),
            "customers",
            1,
            json.createObjectNode().put("name", "Not a category"),
            Instant.EPOCH,
            Instant.EPOCH,
            null);
    var purged =
        new Row(
            UUID.randomUUID(),
            "providers",
            2,
            json.createObjectNode(),
            Instant.EPOCH,
            Instant.EPOCH,
            Instant.EPOCH);
    var labels =
        new RecordLabels(
            Map.of(customer.id(), customer, purged.id(), purged), ZoneId.of("Africa/Nairobi"));
    assertNull(labels.reference("providerId", null));
    assertNull(labels.reference("providerId", json.nullNode()));
    assertNull(labels.reference("providerId", json.valueToTree("")));
    assertEquals(
        "Category unavailable (" + customer.id() + ")",
        labels.reference("categoryId", json.valueToTree(customer.id().toString())));
    assertEquals(
        "Provider unavailable (" + purged.id() + ")",
        labels.reference("providerId", json.valueToTree(purged.id().toString())));
    var missing = UUID.randomUUID();
    assertEquals(
        "Vehicle unavailable (" + missing + ")",
        labels.reference("vehicleId", json.valueToTree(missing.toString())));
  }
}
