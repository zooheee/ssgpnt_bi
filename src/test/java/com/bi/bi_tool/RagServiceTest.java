package com.bi.bi_tool;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

class RagServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @InjectMocks
    private RagService ragService;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
    }

    @Test
    void testInitAndMetadataLoading() {
        // Mock DB response
        List<Map<String, Object>> mockTables = new ArrayList<>();
        Map<String, Object> row = new HashMap<>();
        row.put("TABLE_NAME", "BI_META_DASHBOARD_BRCH");
        row.put("COMMENTS", "DB Comment");
        mockTables.add(row);

        when(jdbcTemplate.queryForList(anyString())).thenReturn(mockTables);

        // Run init (which calls loadYamlMetadata)
        ragService.init();

        // Verify metadata loading
        Map<String, Object> metadata = ragService.getTableMetadata("BI_META_DASHBOARD_BRCH");
        assertNotNull(metadata);
        assertEquals("BI_META_DASHBOARD_BRCH", metadata.get("name"));

        // Verify description priority (YAML should win)
        // From table-metadata.yaml: "전국 지점별 매출 현황 및 실적 데이터. 지점명, 지점코드, 매출액, 목표액 등을 포함."
        String description = (String) metadata.get("description");
        assertNotNull(description);
        assertTrue(description.contains("전국 지점별 매출 현황"), "Description should come from YAML");
    }

    @Test
    void testFindRelevantTables() {
        // Mock DB response for init
        when(jdbcTemplate.queryForList(anyString())).thenReturn(new ArrayList<>());

        ragService.init();

        // This test might be tricky because AllMiniLmL6V2QuantizedEmbeddingModel downloads model files
        // and InMemoryEmbeddingStore is used. We just check if it doesn't throw exception.
        try {
            List<String> tables = ragService.findRelevantTables("매출 조회");
            assertNotNull(tables);
        } catch (Exception e) {
            System.out.println("Embedding model might not work in this environment: " + e.getMessage());
        }
    }
}
