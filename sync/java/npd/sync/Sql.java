package npd.sync;

import java.util.List;

/**
 * The few database calls sync needs, so the same code runs on NewPipe's database on the phone
 * (Room's connection) and on the Mac (JDBC). Values are Long, Double, String or null.
 */
public interface Sql {
    List<Object[]> rows(String sql, Object... args) throws Exception;

    /** Runs a statement; returns the number of rows it changed. */
    int exec(String sql, Object... args) throws Exception;

    /** Runs an INSERT; returns the new row's id. */
    long insert(String sql, Object... args) throws Exception;
}
