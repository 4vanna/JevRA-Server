package com.jevra.server.profile;

/** API-053 최신 경력 Markdown 출처 구분. */
public enum LatestMarkdownSource {
    /** 현재 진행 중인 제출 건({@code SUBMITTED} 또는 {@code REVISION_REQUESTED}) 본문. */
    SUBMISSION,
    /** 현재 승인(활성)된 {@code profile_file}의 S3 원본 본문. */
    APPROVED,
    /** 진행 중 제출 건과 승인된 경력 파일이 모두 없는 신규 구성원. */
    NONE
}
