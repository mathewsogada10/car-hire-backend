package ke.carhire.repositories;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import java.util.stream.Stream;
import ke.carhire.utils.Json;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.*;

class RecordExportQueryTest {
  @Test
  void listingAndStreamingExportShareAllCriteriaAndCreationOrder() throws Exception {
    var db = mock(JdbcTemplate.class);
    var records = new RecordRepository(db, mock(Json.class));
    var vehicle = UUID.randomUUID();
    var filter =
        new RecordRepository.Filter(
            "hires", "KAA%_\\", "Booked", vehicle, "2026-01-01", "2026-12-31", List.of());
    when(db.queryForMap(anyString(), any(Object[].class)))
        .thenReturn(Map.of("total", 21L, "amount", BigDecimal.TEN));
    when(db.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of());
    when(db.queryForStream(any(PreparedStatementCreator.class), any(RowMapper.class)))
        .thenReturn(Stream.empty());
    records.page(
        "hires", 1, 10, filter.query(), filter.status(), vehicle, filter.from(), filter.to());
    records.exportFields(filter);
    records.matching(filter).close();
    var listingSql = ArgumentCaptor.forClass(String.class);
    var listingArgs = ArgumentCaptor.forClass(Object[].class);
    verify(db).queryForMap(listingSql.capture(), listingArgs.capture());
    var exportSql = ArgumentCaptor.forClass(String.class);
    var exportArgs = ArgumentCaptor.forClass(Object[].class);
    verify(db).queryForList(exportSql.capture(), eq(String.class), exportArgs.capture());
    String where = listingSql.getValue().substring(listingSql.getValue().indexOf(" WHERE kind="));
    assertTrue(exportSql.getValue().contains(where));
    assertArrayEquals(listingArgs.getValue(), exportArgs.getValue());
    assertTrue(where.contains("deleted_at IS NULL"));
    assertTrue(where.contains("vehicle.data->>'registration' ILIKE ?"));
    assertTrue(Arrays.asList(exportArgs.getValue()).contains("%KAA\\%\\_\\\\%"));
    var creator = ArgumentCaptor.forClass(PreparedStatementCreator.class);
    verify(db).queryForStream(creator.capture(), any(RowMapper.class));
    var connection = mock(Connection.class);
    var statement = mock(PreparedStatement.class);
    when(connection.prepareStatement(anyString())).thenReturn(statement);
    creator.getValue().createPreparedStatement(connection);
    verify(connection)
        .prepareStatement("SELECT * FROM records" + where + " ORDER BY created_at DESC,id DESC");
    verify(statement).setFetchSize(200);
    for (int i = 0; i < exportArgs.getValue().length; i++)
      verify(statement).setObject(i + 1, exportArgs.getValue()[i]);
    var pagedSql = ArgumentCaptor.forClass(String.class);
    var pagedArgs = ArgumentCaptor.forClass(Object[].class);
    verify(db).query(pagedSql.capture(), any(RowMapper.class), pagedArgs.capture());
    assertTrue(pagedSql.getValue().endsWith("ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?"));
    assertEquals(10, pagedArgs.getValue()[pagedArgs.getValue().length - 2]);
    assertEquals(10L, pagedArgs.getValue()[pagedArgs.getValue().length - 1]);
  }
}
