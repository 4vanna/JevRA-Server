package com.jevra.server.auth.dto;

import com.jevra.server.user.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SignupRequest(
        @NotBlank @Email @Size(max = 255) String email,
        // BCrypt는 72바이트까지만 사용하므로 최대 길이를 제한한다.
        @NotBlank @Size(min = 8, max = 72) String password,
        @NotBlank @Size(max = 100) String name,
        @NotNull Role role,
        @Size(max = 20) String employeeId
) {
}
