package com.bi.bi_tool;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.allminilml6v2q.AllMiniLmL6V2QuantizedEmbeddingModel;
import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class RagService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ChatLanguageModel chatModel; // LLM 재순위화용 추가

    // 벡터 저장소 (메모리에 저장)
    private EmbeddingStore<TextSegment> embeddingStore;
    // 임베딩 모델 (텍스트 -> 벡터 변환기)
    private EmbeddingModel embeddingModel;

    // YAML 메타데이터 저장용
    private Map<String, Map<String, Object>> tableMetadataMap = new HashMap<>();

    // DB에서 조회한 컬럼 메타데이터 저장용 (테이블명 -> 컬럼 리스트)
    private Map<String, List<Map<String, Object>>> tableColumnMetadataMap = new HashMap<>();

    @PostConstruct
    public void init() {
        // 1. 모델과 저장소 초기화
        this.embeddingModel = new AllMiniLmL6V2QuantizedEmbeddingModel();
        this.embeddingStore = new InMemoryEmbeddingStore<>();

        System.out.println("=== [RAG] 테이블 정보 임베딩 시작 ===");

        // 2. 외부 메타데이터(YAML) 로드
        loadYamlMetadata();

        // [추가] YAML에 정의된 테이블이 없으면 종료
        if (tableMetadataMap.isEmpty()) {
            System.out.println("=== [RAG] YAML에 정의된 테이블이 없어 임베딩을 스킵합니다. ===");
            return;
        }

        // 3. DB에서 YAML에 정의된 테이블 및 컬럼 정보 상세 조회
        // Oracle IN 절 제한을 고려하여 파라미터화 처리 (테이블명이 대문자임을 보장)
        List<String> targetTables = tableMetadataMap.keySet().stream()
                .map(String::toUpperCase)
                .collect(Collectors.toList());

        String placeholders = targetTables.stream()
                .map(t -> "?")
                .collect(Collectors.joining(", "));

        // [개선] ALL_TAB_COLUMNS 등을 사용하여 View 및 타 스키마 테이블 지원
        // 테이블 코멘트와 컬럼 정보를 한꺼번에 가져옴
        String sql = String.format("""
            SELECT
                T.TABLE_NAME,
                T.COLUMN_NAME,
                T.DATA_TYPE,
                C.COMMENTS as COLUMN_COMMENT,
                TC.COMMENTS as TABLE_COMMENT
            FROM ALL_TAB_COLUMNS T
            JOIN ALL_TAB_COMMENTS TC ON T.OWNER = TC.OWNER AND T.TABLE_NAME = TC.TABLE_NAME
            LEFT JOIN ALL_COL_COMMENTS C ON T.OWNER = C.OWNER AND T.TABLE_NAME = C.TABLE_NAME AND T.COLUMN_NAME = C.COLUMN_NAME
            WHERE T.TABLE_NAME IN (%s)
            ORDER BY T.TABLE_NAME, T.COLUMN_ID
        """, placeholders);

        List<Map<String, Object>> allColumns = jdbcTemplate.queryForList(sql, targetTables.toArray());

        // 테이블별로 그룹화 및 임베딩 텍스트 생성용 맵 구성
        Map<String, String> tableFullDescriptions = new HashMap<>();
        Map<String, String> tableComments = new HashMap<>();

        for (Map<String, Object> row : allColumns) {
            String tName = ((String) row.get("TABLE_NAME")).toUpperCase();
            String cName = (String) row.get("COLUMN_NAME");
            String cType = (String) row.get("DATA_TYPE");
            String cComment = (String) row.get("COLUMN_COMMENT");
            String tComment = (String) row.get("TABLE_COMMENT");

            // 컬럼 메타데이터 저장
            tableColumnMetadataMap.computeIfAbsent(tName, k -> new ArrayList<>()).add(row);
            tableComments.put(tName, tComment != null ? tComment : "");
        }

        // 임베딩용 설명 텍스트 빌드
        for (String tName : tableColumnMetadataMap.keySet()) {
            StringBuilder sb = new StringBuilder();
            sb.append("Table: ").append(tName).append(" (").append(tableComments.get(tName)).append(")\n");
            sb.append("Columns: ");

            List<Map<String, Object>> cols = tableColumnMetadataMap.get(tName);
            String colInfo = cols.stream()
                    .map(c -> c.get("COLUMN_NAME") + "(" + (c.get("COLUMN_COMMENT") != null ? c.get("COLUMN_COMMENT") : "no comment") + ")")
                    .collect(Collectors.joining(", "));
            sb.append(colInfo);

            tableFullDescriptions.put(tName, sb.toString());
        }

        // 4. YAML 리스트를 기준으로 정교한 임베딩 수행 (Granular Embedding)
        for (String tableName : tableMetadataMap.keySet()) {
            String upperTableName = tableName.toUpperCase();
            Map<String, Object> meta = tableMetadataMap.get(tableName);

            // (1) Table Level Embedding: 테이블명과 전체 설명
            String tableDesc = (String) meta.getOrDefault("description", "");
            String tableText = "Table: " + upperTableName + " (Description: " + tableDesc + ")";
            embedAndStore(tableText, tableName, "table");

            // (2) Column Level Embedding: 컬럼별 상세 정보 (동의어 포함)
            List<Map<String, Object>> yamlCols = (List<Map<String, Object>>) meta.get("columns");
            if (yamlCols != null) {
                for (Map<String, Object> yCol : yamlCols) {
                    String colName = (String) yCol.get("name");
                    List<String> synonyms = (List<String>) yCol.get("synonyms");
                    String colDesc = (String) yCol.get("description");

                    StringBuilder colText = new StringBuilder();
                    colText.append("Table: ").append(upperTableName).append(", Column: ").append(colName);
                    if (colDesc != null) colText.append(" (").append(colDesc).append(")");
                    if (synonyms != null && !synonyms.isEmpty()) {
                        colText.append(" Related keywords: ").append(String.join(", ", synonyms));
                    }
                    embedAndStore(colText.toString(), tableName, "column");

                    // (3) Code Level Embedding: 코드값 정보
                    if (yCol.containsKey("codes")) {
                        Map<String, String> codes = (Map<String, String>) yCol.get("codes");
                        for (Map.Entry<String, String> codeEntry : codes.entrySet()) {
                            String codeValue = codeEntry.getKey();
                            String codeName = codeEntry.getValue();
                            String codeText = String.format("Table: %s, Column: %s, Code: %s, Meaning: %s",
                                    upperTableName, colName, codeValue, codeName);
                            embedAndStore(codeText, tableName, "code");
                        }
                    }
                }
            }
        }

        System.out.println("=== [RAG] " + tableMetadataMap.size() + "개 테이블에 대해 다층 임베딩 완료 ===");
    }

    /**
     * YAML 메타데이터가 변경된 후 임베딩을 재초기화합니다.
     * 관리자 UI에서 메타데이터 저장 후 호출됩니다.
     */
    public synchronized void reload() {
        System.out.println("=== [RAG] 메타데이터 변경 감지 - 재임베딩 시작 ===");
        tableMetadataMap.clear();
        tableColumnMetadataMap.clear();
        embeddingStore = new InMemoryEmbeddingStore<>();
        init();
        System.out.println("=== [RAG] 재임베딩 완료 ===");
    }

    private void embedAndStore(String text, String tableName, String type) {
        if (text == null || text.isEmpty()) return;
        TextSegment segment = TextSegment.from(text, dev.langchain4j.data.document.Metadata.from("table", tableName).add("type", type));
        embeddingStore.add(embeddingModel.embed(segment).content(), segment);
    }

    private void loadYamlMetadata() {
        try {
            Yaml yaml = new Yaml();
            ClassPathResource resource = new ClassPathResource("metadata/table-metadata.yaml");
            try (InputStream inputStream = resource.getInputStream()) {
                Map<String, Object> obj = yaml.load(inputStream);
                List<Map<String, Object>> tables = (List<Map<String, Object>>) obj.get("tables");
                if (tables != null) {
                    for (Map<String, Object> table : tables) {
                        String name = (String) table.get("name");
                        if (name != null) {
                            tableMetadataMap.put(name.toUpperCase(), table);
                        }
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("Failed to load table-metadata.yaml: " + e.getMessage());
        }
    }

    // 메타데이터 조회 API
    public Map<String, Object> getTableMetadata(String tableName) {
        if (tableName == null) return null;
        return tableMetadataMap.get(tableName.toUpperCase());
    }

    // DB 컬럼 정보 조회 API
    public List<Map<String, Object>> getTableColumns(String tableName) {
        if (tableName == null) return Collections.emptyList();
        return tableColumnMetadataMap.getOrDefault(tableName.toUpperCase(), Collections.emptyList());
    }

    /**
     * 사용자의 질문을 검색에 최적화된 키워드로 확장합니다.
     */
    private String expandQuery(String question) {
        String prompt = String.format("""
            사용자의 질문에서 데이터베이스 테이블 및 컬럼 검색을 위한 핵심 키워드와 유사어를 추출해줘.
            질문의 의도를 파악해서, 메타데이터 검색에 도움이 될만한 비즈니스 용어나 동의어를 나열해.

            [예시]
            질문: "신규회원수 보여줘"
            응답: 신규회원수, 신규가입자수, 가입 인원, 신규 가입, MEMBER_CNT, ISSUE_MEMBER_CNT

            질문: "가맹점 매출 트렌드"
            응답: 가맹점, 매출, 트렌드, 추이, 변화, 매출액, 실적, 37001

            [사용자 질문]
            %s

            응답은 다른 설명 없이 핵심 키워드들을 콤마(,)로 구분해서 한 줄로 출력해.
            """, question);

        try {
            String expanded = chatModel.generate(prompt).trim();
            System.out.println("=== [Expanded Query] === " + expanded);
            return expanded;
        } catch (Exception e) {
            System.err.println("Query expansion failed: " + e.getMessage());
            return question; // 실패 시 원문 반환
        }
    }

    // 질문과 관련된 테이블 이름 찾기
    public List<String> findRelevantTables(String question) {
        System.out.println("=== [question] " + question + " ===");

        // 0. 질의 확장 (Query Expansion)
        String expandedQuery = expandQuery(question);
        String searchTarget = question + ", " + expandedQuery;

        // 1. 키워드 매칭 (하이브리드 검색)
        java.util.Set<String> keywordMatchedTables = new java.util.HashSet<>();
        for (Map.Entry<String, Map<String, Object>> entry : tableMetadataMap.entrySet()) {
            String tableName = entry.getKey();
            Map<String, Object> meta = entry.getValue();

            // 원문 또는 확장 쿼리에 테이블명이 포함되어 있는지 확인
            if (searchTarget.toUpperCase().contains(tableName.toUpperCase())) {
                keywordMatchedTables.add(tableName);
            }

            List<String> synonyms = (List<String>) meta.get("synonyms");
            if (synonyms != null) {
                for (String synonym : synonyms) {
                    if (searchTarget.contains(synonym)) {
                        keywordMatchedTables.add(tableName);
                    }
                }
            }
        }

        // 2. 벡터 검색 (상위 20개 후보 추출)
        dev.langchain4j.data.embedding.Embedding questionEmbedding = embeddingModel.embed(searchTarget).content();
        EmbeddingSearchRequest searchRequest = EmbeddingSearchRequest.builder()
                .queryEmbedding(questionEmbedding)
                .maxResults(20)      // 후보군을 더 넉넉히 가져옴
                .minScore(0.35)      // 임계값
                .build();

        EmbeddingSearchResult<TextSegment> vectorResult = embeddingStore.search(searchRequest);

        // 3. 벡터 검색 후보 리스트 구성
        List<String> candidateTableNames = vectorResult.matches().stream()
                .filter(m -> m.score() >= 0.4) // 확실히 관련 있는 것 위주
                .map(m -> m.embedded().metadata().getString("table"))
                .distinct()
                .collect(Collectors.toList());

        // 하위 점수라도 특정 타입(code)이면 포함
        vectorResult.matches().stream()
                .filter(m -> m.score() < 0.4 && "code".equals(m.embedded().metadata().getString("type")))
                .map(m -> m.embedded().metadata().getString("table"))
                .forEach(t -> {
                    if (!candidateTableNames.contains(t)) candidateTableNames.add(t);
                });

        // 키워드 매칭된 것도 후보에 합침
        for (String kt : keywordMatchedTables) {
            if (!candidateTableNames.contains(kt)) candidateTableNames.add(kt);
        }

        if (candidateTableNames.isEmpty()) return Collections.emptyList();

        // 4. LLM 재순위화 (Reranking)
        StringBuilder candidatesPrompt = new StringBuilder();
        for (String tName : candidateTableNames) {
            String desc = "";
            Map<String, Object> meta = getTableMetadata(tName);
            if (meta != null) {
                desc = (String) meta.get("description");
            }
            candidatesPrompt.append("- ").append(tName.toUpperCase()).append(": ").append(desc).append("\n");
        }

        String rerankPrompt = String.format("""
            사용자의 질문에 답변하기 위해 데이터베이스에서 조회해야 할 테이블을 선정해줘.
            동의어나 유사한 의미를 가진 용어(예: 회원=가입자, 매출=실적, 매장=점포)를 충분히 고려해서 판단해.

            [사용자 질문]
            %s

            [확장 키워드]
            %s

            [후보 테이블 목록]
            %s

            위 목록 중에서 질문과 관련이 깊은 테이블명만 골라서 콤마(,)로 구분해 출력해줘.
            다른 설명 없이 오직 테이블명만 출력해. (예: TABLE1, TABLE2)
            관련된 테이블이 없으면 NONE이라고 출력해.
            """, question, expandedQuery, candidatesPrompt.toString());

        String llmResponse = chatModel.generate(rerankPrompt).trim();
        System.out.println("=== [LLM Reranking Response] === " + llmResponse);

        if (llmResponse.equalsIgnoreCase("NONE")) {
            return keywordMatchedTables.stream().collect(Collectors.toList());
        }

        // 5. 최종 결과 정제
        List<String> finalTables = Arrays.stream(llmResponse.split(","))
                .map(String::trim)
                .filter(candidateTableNames::contains) // 후보군에 있는 것만 인정
                .distinct()
                .collect(Collectors.toList());

        // 키워드 매칭된 것은 안전하게 포함
        for (String kt : keywordMatchedTables) {
            if (!finalTables.contains(kt)) finalTables.add(kt);
        }

        return finalTables;
    }
}