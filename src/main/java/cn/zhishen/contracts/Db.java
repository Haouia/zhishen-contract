package cn.zhishen.contracts;

import java.util.*;
import java.time.*;
import java.sql.*;
import org.springframework.stereotype.Repository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;

@Repository
public class Db {
    final JdbcTemplate jdbc;
    public Db(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public static Timestamp now() { return Timestamp.from(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS)); }
    public List<Map<String,Object>> all(String sql, Object... args) {
        return jdbc.query(sql, (rs, index) -> {
            Map<String,Object> row = new LinkedHashMap<>();
            var meta = rs.getMetaData();
            for (int i=1;i<=meta.getColumnCount();i++) {
                Object value = rs.getObject(i);
                if (value instanceof Timestamp t) value=t.toInstant().toString();
                else if (value instanceof LocalDateTime t) value=t.toInstant(ZoneOffset.UTC).toString();
                else if (value instanceof java.sql.Date || value instanceof LocalDate) value=value.toString();
                row.put(meta.getColumnLabel(i), value);
            }
            return row;
        }, args);
    }
    public Map<String,Object> one(String sql,Object...args) {
        var rows=all(sql,args); return rows.isEmpty()?null:rows.getFirst();
    }
    public int update(String sql,Object...args) { return jdbc.update(sql,args); }
    public long count(String sql,Object...args) { return Objects.requireNonNull(jdbc.queryForObject(sql,Long.class,args)); }
    public long insert(String sql,Object...args) {
        var keys=new GeneratedKeyHolder();
        jdbc.update(connection->{var ps=connection.prepareStatement(sql,Statement.RETURN_GENERATED_KEYS);
            for(int i=0;i<args.length;i++) ps.setObject(i+1,args[i]); return ps;},keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }
    public void audit(long uid,String action,Object target) { update("INSERT INTO audit(user_id,action,target,created_at) VALUES(?,?,?,?)",uid,action,String.valueOf(target),now()); }
    public void notify(long uid,long cid,String title) { update("INSERT INTO notifications(user_id,contract_id,title,created_at) VALUES(?,?,?,?)",uid,cid,title,now()); }
}
