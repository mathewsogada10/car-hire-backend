package ke.carhire.controllers;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.*;
import ke.carhire.export.Spreadsheet;
import ke.carhire.models.Row;
import ke.carhire.repositories.*;
import ke.carhire.services.SpreadsheetService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class SpreadsheetControllerTest {
  private final RecordRepository records = mock(RecordRepository.class);
  private final SpreadsheetService service =
      new SpreadsheetService(records, mock(AuditRepository.class));
  private final org.springframework.test.web.servlet.MockMvc mvc =
      MockMvcBuilders.standaloneSetup(new SpreadsheetController(service))
          .setControllerAdvice(new ApiExceptionHandler())
          .build();

  @Test
  void bindsDisplayedIdsAndCriteriaAndReturnsAnExcelAttachment() throws Exception {
    UUID first = UUID.randomUUID(), second = UUID.randomUUID();
    var filter =
        new RecordRepository.Filter(
            "customers", "chosen", "", null, "", "", List.of(first, second));
    when(records.count(filter)).thenReturn(2L);
    when(records.exportFields(filter)).thenReturn(List.of("name"));
    when(records.matching(filter))
        .thenReturn(
            List.of(first, second).stream()
                .map(
                    id ->
                        new Row(
                            id,
                            "customers",
                            1,
                            new ObjectMapper().createObjectNode().put("name", "Name"),
                            Instant.EPOCH,
                            Instant.EPOCH,
                            null)));
    var bytes =
        mvc.perform(
                get("/api/v1/records/customers/export.xlsx")
                    .param("q", "chosen")
                    .param("scope", "page")
                    .param("ids", first + "," + second))
            .andExpect(status().isOk())
            .andExpect(content().contentType(Spreadsheet.MIME))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(
                header()
                    .string("Content-Disposition", "attachment; filename=car-hire-records.xlsx"))
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    assertEquals('P', bytes[0]);
    assertEquals('K', bytes[1]);
    verify(records).matching(filter);
  }

  @Test
  void rejectsMissingOrOversizedPageSelectionsAndInvalidTables() throws Exception {
    mvc.perform(get("/api/v1/records/customers/export.xlsx").param("timeZone", "Not/AZone"))
        .andExpect(status().isUnprocessableEntity());
    mvc.perform(get("/api/v1/records/customers/export.xlsx").param("scope", "page"))
        .andExpect(status().isUnprocessableEntity());
    mvc.perform(get("/api/v1/records/customers/export.xlsx").param("scope", "invalid"))
        .andExpect(status().isUnprocessableEntity());
    mvc.perform(
            get("/api/v1/records/customers/export.xlsx")
                .param("scope", "page")
                .param(
                    "ids",
                    String.join(
                        ",",
                        java.util.stream.IntStream.range(0, 11)
                            .mapToObj(i -> UUID.randomUUID().toString())
                            .toList())))
        .andExpect(status().isUnprocessableEntity());
    for (String body :
        List.of(
            "{\"headers\":[null],\"rows\":[]}",
            "{\"headers\":[\"Name\"],\"rows\":[[\"a\",\"b\"]]}",
            "{\"headers\":[\"Name\"],\"rows\":[[{}]]}")) {
      mvc.perform(
              post("/api/v1/spreadsheets").contentType(MediaType.APPLICATION_JSON).content(body))
          .andExpect(status().isUnprocessableEntity());
    }
  }
}
