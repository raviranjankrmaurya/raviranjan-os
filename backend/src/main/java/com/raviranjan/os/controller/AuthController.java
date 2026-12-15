package com.raviranjan.os.controller;

import com.raviranjan.os.common.ApiResponse;
import com.raviranjan.os.dto.auth.AuthResponse;
import com.raviranjan.os.dto.auth.LoginRequest;
import com.raviranjan.os.dto.auth.PasswordChangeRequest;
import com.raviranjan.os.dto.auth.TokenRefreshRequest;
import com.raviranjan.os.service.AuthService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication", description = "Admin authentication, database OTP verification, and credential lifecycle endpoints")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    @Operation(summary = "Authenticate admin with username and password")
    public ResponseEntity<ApiResponse<AuthResponse>> login(@Valid @RequestBody LoginRequest request) {
        AuthResponse response = authService.login(request);
        return ResponseEntity.ok(ApiResponse.success("Authentication successful", response));
    }

    @PostMapping("/refresh")
    @Operation(summary = "Refresh expired JWT access token using refresh token")
    public ResponseEntity<ApiResponse<AuthResponse>> refresh(@Valid @RequestBody TokenRefreshRequest request) {
        AuthResponse response = authService.refreshToken(request.getRefreshToken());
        return ResponseEntity.ok(ApiResponse.success("Token refreshed successfully", response));
    }


    @GetMapping("/me")
    @Operation(summary = "Get current authenticated admin user info from Neon DB")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getCurrentAdmin(org.springframework.security.core.Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return ResponseEntity.status(401).body(ApiResponse.error("Unauthorized"));
        }
        Object principal = authentication.getPrincipal();
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        if (principal instanceof com.raviranjan.os.security.UserPrincipal) {
            com.raviranjan.os.security.UserPrincipal userPrincipal = (com.raviranjan.os.security.UserPrincipal) principal;
            data.put("id", userPrincipal.getId());
            data.put("username", userPrincipal.getUsername());
            data.put("email", userPrincipal.getEmail());
            data.put("roles", authentication.getAuthorities().stream().map(org.springframework.security.core.GrantedAuthority::getAuthority).toList());
        } else {
            data.put("username", authentication.getName());
            data.put("roles", authentication.getAuthorities().stream().map(org.springframework.security.core.GrantedAuthority::getAuthority).toList());
        }
        return ResponseEntity.ok(ApiResponse.success(data));
    }

    @GetMapping("/credential-metadata")
    @Operation(summary = "Get admin credential update timestamp and verification metadata from Neon DB")
    public ResponseEntity<ApiResponse<Map<String, Object>>> getCredentialMetadata(Principal principal) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ApiResponse.error("Unauthorized"));
        }
        return ResponseEntity.ok(ApiResponse.success(authService.getCredentialMetadata(principal.getName())));
    }

    @PostMapping("/request-otp")
    @Operation(summary = "Generate and store a 6-digit OTP in Neon DB after verifying admin email & mobile number")
    public ResponseEntity<ApiResponse<Map<String, Object>>> requestOtp(@RequestBody Map<String, String> body) {
        return ResponseEntity.status(HttpStatus.GONE)
                .body(ApiResponse.error("OTP recovery is disabled until a verified email/SMS delivery provider is configured."));
    }

    @PostMapping("/reset-credentials")
    @Operation(summary = "Verify database OTP and update admin username and password in Neon DB")
    public ResponseEntity<ApiResponse<Map<String, Object>>> resetCredentialsWithOtp(@RequestBody Map<String, String> body) {
        return ResponseEntity.status(HttpStatus.GONE)
                .body(ApiResponse.error("OTP recovery is disabled until a verified email/SMS delivery provider is configured."));
    }

    @PostMapping("/change-password")
    @Operation(summary = "Change admin username & password (supports OTP verification)")
    public ResponseEntity<ApiResponse<Map<String, Object>>> changePassword(
            @Valid @RequestBody PasswordChangeRequest request,
            Principal principal
    ) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ApiResponse.error("Unauthorized"));
        }
        authService.changePassword(principal.getName(), request);
        String metadataUsername = request.getNewUsername() != null && !request.getNewUsername().isBlank() ? request.getNewUsername().trim() : principal.getName();
        return ResponseEntity.ok(ApiResponse.success("Password updated successfully", authService.getCredentialMetadata(metadataUsername)));
    }
}
