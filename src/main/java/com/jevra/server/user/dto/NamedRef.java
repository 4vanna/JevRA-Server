package com.jevra.server.user.dto;

/** 표준 항목 하나의 ID와 이름 (팀, 직무 등). */
public record NamedRef(String id, String name) {
}
