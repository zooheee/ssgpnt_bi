package com.bi.bi_tool.admin;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import java.io.*;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

/**
 * table-metadata.yaml 파일을 읽고 쓰는 서비스
 */
@Service
public class MetadataService {

    /**
     * YAML 파일의 실제 파일시스템 경로를 반환합니다.
     * ClassPathResource는 읽기 전용이므로, 쓰기 위해 실제 경로를 찾아야 합니다.
     */
    private Path getYamlPath() throws IOException {
        // 1. target/classes 경로 (빌드 후 실행 시)
        ClassPathResource resource = new ClassPathResource("metadata/table-metadata.yaml");
        if (resource.exists()) {
            try {
                URL url = resource.getURL();
                return Paths.get(url.toURI());
            } catch (Exception e) {
                // URI 변환 실패 시 src/main/resources 경로 시도
            }
        }

        // 2. src/main/resources 경로 (IDE 개발 시)
        String userDir = System.getProperty("user.dir");
        Path srcPath = Paths.get(userDir, "src", "main", "resources", "metadata", "table-metadata.yaml");
        if (Files.exists(srcPath)) {
            return srcPath;
        }

        throw new IOException("table-metadata.yaml 파일을 찾을 수 없습니다. 경로: " + srcPath);
    }

    /**
     * 현재 YAML 파일을 읽어 Map으로 반환
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> loadRaw() throws IOException {
        Yaml yaml = new Yaml();
        Path path = getYamlPath();
        try (InputStream is = Files.newInputStream(path)) {
            Map<String, Object> result = yaml.load(is);
            return result != null ? result : new LinkedHashMap<>();
        }
    }

    /**
     * YAML에 등록된 테이블 목록을 Map (테이블명 대문자 → 메타데이터) 형태로 반환
     */
    @SuppressWarnings("unchecked")
    public Map<String, Map<String, Object>> loadTableMap() throws IOException {
        Map<String, Object> raw = loadRaw();
        Map<String, Map<String, Object>> result = new LinkedHashMap<>();
        List<Map<String, Object>> tables = (List<Map<String, Object>>) raw.get("tables");
        if (tables != null) {
            for (Map<String, Object> table : tables) {
                String name = (String) table.get("name");
                if (name != null) {
                    result.put(name.toUpperCase(), table);
                }
            }
        }
        return result;
    }

    /**
     * 단일 테이블 메타데이터를 YAML에 추가하거나 업데이트합니다.
     */
    @SuppressWarnings("unchecked")
    public void saveTable(Map<String, Object> tableData) throws IOException {
        Map<String, Object> raw = loadRaw();
        List<Map<String, Object>> tables = (List<Map<String, Object>>) raw.get("tables");
        if (tables == null) {
            tables = new ArrayList<>();
            raw.put("tables", tables);
        }

        String newName = ((String) tableData.get("name")).toUpperCase();

        // 기존에 같은 이름이 있으면 교체, 없으면 추가
        boolean found = false;
        for (int i = 0; i < tables.size(); i++) {
            String existingName = ((String) tables.get(i).get("name")).toUpperCase();
            if (existingName.equals(newName)) {
                tables.set(i, tableData);
                found = true;
                break;
            }
        }
        if (!found) {
            tables.add(tableData);
        }

        writeYaml(raw);
    }

    /**
     * YAML에서 특정 테이블을 삭제합니다.
     */
    @SuppressWarnings("unchecked")
    public void removeTable(String tableName) throws IOException {
        Map<String, Object> raw = loadRaw();
        List<Map<String, Object>> tables = (List<Map<String, Object>>) raw.get("tables");
        if (tables != null) {
            tables.removeIf(t -> tableName.equalsIgnoreCase((String) t.get("name")));
            raw.put("tables", tables);
        }
        writeYaml(raw);
    }

    /**
     * Map을 YAML 파일로 직렬화하여 저장
     */
    private void writeYaml(Map<String, Object> data) throws IOException {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setPrettyFlow(true);
        options.setIndent(2);
        options.setWidth(120);

        Yaml yaml = new Yaml(options);

        // 1. 먼저 target/classes 경로에 씀 (런타임에서 즉시 반영)
        ClassPathResource resource = new ClassPathResource("metadata/table-metadata.yaml");
        if (resource.exists()) {
            try {
                Path targetPath = Paths.get(resource.getURL().toURI());
                try (Writer writer = Files.newBufferedWriter(targetPath)) {
                    yaml.dump(data, writer);
                }
            } catch (Exception ignored) {}
        }

        // 2. src/main/resources 경로에도 씀 (소스 영구 반영)
        String userDir = System.getProperty("user.dir");
        Path srcPath = Paths.get(userDir, "src", "main", "resources", "metadata", "table-metadata.yaml");
        if (Files.exists(srcPath.getParent())) {
            try (Writer writer = Files.newBufferedWriter(srcPath)) {
                yaml.dump(data, writer);
            }
        }
    }
}
