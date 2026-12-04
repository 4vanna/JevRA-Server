package com.jevra.server.service;

import com.jevra.server.dto.GraphSearchRequest;
import jakarta.validation.Validator;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.FlashMap;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;
import tools.jackson.databind.json.JsonMapper;

/**
 * 그래프 검색을 HTTP 주소 없이 {@link GraphSearchService}로 직접 호출한다 (#121, JEV-175).
 *
 * <p>검색은 챗봇 질의({@code POST /api/v1/chat}) 안에서만 쓰이므로 HTTP 주소가 없다. 테스트는 AI가 만든 query JSON을
 * 그대로 읽고 검증해 서비스를 부르고, 응답 JSON을 {@link ResultActions}로 감싸 {@code jsonPath} 단언을 그대로 쓴다.
 * 검증 실패와 {@link ResponseStatusException}은 그 상태 코드로, 성공은 {@code 200}으로 나타낸다.
 */
public final class GraphSearchCall {
    private final GraphSearchService service;
    private final JsonMapper mapper;
    private final Validator validator;

    public GraphSearchCall(GraphSearchService service, JsonMapper mapper, Validator validator) {
        this.service = service;
        this.mapper = mapper;
        this.validator = validator;
    }

    public ResultActions search(Viewer viewer, String body) {
        var response = new MockHttpServletResponse();
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        try {
            GraphSearchRequest request = mapper.readValue(body, GraphSearchRequest.class);
            if (!validator.validate(request).isEmpty()) {
                response.setStatus(HttpStatus.BAD_REQUEST.value());
            } else {
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.getWriter().write(mapper.writeValueAsString(service.search(request, viewer)));
                response.setStatus(HttpStatus.OK.value());
            }
        } catch (ResponseStatusException e) {
            response.setStatus(e.getStatusCode().value());
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
        return actions(result(response));
    }

    private static ResultActions actions(MvcResult result) {
        return new ResultActions() {
            @Override
            public ResultActions andExpect(org.springframework.test.web.servlet.ResultMatcher matcher) throws Exception {
                matcher.match(result);
                return this;
            }

            @Override
            public ResultActions andDo(org.springframework.test.web.servlet.ResultHandler handler) throws Exception {
                handler.handle(result);
                return this;
            }

            @Override
            public MvcResult andReturn() {
                return result;
            }
        };
    }

    private static MvcResult result(MockHttpServletResponse response) {
        var request = new MockHttpServletRequest();
        return new MvcResult() {
            @Override
            public MockHttpServletRequest getRequest() {
                return request;
            }

            @Override
            public MockHttpServletResponse getResponse() {
                return response;
            }

            @Override
            public Object getHandler() {
                return null;
            }

            @Override
            public HandlerInterceptor[] getInterceptors() {
                return new HandlerInterceptor[0];
            }

            @Override
            public ModelAndView getModelAndView() {
                return null;
            }

            @Override
            public Exception getResolvedException() {
                return null;
            }

            @Override
            public FlashMap getFlashMap() {
                return new FlashMap();
            }

            @Override
            public Object getAsyncResult() {
                return null;
            }

            @Override
            public Object getAsyncResult(long timeToWait) {
                return null;
            }
        };
    }
}
