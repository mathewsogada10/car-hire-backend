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
    when(records.exportFields(filter)).thenReturn(List.of("amountMinor", "notes"));
    var closed = new AtomicBoolean();
    var json = new ObjectMapper();
    when(records.matching(filter))
        .thenReturn(
            IntStream.range(0, 243)
                .mapToObj(
                    i ->
                        new Row(
                            UUID.randomUUID(),
                            "payments",
                            i,
                            json.valueToTree(Map.of("amountMinor", 250099, "notes", "Row " + i)),
                            Instant.EPOCH,
                            Instant.EPOCH,
                            null))
                .onClose(() -> closed.set(true)));
    var xml = sheet(service.records(filter));
    assertEquals(244, xml.getElementsByTagName("row").getLength());
    assertTrue(xml.getDocumentElement().getTextContent().contains("2500.99"));
    assertTrue(closed.get());
    verify(records).matching(filter);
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
