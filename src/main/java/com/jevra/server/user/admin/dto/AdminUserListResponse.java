package com.jevra.server.user.admin.dto;

import java.util.List;

public record AdminUserListResponse(List<AdminUserItem> items, int page, int size, long totalElements) {
}
