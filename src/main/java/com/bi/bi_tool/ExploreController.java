package com.bi.bi_tool;

import com.bi.bi_tool.common.EncodingAwareColumnMapRowMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/explore")
public class ExploreController {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 등록된 테이블의 실제 데이터 상위 N행 미리보기
     * GET /explore/{tableName}/preview?limit=20
     */
    @GetMapping("/{tableName}/preview")
    public Map<String, Object> previewTable(
            @PathVariable("tableName") String tableName,
            @RequestParam(name="limit", defaultValue = "20") int limit) {

        // SQL Injection 방어: 영문자·숫자·언더스코어만 허용
        if (!tableName.matches("[A-Za-z0-9_]+")) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("success", false);
            err.put("message", "유효하지 않은 테이블명입니다.");
            return err;
        }

        // limit 범위 제한 (1 ~ 100)
        int safeLimit = Math.min(Math.max(1, limit), 100);

        try {
            String sql = "SELECT * FROM " + tableName.toUpperCase()
                       + " WHERE ROWNUM <= " + safeLimit;

            List<Map<String, Object>> rows = jdbcTemplate.query(
                sql, new EncodingAwareColumnMapRowMapper()
            );

            List<String> columns = rows.isEmpty()
                ? List.of()
                : new ArrayList<>(rows.get(0).keySet());

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("success", true);
            result.put("tableName", tableName.toUpperCase());
            result.put("rowCount", rows.size());
            result.put("columns", columns);
            result.put("rows", rows);
            return result;

        } catch (Exception e) {
            e.printStackTrace(); // 서버 콘솔에 스택트레이스 출력
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("success", false);
            err.put("message", e.getClass().getSimpleName() + ": " + e.getMessage());
            return err;
        }
    }

    /**
     * 고정 SQL을 직접 실행 (홈 KPI/차트용)
     * POST /explore/query
     * 보안: SELECT 문만 허용
     */
    @PostMapping("/query")
    public Map<String, Object> executeQuery(@RequestBody Map<String, Object> body) {
        String sql = ((String) body.getOrDefault("sql", "")).trim();

        if (!sql.toUpperCase().startsWith("SELECT")) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("success", false);
            err.put("message", "SELECT 문만 허용됩니다.");
            return err;
        }

        try {
            List<Map<String, Object>> rows = jdbcTemplate.query(sql, new EncodingAwareColumnMapRowMapper());
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("success", true);
            result.put("rowCount", rows.size());
            result.put("data", rows);
            return result;
        } catch (Exception e) {
            Map<String, Object> err = new LinkedHashMap<>();
            err.put("success", false);
            err.put("message", e.getMessage());
            return err;
        }
    }
}
