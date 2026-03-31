package com.bi.bi_tool.admin;

import com.bi.bi_tool.RagService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.model.chat.ChatLanguageModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.stream.Collectors;

/**
 * 메타데이터 관리자 API
 * - DB에서 테이블 목록 스캔
 * - YAML 메타데이터 CRUD
 * - 임베딩 재로드
 */
@RestController
@RequestMapping("/admin/api")
public class AdminController {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MetadataService metadataService;

    @Autowired
    private RagService ragService;

    @Autowired
    private ChatLanguageModel chatModel;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * Oracle DB에서 접근 가능한 테이블 목록 스캔
     * YAML 등록 여부와 함께 반환
     */
    @GetMapping("/tables/scan")
    public Map<String, Object> scanTables() {
        try {
            // DB에서 현재 유저가 접근 가능한 테이블 목록 조회
            String sql = """
                SELECT DISTINCT TABLE_NAME
                FROM ALL_TAB_COLUMNS
                WHERE OWNER = (SELECT USER FROM DUAL)
                AND TABLE_NAME LIKE 'BI_META%'
                ORDER BY TABLE_NAME
            """;
            List<String> dbTables = jdbcTemplate.queryForList(sql, String.class);

            // YAML에 등록된 테이블 목록
            Map<String, Map<String, Object>> yamlTableMap = metadataService.loadTableMap();

            // 결과 조합
            List<Map<String, Object>> result = new ArrayList<>();
            for (String tableName : dbTables) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("tableName", tableName);
                item.put("registered", yamlTableMap.containsKey(tableName.toUpperCase()));
                if (yamlTableMap.containsKey(tableName.toUpperCase())) {
                    Map<String, Object> meta = yamlTableMap.get(tableName.toUpperCase());
                    item.put("description", meta.getOrDefault("description", ""));
                    item.put("synonyms", meta.getOrDefault("synonyms", new ArrayList<>()));
                }
                result.add(item);
            }

            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("tables", result);
            response.put("totalDb", dbTables.size());
            response.put("totalRegistered", yamlTableMap.size());
            return response;

        } catch (Exception e) {
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("message", e.getMessage());
            return error;
        }
    }

    /**
     * 특정 테이블의 컬럼 정보 조회 (DB에서 실시간)
     */
    @GetMapping("/tables/{tableName}/columns")
    public Map<String, Object> getTableColumns(@PathVariable("tableName")  String tableName) {
        try {
            String sql = """
                SELECT
                    T.COLUMN_NAME,
                    T.DATA_TYPE,
                    T.NULLABLE,
                    C.COMMENTS AS COLUMN_COMMENT
                FROM ALL_TAB_COLUMNS T
                LEFT JOIN ALL_COL_COMMENTS C
                    ON T.OWNER = C.OWNER
                    AND T.TABLE_NAME = C.TABLE_NAME
                    AND T.COLUMN_NAME = C.COLUMN_NAME
                WHERE T.TABLE_NAME = ?
                AND T.OWNER = (SELECT USER FROM DUAL)
                ORDER BY T.COLUMN_ID
            """;
            List<Map<String, Object>> columns = jdbcTemplate.queryForList(sql, tableName.toUpperCase());

            // YAML에서 해당 테이블 메타데이터 가져오기
            Map<String, Map<String, Object>> yamlTableMap = metadataService.loadTableMap();
            Map<String, Object> yamlMeta = yamlTableMap.get(tableName.toUpperCase());

            // 컬럼별로 YAML 메타데이터 병합
            List<Map<String, Object>> enrichedColumns = new ArrayList<>();
            for (Map<String, Object> col : columns) {
                Map<String, Object> enriched = new LinkedHashMap<>(col);
                String colName = (String) col.get("COLUMN_NAME");

                // YAML에서 추가 정보 찾기
                if (yamlMeta != null) {
                    List<Map<String, Object>> yamlCols = (List<Map<String, Object>>) yamlMeta.get("columns");
                    if (yamlCols != null) {
                        for (Map<String, Object> yCol : yamlCols) {
                            if (colName.equalsIgnoreCase((String) yCol.get("name"))) {
                                enriched.put("yamlDescription", yCol.getOrDefault("description", ""));
                                enriched.put("synonyms", yCol.getOrDefault("synonyms", new ArrayList<>()));
                                enriched.put("sample", yCol.getOrDefault("sample", ""));
                                enriched.put("codes", yCol.getOrDefault("codes", new LinkedHashMap<>()));
                                break;
                            }
                        }
                    }
                }

                // YAML에 없는 필드 기본값
                enriched.putIfAbsent("yamlDescription", "");
                enriched.putIfAbsent("synonyms", new ArrayList<>());
                enriched.putIfAbsent("sample", "");
                enriched.putIfAbsent("codes", new LinkedHashMap<>());

                enrichedColumns.add(enriched);
            }

            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("tableName", tableName.toUpperCase());
            response.put("columns", enrichedColumns);

            // 테이블 레벨 YAML 정보
            if (yamlMeta != null) {
                response.put("tableDescription", yamlMeta.getOrDefault("description", ""));
                response.put("tableSynonyms", yamlMeta.getOrDefault("synonyms", new ArrayList<>()));
                response.put("joinKeys", yamlMeta.getOrDefault("join_keys", new ArrayList<>()));
                response.put("registered", true);
            } else {
                response.put("tableDescription", "");
                response.put("tableSynonyms", new ArrayList<>());
                response.put("joinKeys", new ArrayList<>());
                response.put("registered", false);
            }

            return response;

        } catch (Exception e) {
            e.printStackTrace(); // 서버 콘솔에 스택트레이스 출력
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("message", e.getClass().getSimpleName() + ": " + e.getMessage());
            return error;
        }
    }

    /**
     * 테이블 메타데이터를 YAML에 저장
     */
    @PostMapping("/tables/{tableName}/save")
    public Map<String, Object> saveTableMeta(
            @PathVariable String tableName,
            @RequestBody Map<String, Object> body) {
        try {
            Map<String, Object> tableData = new LinkedHashMap<>();
            tableData.put("name", tableName.toUpperCase());
            tableData.put("description", body.getOrDefault("description", ""));

            // 테이블 동의어
            Object synonymsObj = body.get("synonyms");
            if (synonymsObj instanceof List) {
                tableData.put("synonyms", synonymsObj);
            }

            // join_keys
            Object joinKeysObj = body.get("joinKeys");
            if (joinKeysObj instanceof List && !((List<?>) joinKeysObj).isEmpty()) {
                tableData.put("join_keys", joinKeysObj);
            }

            // 컬럼 정보 구성
            List<Map<String, Object>> columns = (List<Map<String, Object>>) body.get("columns");
            if (columns != null) {
                List<Map<String, Object>> yamlColumns = new ArrayList<>();
                for (Map<String, Object> col : columns) {
                    Map<String, Object> yamlCol = new LinkedHashMap<>();
                    yamlCol.put("name", col.get("name"));

                    String desc = (String) col.get("description");
                    if (desc != null && !desc.isBlank()) yamlCol.put("description", desc);

                    Object syns = col.get("synonyms");
                    if (syns instanceof List && !((List<?>) syns).isEmpty()) {
                        yamlCol.put("synonyms", syns);
                    }

                    Object sample = col.get("sample");
                    if (sample != null && !sample.toString().isBlank()) {
                        yamlCol.put("sample", sample);
                    }

                    Object codes = col.get("codes");
                    if (codes instanceof Map && !((Map<?, ?>) codes).isEmpty()) {
                        yamlCol.put("codes", codes);
                    }

                    yamlColumns.add(yamlCol);
                }
                tableData.put("columns", yamlColumns);
            }

            metadataService.saveTable(tableData);

            // RAG 재임베딩 트리거
            new Thread(ragService::reload).start();

            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("message", tableName.toUpperCase() + " 메타데이터가 저장되었습니다. 백그라운드에서 임베딩을 갱신 중입니다.");
            return response;

        } catch (Exception e) {
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("message", e.getMessage());
            return error;
        }
    }

    /**
     * 테이블을 YAML에서 제거 (비활성화)
     */
    @DeleteMapping("/tables/{tableName}")
    public Map<String, Object> removeTableMeta(@PathVariable String tableName) {
        try {
            metadataService.removeTable(tableName);

            // RAG 재임베딩 트리거
            new Thread(ragService::reload).start();

            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("message", tableName.toUpperCase() + " 메타데이터가 삭제되었습니다.");
            return response;

        } catch (Exception e) {
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("message", e.getMessage());
            return error;
        }
    }

    /**
     * 현재 YAML에 등록된 테이블 목록만 반환
     */
    @GetMapping("/tables/registered")
    public Map<String, Object> getRegisteredTables() {
        try {
            Map<String, Map<String, Object>> yamlTableMap = metadataService.loadTableMap();

            List<Map<String, Object>> tables = new ArrayList<>();
            for (Map.Entry<String, Map<String, Object>> entry : yamlTableMap.entrySet()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("tableName", entry.getKey());
                item.put("description", entry.getValue().getOrDefault("description", ""));
                item.put("synonyms", entry.getValue().getOrDefault("synonyms", new ArrayList<>()));
                tables.add(item);
            }

            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("tables", tables);
            return response;

        } catch (Exception e) {
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("message", e.getMessage());
            return error;
        }
    }

    /**
     * LLM으로 테이블 메타데이터 자동 생성 (미리보기용, DB 저장 X)
     * 1. DB에서 컬럼명/타입/주석 조회
     * 2. VARCHAR 계열 컬럼 중 DISTINCT 값 < 20인 컬럼 → 코드값 후보 수집
     * 3. LLM에게 설명/동의어/코드값 생성 요청
     * 4. 파싱된 JSON 반환 → 프론트에서 폼에 채움
     */
    @PostMapping("/tables/{tableName}/auto-generate")
    public Map<String, Object> autoGenerateMeta(@PathVariable String tableName) {
        String upperName = tableName.toUpperCase();
        try {
            // 1. 컬럼 목록 + DB 주석 조회
            String colSql = """
                SELECT T.COLUMN_NAME, T.DATA_TYPE, C.COMMENTS AS COLUMN_COMMENT
                FROM ALL_TAB_COLUMNS T
                LEFT JOIN ALL_COL_COMMENTS C
                    ON T.OWNER = C.OWNER AND T.TABLE_NAME = C.TABLE_NAME AND T.COLUMN_NAME = C.COLUMN_NAME
                WHERE T.TABLE_NAME = ?
                AND T.OWNER = (SELECT USER FROM DUAL)
                ORDER BY T.COLUMN_ID
                """;
            List<Map<String, Object>> columns = jdbcTemplate.queryForList(colSql, upperName);

            if (columns.isEmpty()) {
                Map<String, Object> err = new HashMap<>();
                err.put("success", false);
                err.put("message", "테이블을 찾을 수 없습니다: " + upperName);
                return err;
            }

            // 2. VARCHAR/CHAR 계열 컬럼의 DISTINCT 값 수집 (코드값 후보)
            Map<String, List<String>> distinctValuesMap = new LinkedHashMap<>();
            for (Map<String, Object> col : columns) {
                String cName = (String) col.get("COLUMN_NAME");
                String cType = String.valueOf(col.get("DATA_TYPE"));
                if (!cType.startsWith("VARCHAR") && !cType.equals("CHAR") && !cType.equals("NCHAR")) continue;
                try {
                    Integer cnt = jdbcTemplate.queryForObject(
                        "SELECT COUNT(DISTINCT " + cName + ") FROM " + upperName, Integer.class
                    );
                    if (cnt != null && cnt > 0 && cnt < 20) {
                        List<String> vals = jdbcTemplate.queryForList(
                            "SELECT DISTINCT " + cName + " FROM " + upperName +
                            " WHERE " + cName + " IS NOT NULL AND ROWNUM <= 20",
                            String.class
                        );
                        if (!vals.isEmpty()) distinctValuesMap.put(cName, vals);
                    }
                } catch (Exception ignored) { /* 조회 권한 없는 컬럼 스킵 */ }
            }

            // 3. LLM 프롬프트 구성
            StringBuilder prompt = new StringBuilder();
            prompt.append("당신은 데이터베이스 메타데이터 전문가입니다.\n");
            prompt.append("아래 Oracle 테이블의 컬럼 정보를 분석하여 한국어 메타데이터를 생성하세요.\n\n");
            prompt.append("테이블명: ").append(upperName).append("\n\n[컬럼 목록]\n");

            for (Map<String, Object> col : columns) {
                String cName = (String) col.get("COLUMN_NAME");
                String cType = String.valueOf(col.get("DATA_TYPE"));
                Object cComment = col.get("COLUMN_COMMENT");
                prompt.append("- ").append(cName).append(" (").append(cType).append(")");
                if (cComment != null && !cComment.toString().isBlank()) {
                    prompt.append(": ").append(cComment);
                }
                if (distinctValuesMap.containsKey(cName)) {
                    prompt.append(" [DISTINCT값: ").append(distinctValuesMap.get(cName)).append("]");
                }
                prompt.append("\n");
            }

            prompt.append("""

                [요청사항]
                아래 JSON 형식으로만 응답하세요. 마크다운(```) 없이 JSON만 출력하세요.

                {
                  "tableDescription": "테이블 한 줄 설명 (한국어)",
                  "tableSynonyms": ["동의어1", "동의어2"],
                  "columns": [
                    {
                      "name": "컬럼명",
                      "description": "컬럼 한 줄 설명 (한국어)",
                      "synonyms": ["동의어1", "동의어2"],
                      "codes": {"코드값": "의미"}
                    }
                  ]
                }

                규칙:
                1. codes는 DISTINCT값이 제공된 컬럼이 코드성(구분, 유형, 상태 등)으로 판단될 때만 포함
                2. 코드값이 아닌 컬럼은 codes 필드 자체를 생략
                3. 동의어는 실무 한국어 표현 2~4개
                4. 모든 컬럼을 columns 배열에 포함
                """);

            // 4. LLM 호출
            String llmResponse = chatModel.generate(prompt.toString()).trim();

            // 마크다운 코드블록 제거
            String cleanedJson = llmResponse
                .replaceAll("(?s)```json", "").replaceAll("(?s)```", "").trim();

            // JSON 파싱
            try {
                Map<String, Object> parsed = objectMapper.readValue(
                    cleanedJson, new TypeReference<Map<String, Object>>() {}
                );
                Map<String, Object> response = new HashMap<>();
                response.put("success", true);
                response.put("tableName", upperName);
                response.put("generated", parsed);
                return response;
            } catch (Exception e) {
                Map<String, Object> response = new HashMap<>();
                response.put("success", false);
                response.put("message", "LLM 응답 파싱 실패: " + e.getMessage());
                response.put("rawResponse", llmResponse);
                return response;
            }

        } catch (Exception e) {
            Map<String, Object> err = new HashMap<>();
            err.put("success", false);
            err.put("message", e.getMessage());
            return err;
        }
    }

    /**
     * 수동으로 RAG 임베딩 재로드 트리거
     */
    @PostMapping("/reload")
    public Map<String, Object> triggerReload() {
        try {
            new Thread(ragService::reload).start();
            Map<String, Object> response = new HashMap<>();
            response.put("success", true);
            response.put("message", "임베딩 재로드가 시작되었습니다.");
            return response;
        } catch (Exception e) {
            Map<String, Object> error = new HashMap<>();
            error.put("success", false);
            error.put("message", e.getMessage());
            return error;
        }
    }
}
