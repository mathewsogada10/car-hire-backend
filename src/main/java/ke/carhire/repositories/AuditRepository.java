package ke.carhire.repositories;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AuditRepository {
  private final JdbcTemplate db;

  public AuditRepository(JdbcTemplate db) {
    this.db = db;
  }

  public Map<String, Object> page(int page, int size) {
    var items =
        db.queryForList(
            "SELECT id,actor,action,entity_id,before_hash,after_hash,reason,created_at FROM audit_events ORDER BY created_at DESC,id DESC LIMIT ? OFFSET ?",
            size,
            page * (long) size);
    return Map.of(
        "items",
        items,
        "total",
        db.queryForObject("SELECT count(*) FROM audit_events", Long.class),
        "page",
        page,
        "size",
        size);
  }

  public java.util.stream.Stream<Map<String, Object>> all() {
    return db.queryForStream(
        connection -> {
          var statement =
              connection.prepareStatement(
                  "SELECT id,actor,action,entity_id,before_hash,after_hash,reason,created_at FROM audit_events ORDER BY created_at DESC,id DESC");
          statement.setFetchSize(200);
          return statement;
        },
        new org.springframework.jdbc.core.ColumnMapRowMapper());
  }

  public void append(
      UUID id,
      String actor,
      String action,
      UUID entity,
      String before,
      String after,
      String reason) {
    db.update(
        "INSERT INTO audit_events(id,actor,action,entity_id,before_hash,after_hash,reason) VALUES (?,?,?,?,?,?,?)",
        id,
        actor,
        action,
        entity,
        before,
        after,
        reason);
  }
}
