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

    @PostMapping("/ai/chat")
    public Map<String, Object> aiChat(@RequestBody Map<String, Object> body) {
        String question = (String) body.getOrDefault("message", "");
        List<Map<String, Object>> history = (List<Map<String, Object>>) body.getOrDefault("history", List.of());
        
        if (question == null || question.trim().isEmpty()) {
            Map<String, Object> err = new HashMap<>();
            err.put("error", "질문을 입력해주세요.");
            return err;
        }
        
        try {
            // 1. SQL 생성
            String sql = generateSql(question);
            
            // 2. 검색 실패 처리
            if (sql.startsWith("질문과 관련된 테이블을")) {
                Map<String, Object> err = new HashMap<>();
                err.put("error", sql);
                return err;
            }
            
            // 3. 실제 DB 조회
            java.util.List<java.util.Map<String, Object>> data = jdbcTemplate.query(
                    sql,
                    new EncodingAwareColumnMapRowMapper()
            );
            
            // 4. 차트 추천
            String chartType = recommendChartType(question, data);
            
            // 5. widgetType 결정
            String widgetType;
            if ("kpi".equals(chartType)) {
                widgetType = "kpi";
            } else if (data.size() > 20) {
                widgetType = "table";
            } else {
                widgetType = "chart";
            }
            
            // 6. 결과 포장
            Map<String, Object> result = new HashMap<>();
            result.put("data", data);
            result.put("sql", sql);
            result.put("chartType", chartType);
            result.put("widgetType", widgetType);
            result.put("question", question);
            
            return result;
            
        } catch (Exception e) {
            Map<String, Object> err = new HashMap<>();
            err.put("error", "데이터 조회 중 오류가 발생했습니다: " + e.getMessage());
            return err;
        }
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
            errorResult.put("error", e.getMessage());
            return errorResult;
        }
    }

    @PostMapping("/ai/insight")
    public Map<String, Object> generateInsight(@RequestBody Map<String, Object> body) {
        String question = (String) body.getOrDefault("question", "");
        String chartType = (String) body.getOrDefault("chartType", "bar");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) body.getOrDefault("data", List.of());

        try {
            // [수정 1+3] 전체 데이터를 정렬하여 확실한 1위 찾기
            Map<String, Object> stats = calculateDataStats(data);

            String prompt = """
                아래 데이터를 분석하여 핵심 인사이트를 한국어로 작성해.

                [질문] %s
                [차트 유형] %s
                [전체 데이터 (총 %d개)] %s
                [데이터 통계 - ⚠️ 반드시 참고]
                - 1위 항목: %s (값: %s)
                - 최저 항목: %s (값: %s)
                - 합계: %s
                - 평균: %s

                규칙:
                1. 3~5개 항목으로 작성 (줄바꿈으로 구분)
                2. 각 항목 앞에 내용에 맞는 이모티콘을 반드시 사용 (예: 🏆 1위, 📉 최저/하락, 📈 상승/증가, ⚠️ 주의/격차, 💡 인사이트/해석)
                3. 핵심 수치나 항목명은 **굵게** 표시 (**이렇게** 별표 두 개로 감싸기)
                4. 눈에 띄는 1위/최저/격차/추세 위주 (반드시 [데이터 통계]의 1위 항목을 참고할 것)
                5. 숫자는 구체적으로 (원본 데이터 값 그대로)
                6. 설명 없이 인사이트만 출력
                7. ⚠️ CRITICAL: [데이터 통계]의 1위 항목이 반드시 정확한 1위임. 이를 기반으로 인사이트 작성할 것

                출력 예시 형식:
                🏆 **이마트 과천점**이 1위로 **1.2억원** 기록
                📉 최저는 **스타벅스 성수점** (3,200만원), 1위 대비 73%% 낮음
                📈 상위 3개 항목이 전체의 **45%%** 차지
                💡 가맹점 평균이 소속점 대비 **21%%** 높아 채널 전략 검토 필요
                """.formatted(
                    question, chartType, data.size(), data.toString(),
                    stats.get("topName"), stats.get("topValue"),
                    stats.get("bottomName"), stats.get("bottomValue"),
                    stats.get("total"), stats.get("average")
                );

            String insight = chatModel.generate(prompt).trim();

            Map<String, Object> result = new HashMap<>();
            result.put("insight", insight);
            return result;

        } catch (Exception e) {
            Map<String, Object> err = new HashMap<>();
            err.put("error", e.getMessage());
            return err;
        }
    }

    // ── 데이터 통계 계산 (수정 1, 2, 3 통합) ──────────────────────────────────────────
    private Map<String, Object> calculateDataStats(List<Map<String, Object>> data) {
        Map<String, Object> stats = new HashMap<>();

        if (data == null || data.isEmpty()) {
            stats.put("topName", "N/A");
            stats.put("topValue", "0");
            stats.put("bottomName", "N/A");
            stats.put("bottomValue", "0");
            stats.put("total", "0");
            stats.put("average", "0");
            return stats;
        }

        // 수치 컬럼 자동 감지 (숫자값을 가진 첫 번째 컬럼)
        String numericColumnTemp = null;
        if (!data.isEmpty()) {
            Map<String, Object> firstRow = data.get(0);
            for (String key : firstRow.keySet()) {
                Object value = firstRow.get(key);
                if (value instanceof Number) {
                    numericColumnTemp = key;
                    break;
                }
            }
        }

        if (numericColumnTemp == null) {
            stats.put("topName", "N/A");
            stats.put("topValue", "0");
            stats.put("bottomName", "N/A");
            stats.put("bottomValue", "0");
            stats.put("total", "0");
            stats.put("average", "0");
            return stats;
        }

        final String numericColumn = numericColumnTemp;
        // [수정 3] 데이터를 내림차순 정렬 (확실한 1위 찾기)
        List<Map<String, Object>> sortedData = new ArrayList<>(data);
        sortedData.sort((a, b) -> {
            double valA = ((Number) a.getOrDefault(numericColumn, 0)).doubleValue();
            double valB = ((Number) b.getOrDefault(numericColumn, 0)).doubleValue();
            return Double.compare(valB, valA); // 내림차순
        });

        Map<String, Object> topRow = sortedData.get(0);
        Map<String, Object> bottomRow = sortedData.get(sortedData.size() - 1);

        double topValue = ((Number) topRow.get(numericColumn)).doubleValue();
        double bottomValue = ((Number) bottomRow.get(numericColumn)).doubleValue();

        // 행의 첫 번째 텍스트 컬럼을 이름으로 사용
        String topName = getNameFromRow(topRow);
        String bottomName = getNameFromRow(bottomRow);

        // 합계 및 평균 계산
        double total = sortedData.stream()
                .mapToDouble(row -> ((Number) row.getOrDefault(numericColumn, 0)).doubleValue())
                .sum();
        double average = total / sortedData.size();

        stats.put("topName", topName);
        stats.put("topValue", String.format("%,.0f", topValue));
        stats.put("bottomName", bottomName);
        stats.put("bottomValue", String.format("%,.0f", bottomValue));
        stats.put("total", String.format("%,.0f", total));
        stats.put("average", String.format("%,.0f", average));

        return stats;
    }

    // 행에서 이름 추출 (첫 번째 문자열 컬럼 사용)
    private String getNameFromRow(Map<String, Object> row) {
        for (Object value : row.values()) {
            if (value instanceof String) {
                String str = ((String) value).trim();
                if (!str.isEmpty() && !str.matches("\\d+")) {
                    return str;
                }
            }
        }
        return "항목";
    }

    private String recommendChartType(String userQuestion, java.util.List<java.util.Map<String, Object>> data) {

        // 간단한 휴리스틱 기반 차트 타입 추천
        if (userQuestion.contains("합계") || userQuestion.contains("총")) {
            return "kpi";
        }
        if (userQuestion.contains("추세") || userQuestion.contains("시간") || userQuestion.contains("월")) {
            return "line";
        }
        if (userQuestion.contains("비교") || userQuestion.contains("점포") || userQuestion.contains("지점")) {
            return "bar";
        }
        return "bar";
    }
}