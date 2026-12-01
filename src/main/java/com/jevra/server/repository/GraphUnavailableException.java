package com.jevra.server.repository;

/** Neo4j에 연결할 수 없다. ApiExceptionHandler가 503 ProblemDetail로 바꾼다. */
public class GraphUnavailableException extends RuntimeException {

    public GraphUnavailableException(Throwable cause) {
        super("Neo4j is unavailable", cause);
    }
}
