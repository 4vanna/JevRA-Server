package com.jevra.server.profile.dto;

/** API-054 ({@code POST /api/v1/profile-submissions}) 요청 본문 DTO. */
public record ProfileSubmissionCreateRequest(String markdown) {
}
