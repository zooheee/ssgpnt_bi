package com.bi.bi_tool.common;

import com.bi.bi_tool.utils.StringUtil;
import org.springframework.jdbc.core.BeanPropertyRowMapper;

import java.beans.PropertyDescriptor;
import java.sql.ResultSet;
import java.sql.SQLException;

public class EncodingAwareRowMapper<T> extends BeanPropertyRowMapper<T> {

    public EncodingAwareRowMapper(Class<T> mappedClass) {
        super(mappedClass);
    }

    @Override
    protected Object getColumnValue(ResultSet rs, int index, PropertyDescriptor pd) throws SQLException {
        // String 타입 필드인 경우에만 특별 처리
        if (pd != null && pd.getPropertyType().equals(String.class)) {
            // getString() 대신 getBytes()를 사용하여 드라이버의 자동 변환(치환)을 방지
            byte[] bytes = rs.getBytes(index);
            if (bytes == null) return null;

            // spoint-batch 프로젝트와 동일하게 KSC5601 인코딩으로 변환
            return StringUtil.charEncode(bytes, "KSC5601");
        }

        return super.getColumnValue(rs, index, pd);
    }
}
