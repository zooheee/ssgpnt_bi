package com.bi.bi_tool;

import com.bi.bi_tool.common.EncodingAwareColumnMapRowMapper;
import dev.langchain4j.model.chat.ChatLanguageModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.stream.Collectors;

@RestController
public class AiController {
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate; // 필드 선언
    @Autowired
    private RagService ragService; // 주입 받기

    private final ChatLanguageModel chatModel;

    public AiController(ChatLanguageModel chatModel) {
        this.chatModel = chatModel;
    }

    private String getRagSchema(String userQuestion) {

        System.out.println("=== [userQuestion] ===" + userQuestion);

        // 1. RAG로 질문과 관련된 테이블 찾기
        List<String> neededTables = ragService.findRelevantTables(userQuestion);

        // [추가] 특정 키워드(점포, 지점, 매장) 포함 시 S_BRANCH 강제 포함 (단, YAML에 정의된 경우에만)
        if (userQuestion.contains("점포") || userQuestion.contains("지점") || userQuestion.contains("매장")) {
            if (!neededTables.contains("S_BRANCH") && ragService.getTableMetadata("S_BRANCH") != null) {
                neededTables.add("S_BRANCH");
                System.out.println("=== [RAG 강제 추가] === S_BRANCH");
            }
        }

        // [안전 장치] YAML에 정의되지 않은 테이블이 포함되지 않도록 필터링 (대소문자 무시)
        neededTables = neededTables.stream()
                .filter(t -> ragService.getTableMetadata(t) != null)
                .distinct()
                .collect(Collectors.toList());

        System.out.println("=== [RAG 검색 결과] === " + neededTables);

        if (neededTables.isEmpty()) {
            return "질문과 관련된 테이블을 찾을 수 없습니다. (질문: " + userQuestion + ")";
        }

        // 2. 프롬프트 조립 (동적 최적화)
        StringBuilder sb = new StringBuilder();
        sb.append("너는 오라클 SQL 전문가야. 아래 제공된 [Context]를 바탕으로 최적의 SQL을 작성해.\n\n");
        sb.append("[절대 규칙]\n");
        sb.append("1. 설명, 인사말, 주석 절대 금지. 오직 SQL 코드만 출력.\n");
        sb.append("2. 마크다운 포맷(```) 쓰지 마.\n");
        sb.append("3. SQL 끝에 세미콜론(;) 절대 붙이지 마.\n");
        sb.append("4. 여러 테이블이 검색되면 [Join Info]를 참조하여 반드시 조인하여 작성해.\n");
        sb.append("5. [Codes Info]가 제공되면 해당 컬럼의 필터 조건은 반드시 코드를 사용하여 작성해.\n\n");

        sb.append("[Context]\n");
        sb.append("오늘 날짜: ").append(java.time.LocalDate.now()).append("\n\n");
        for (String tableName : neededTables) {
            Map<String, Object> tableMeta = ragService.getTableMetadata(tableName);
            String tableDesc = (tableMeta != null) ? (String) tableMeta.get("description") : "";

            sb.append("Table: ").append(tableName);
            if (tableDesc != null && !tableDesc.isEmpty()) {
                sb.append(" (").append(tableDesc).append(")");
            }
            sb.append("\n");

            // [Join Info 추가]
            if (tableMeta != null && tableMeta.containsKey("join_keys")) {
                List<Map<String, Object>> joinKeys = (List<Map<String, Object>>) tableMeta.get("join_keys");
                if (joinKeys != null) {
                    for (Map<String, Object> jk : joinKeys) {
                        sb.append("  [Join Info]: ").append(tableName).append(".").append(jk.get("foreign_key"))
                                .append(" = ").append(jk.get("target_table")).append(".").append(jk.get("primary_key")).append("\n");
                    }
                }
            }

            // 해당 테이블의 컬럼 정보
            List<Map<String, Object>> columns = ragService.getTableColumns(tableName);
            for (Map<String, Object> col : columns) {
                String cName = (String) col.get("COLUMN_NAME");
                String cType = (String) col.get("DATA_TYPE");
                String dbComment = (String) col.get("COLUMN_COMMENT");

                // YAML에서 컬럼 정보 보완
                String colDesc = dbComment;
                String sampleData = "";
                String codesInfo = "";

                if (tableMeta != null) {
                    List<Map<String, Object>> yamlCols = (List<Map<String, Object>>) tableMeta.get("columns");
                    if (yamlCols != null) {
                        for (Map<String, Object> yCol : yamlCols) {
                            if (cName.equalsIgnoreCase((String) yCol.get("name"))) {
                                if (yCol.containsKey("description")) colDesc = (String) yCol.get("description");
                                if (yCol.containsKey("sample")) sampleData = String.valueOf(yCol.get("sample"));

                                // [Codes Info 추가] - 검색 효율성을 위해 필터링에 중요한 코드 정보를 강조
                                if (yCol.containsKey("codes")) {
                                    Map<String, String> codes = (Map<String, String>) yCol.get("codes");
                                    codesInfo = codes.entrySet().stream()
                                            .map(e -> "'" + e.getKey() + "': " + e.getValue())
                                            .collect(Collectors.joining(", "));
                                }
                                break;
                            }
                        }
                    }
                }

                sb.append("- ").append(cName).append(" (").append(cType).append(")");
                if (colDesc != null && !colDesc.isEmpty()) sb.append(": ").append(colDesc);
                if (sampleData != null && !sampleData.isEmpty()) sb.append(" [Sample: ").append(sampleData).append("]");
                if (!codesInfo.isEmpty()) sb.append(" [Codes Info: ").append(codesInfo).append("]");
                sb.append("\n");
            }
            sb.append("\n");
        }

        return sb.toString();
    }




