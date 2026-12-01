package com.jevra.server.graph.load;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** JevRA-AI 전처리 결과({@code out/preprocessed/*.json})에서 적재에 쓰는 값만 읽는다. */
public record PreprocessedProfile(String fileId, String memberId, Double careerYears, List<Row> projectRows) {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /** 프로젝트 수행이력 한 행의 기간. 기간이 잘못됐으면 날짜를 비운다. */
    public record Row(String rowId, LocalDate start, LocalDate end, boolean ongoing, Integer durationMonths) {
    }

    public static List<PreprocessedProfile> readAll(Path directory) throws IOException {
        var profiles = new ArrayList<PreprocessedProfile>();
        for (Path file : jsonFiles(directory)) {
            profiles.add(read(MAPPER.readTree(Files.readString(file))));
        }
        return profiles;
    }

    static List<Path> jsonFiles(Path directory) throws IOException {
        try (var files = Files.list(directory)) {
            return files.filter(file -> file.toString().endsWith(".json")).sorted().toList();
        }
    }

    private static PreprocessedProfile read(JsonNode json) {
        var rows = new ArrayList<Row>();
        for (JsonNode row : json.path("project")) {
            rows.add(row(row));
        }
        JsonNode years = json.path("profile_career").path("total_years");
        return new PreprocessedProfile(json.path("file_id").asString(), json.path("member_id").asString(),
                years.isNumber() ? Double.valueOf(years.asDouble()) : null, rows);
    }

    private static Row row(JsonNode row) {
        JsonNode startNode = row.path("start_date");
        JsonNode endNode = row.path("end_date");
        LocalDate start = date(startNode);
        boolean ongoing = endNode.path("ongoing").asBoolean(false);
        LocalDate end = ongoing ? null : date(endNode);
        if (start != null && end != null && end.isBefore(start)) {
            start = null;
            end = null;
        }
        JsonNode months = startNode.path("duration_months");
        if (!months.isNumber()) {
            months = endNode.path("duration_months");
        }
        return new Row(row.path("row_id").asString(), start, end, ongoing,
                months.isNumber() ? Integer.valueOf(months.asInt()) : null);
    }

    private static LocalDate date(JsonNode node) {
        JsonNode value = node.path("value");
        return value.isString() ? LocalDate.parse(value.asString()) : null;
    }
}
