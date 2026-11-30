package ke.carhire.services;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import ke.carhire.export.Spreadsheet;
import ke.carhire.models.Row;
import ke.carhire.repositories.*;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;

class SpreadsheetServiceTest {
  static Document sheet(byte[] bytes) throws Exception {
    try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        if (entry.getName().equals("xl/worksheets/sheet1.xml")) {
          var factory = DocumentBuilderFactory.newInstance();
          factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
          return factory.newDocumentBuilder().parse(new ByteArrayInputStream(zip.readAllBytes()));
        }
      }
    }
    throw new AssertionError("Missing worksheet");
  }

  @Test
  void writesRealTypedWorkbookWithoutRoundingIdentifiersOrExecutingText() throws Exception {
    var out = new ByteArrayOutputStream();
    Spreadsheet.write(
        out,
        List.of("Text", "Money", "Enabled", "Large ID", "Leading zero"),
        List.of(
            List.of(
                "=SUM(A1:A2) & <café> \uD83D\uDE97",
                new BigDecimal("2500.99"),
                true,
                1234567890123456789L,
                "00123")));
    var xml = sheet(out.toByteArray());
    var cells = xml.getElementsByTagName("c");
    assertEquals("inlineStr", cells.item(5).getAttributes().getNamedItem("t").getNodeValue());
    assertEquals("=SUM(A1:A2) & <café> \uD83D\uDE97", cells.item(5).getTextContent());
    assertEquals("2500.99", cells.item(6).getTextContent());
    assertEquals("2", cells.item(6).getAttributes().getNamedItem("s").getNodeValue());
    assertEquals("b", cells.item(7).getAttributes().getNamedItem("t").getNodeValue());
    assertEquals("1234567890123456789", cells.item(8).getTextContent());
    assertEquals("inlineStr", cells.item(8).getAttributes().getNamedItem("t").getNodeValue());
    assertEquals("00123", cells.item(9).getTextContent());
    assertEquals(0, xml.getElementsByTagName("f").getLength());
    assertEquals(
        "A2",
        xml.getElementsByTagName("pane")
            .item(0)
            .getAttributes()
            .getNamedItem("topLeftCell")
            .getNodeValue());
  }

  @Test
  void streamsAllMatchesBeyondDatabaseFetchSizeAndConvertsMinorUnitsExactly() throws Exception {
    var records = mock(RecordRepository.class);
    var service = new SpreadsheetService(records, mock(AuditRepository.class));
    var filter =
        new RecordRepository.Filter(
            "payments", "KAA", "Received", null, "2026-01-01", "2026-12-31", List.of());
    when(records.exportFields(filter))
        .thenReturn(List.of("amountMinor", "hireId", "notes", "originalPaymentId"));
    var closed = new AtomicBoolean();
    var json = new ObjectMapper();
    var vehicle =
        new Row(
            UUID.randomUUID(),
            "vehicles",
            1,
            json.valueToTree(Map.of("registration", "KAA 123A")),
            Instant.EPOCH,
            Instant.EPOCH,
            null);
    var hire =
        new Row(
            UUID.randomUUID(),
            "hires",
            1,
            json.valueToTree(
                Map.of(
                    "vehicleId",
                    vehicle.id().toString(),
                    "plannedStart",
                    "2026-12-01T07:00:11.123Z",
                    "plannedEnd",
                    "2026-12-02T07:00:00Z",
                    "chargeMinor",
                    250099)),
            Instant.EPOCH,
            Instant.EPOCH,
            null);
    var original =
        new Row(
            UUID.randomUUID(),
            "payments",
            1,
            json.valueToTree(Map.of("date", "2026-12-01")),
            Instant.EPOCH,
            Instant.EPOCH,
            null);
    var context = Map.of(vehicle.id(), vehicle, hire.id(), hire, original.id(), original);
    when(records.findAll(anyCollection()))
        .thenAnswer(
            call ->
                ((Collection<UUID>) call.getArgument(0))
                    .stream().map(context::get).filter(Objects::nonNull).toList());
    when(records.matching(filter))
        .thenReturn(
            IntStream.range(0, 243)
                .mapToObj(
                    i ->
                        new Row(
                            UUID.randomUUID(),
                            "payments",
                            i,
                            json.valueToTree(
                                Map.of(
                                    "amountMinor",
                                    250099,
                                    "notes",
                                    "Row " + i,
                                    "hireId",
                                    hire.id().toString(),
                                    "originalPaymentId",
                                    original.id().toString())),
                            Instant.EPOCH,
                            Instant.EPOCH,
                            null))
                .onClose(() -> closed.set(true)));
    var xml = sheet(service.records(filter, "America/New_York"));
    assertEquals(244, xml.getElementsByTagName("row").getLength());
    assertTrue(xml.getDocumentElement().getTextContent().contains("2500.99"));
    assertTrue(closed.get());
    verify(records).matching(filter);
    var text = xml.getDocumentElement().getTextContent();
    assertTrue(
        text.contains("KAA 123A | 2026-12-01 02:00:11.123 - 2026-12-02 02:00 | KES 2,500.99"));
    assertTrue(text.contains("2026-12-01 | " + original.id().toString().substring(0, 8)));
    assertFalse(text.contains(hire.id().toString()));
    assertFalse(text.contains(vehicle.id().toString()));
    assertFalse(text.contains(original.id().toString()));
    verify(records, times(4)).findAll(anyCollection());
    verify(records, times(2)).findAll(Set.of(hire.id(), original.id()));
    verify(records, times(2)).findAll(Set.of(vehicle.id()));
  }

  @Test
  void refusesPartialPageExportsWhenDisplayedIdentitiesNoLongerMatch() {
    var records = mock(RecordRepository.class);
    var service = new SpreadsheetService(records, mock(AuditRepository.class));
    var filter =
        new RecordRepository.Filter(
            "customers", "", "", null, "", "", List.of(UUID.randomUUID(), UUID.randomUUID()));
    when(records.count(filter)).thenReturn(1L);
    assertThrows(ke.carhire.exceptions.ApiError.class, () -> service.records(filter));
    verify(records, never()).matching(any());
  }

  @Test
  void acceptsEmptyResultsButRejectsInvalidOrTruncatedCells() throws Exception {
    var out = new ByteArrayOutputStream();
    Spreadsheet.write(out, List.of("Name"), List.of());
    assertEquals(1, sheet(out.toByteArray()).getElementsByTagName("row").getLength());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Spreadsheet.write(
                new ByteArrayOutputStream(), List.of("Name"), List.of(List.of("a", "b"))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Spreadsheet.write(
                new ByteArrayOutputStream(), List.of("Name"), List.of(List.of("a".repeat(32768)))));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            Spreadsheet.write(
                new ByteArrayOutputStream(), List.of("Name"), List.of(List.of("a\u0001b"))));
  }
}