    @GetMapping("/ai/sql")
    public String generateSql(@RequestParam("msg") String userQuestion) {
        // 1. 질문에 맞는 테이블 동적으로 가져오기
        String schemaPrompt = getRagSchema(userQuestion);

        // 검색 실패 처리: 스키마 정보가 아닌 안내 문구가 반환된 경우
        if (schemaPrompt.startsWith("질문과 관련된 테이블을 찾을 수 없습니다")) {
            return schemaPrompt;
        }

        String prompt = schemaPrompt + "\n\n[사용자 질문]\n" + userQuestion;

        // 2. AI에게 요청
        String response = chatModel.generate(prompt);

        // 3. 마크다운(```sql ... ```) 제거
        String sql = response.replaceAll("```sql", "").replaceAll("```", "");

        // 4. 설명글 제거 (SQL만 남기기)
        int selectIndex = sql.toUpperCase().indexOf("SELECT");
        if (selectIndex != -1) {
            sql = sql.substring(selectIndex);
        }

        // 5. 세미콜론(;) 제거
        if (sql.trim().endsWith(";")) {
            sql = sql.trim().substring(0, sql.trim().length() - 1);
        }

        System.out.println("=== [최종 실행될 SQL] ===\n" + sql);

        return sql;
    }


    @GetMapping("/ai/run")
    public java.util.Map<String, Object> runAiSql(@RequestParam("msg") String userQuestion) {
        // 1. SQL 생성
        String sql = generateSql(userQuestion);

        // 2. 실제 DB 조회 (결과를 맵 리스트로 받음)
        try {
            java.util.List<java.util.Map<String, Object>> data = jdbcTemplate.query(
                    sql,
                    new EncodingAwareColumnMapRowMapper()
            );

            // 3. 차트 추천 받기
            String chartType = recommendChartType(userQuestion, data);

            // 4. widgetType 결정
            String widgetType;
            if ("kpi".equals(chartType)) {
                widgetType = "kpi";
            } else if (data.size() > 20) {
                widgetType = "table";
            } else {
                widgetType = "chart";
            }

            // 5. 결과 포장
            java.util.Map<String, Object> result = new java.util.HashMap<>();
            result.put("data", data);
            result.put("sql", sql);
            result.put("chartType", chartType);
            result.put("widgetType", widgetType);
            result.put("question", userQuestion);

            return result;


        } catch (Exception e) {
            java.util.Map<String, Object> errorResult = new java.util.HashMap<>();
            errorResult
