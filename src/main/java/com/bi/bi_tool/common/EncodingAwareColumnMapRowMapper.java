package com.bi.bi_tool.common;

import com.bi.bi_tool.utils.StringUtil;
import org.springframework.jdbc.core.ColumnMapRowMapper;

import java.sql.ResultSet;
import java.sql.SQLException;

public class EncodingAwareColumnMapRowMapper extends ColumnMapRowMapper {

    @Override
    protected Object getColumnValue(ResultSet rs, int index) throws SQLException {
        Object obj = super.getColumnValue(rs, index);

        // String 타입인 경우에만 특별 처리
        if (obj instanceof String) {
            // getString() 대신 getBytes()를 사용하여 드라이버의 자동 변환(치환)을 방지
            byte[] bytes = rs.getBytes(index);
            if (bytes == null) return null;

            // KSC5601 인코딩으로 변환하여 한글 깨짐 방지
            return StringUtil.charEncode(bytes, "KSC5601");
        }

        return obj;
    }
}
