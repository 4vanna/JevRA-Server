package com.jevra.server.profile.storage;

/**
 * 경력 파일 원본 저장소.
 *
 * <p>배포 환경은 S3({@link S3ProfileFileStorage}), 로컬 개발과 테스트는 파일 시스템({@link LocalProfileFileStorage})을 쓴다.
 * 어떤 구현을 쓸지는 {@code jevra.storage.type}으로 정한다. 호출하는 쪽은 구현을 몰라도 된다.
 *
 * <p>저장 키는 {@code <prefix>/<employeeId>/<fileId>.md} 형태이며, DB에는 이 키를 저장해 두고 조회·삭제에 쓴다.
 */
public interface ProfileFileStorage {

    /**
     * 원본을 저장하고 저장 키를 돌려준다. 같은 키가 있으면 덮어쓴다.
     */
    String save(String employeeId, String fileId, byte[] content);

    /**
     * 저장 키로 원본을 읽는다.
     *
     * @throws ProfileFileNotFoundException 키에 해당하는 파일이 없을 때
     */
    byte[] load(String storageKey);

    /**
     * 저장 키로 원본을 지운다. 없는 키여도 오류를 내지 않는다.
     */
    void delete(String storageKey);
}
