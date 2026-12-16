package com.infinitestack.reports.engine.block;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;

import org.springframework.jdbc.core.ColumnMapRowMapper;

/**
 * A row of Oracle with the Java types PostgreSQL would give, so that a Block reads both the same way:
 * a column declared as an integer is an Integer or a Long (the driver gives BigDecimal), and a DATE is
 * a date without the time of day. Column names are already case-insensitive in {@link ColumnMapRowMapper}.
 */
final class OracleRowMapper extends ColumnMapRowMapper {

    @Override
    protected Object getColumnValue(ResultSet rs, int index) throws SQLException {
        ResultSetMetaData metaData = rs.getMetaData();
        if ("DATE".equals(metaData.getColumnTypeName(index))) return rs.getDate(index);
        Object value = super.getColumnValue(rs, index);
        if (value instanceof BigDecimal number && metaData.getPrecision(index) > 0 && metaData.getScale(index) == 0) {
            if (number.toBigInteger().bitLength() < Integer.SIZE) return number.intValueExact();
            if (number.toBigInteger().bitLength() < Long.SIZE) return number.longValueExact();
        }
        return value;
    }
}
