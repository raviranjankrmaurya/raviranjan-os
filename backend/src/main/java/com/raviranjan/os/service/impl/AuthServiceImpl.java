package com.raviranjan.os.service.impl;

import com.raviranjan.os.domain.entity.AdminCredentialOtp;
import com.raviranjan.os.domain.entity.AdminUser;
import com.raviranjan.os.domain.entity.AuditLog;
import com.raviranjan.os.dto.auth.AuthResponse;
import com.raviranjan.os.dto.auth.LoginRequest;
import com.raviranjan.os.dto.auth.PasswordChangeRequest;
import com.raviranjan.os.exception.BadRequestException;
import com.raviranjan.os.exception.ResourceNotFoundException;
import com.raviranjan.os.exception.UnauthorizedException;
import com.raviranjan.os.repository.AdminCredentialOtpRepository;
import com.raviranjan.os.repository.AdminUserRepository;
import com.raviranjan.os.repository.AuditLogRepository;
import com.raviranjan.os.security.JwtTokenProvider;
import com.raviranjan.os.security.UserPrincipal;
import com.raviranjan.os.service.AuthService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.concurrent.ConcurrentHashMap;

@Service
@Transactional
public class AuthServiceImpl implements AuthService {

    @SuppressWarnings("unused")
    private final AuthenticationManager authenticationManager;
    private final JwtTokenProvider tokenProvider;
    private final AdminUserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    @Autowired(required = false)
    private AdminCredentialOtpRepository otpRepository;

    @Autowired(required = false)
    private AuditLogRepository auditLogRepository;

    private final SecureRandom secureRandom = new SecureRandom();

    public AuthServiceImpl(
            AuthenticationManager authenticationManager,
            JwtTokenProvider tokenProvider,
            AdminUserRepository userRepository,
            PasswordEncoder passwordEncoder
    ) {
        this.authenticationManager = authenticationManager;
        this.tokenProvider = tokenProvider;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
    }

    // In-memory rate limiting to protect against brute-force attacks
    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final long LOCKOUT_DURATION_MS = 15 * 60 * 1000L; // 15 minutes lockout
    private static final Map<String, LoginAttemptInfo> LOGIN_ATTEMPTS = new ConcurrentHashMap<>();

    private static final int MAX_OTP_REQUESTS = 3;
    private static final long OTP_WINDOW_MS = 10 * 60 * 1000L; // 10 minutes window
    private static final Map<String, OtpAttemptInfo> OTP_ATTEMPTS = new ConcurrentHashMap<>();

    private static class LoginAttemptInfo {
        int attempts;
        long lastAttemptTime;
        LoginAttemptInfo(int attempts, long lastAttemptTime) {
            this.attempts = attempts;
            this.lastAttemptTime = lastAttemptTime;
        }
    }

    private static class OtpAttemptInfo {
        int requests;
        long windowStartTime;
        OtpAttemptInfo(int requests, long windowStartTime) {
            this.requests = requests;
            this.windowStartTime = windowStartTime;
        }
    }

    private void checkLoginRateLimit(String key) {
        if (key == null || key.isBlank()) key = "default";
        String normalizedKey = key.trim().toLowerCase();
        LoginAttemptInfo info = LOGIN_ATTEMPTS.get(normalizedKey);
        if (info != null) {
            long elapsed = System.currentTimeMillis() - info.lastAttemptTime;
            if (elapsed < LOCKOUT_DURATION_MS && info.attempts >= MAX_FAILED_ATTEMPTS) {
                long minutesLeft = Math.max(1, (LOCKOUT_DURATION_MS - elapsed) / 60000L);
                throw new BadRequestException("Too many failed login attempts. Account temporarily locked for " + minutesLeft + " more minute(s) to protect against brute-force attacks.");
            } else if (elapsed >= LOCKOUT_DURATION_MS) {
                LOGIN_ATTEMPTS.remove(normalizedKey);
            }
        }
    }

    private void recordFailedLogin(String key) {
        if (key == null || key.isBlank()) key = "default";
        String normalizedKey = key.trim().toLowerCase();
        long now = System.currentTimeMillis();
        LOGIN_ATTEMPTS.compute(normalizedKey, (k, existing) -> {
            if (existing == null || (now - existing.lastAttemptTime) >= LOCKOUT_DURATION_MS) {
                return new LoginAttemptInfo(1, now);
            } else {
                return new LoginAttemptInfo(existing.attempts + 1, now);
            }
        });
    }

    private void recordSuccessfulLogin(String key) {
        if (key != null && !key.isBlank()) {
            LOGIN_ATTEMPTS.remove(key.trim().toLowerCase());
        }
    }

    private void checkAndRecordOtpRateLimit(String email) {
        String key = email != null ? email.trim().toLowerCase() : "default";
        long now = System.currentTimeMillis();
        OtpAttemptInfo info = OTP_ATTEMPTS.get(key);
        if (info != null) {
            long elapsed = now - info.windowStartTime;
            if (elapsed < OTP_WINDOW_MS) {
                if (info.requests >= MAX_OTP_REQUESTS) {
                    long minutesLeft = Math.max(1, (OTP_WINDOW_MS - elapsed) / 60000L);
                    throw new BadRequestException("Too many OTP requests. Please wait " + minutesLeft + " minute(s) before requesting another OTP.");
                }
                info.requests++;
            } else {
                OTP_ATTEMPTS.put(key, new OtpAttemptInfo(1, now));
            }
        } else {
            OTP_ATTEMPTS.put(key, new OtpAttemptInfo(1, now));
        }
    }

    @Override
    public AuthResponse login(LoginRequest request) {
        String inputUser = request.getUsername() != null ? request.getUsername().trim() : "";
        // Passwords are opaque secrets: do not trim or otherwise normalize them.
        String inputPass = request.getPassword() != null ? request.getPassword() : "";
        checkLoginRateLimit(inputUser);

        AdminUser user = userRepository.findAll().stream()
                .filter(candidate -> candidate.getDeletedAt() == null && candidate.isActive())
                .filter(candidate -> inputUser.equalsIgnoreCase(candidate.getUsername())
                        || inputUser.equalsIgnoreCase(candidate.getEmail())
                        || (candidate.getRecoveryEmail() != null
                            && inputUser.equalsIgnoreCase(candidate.getRecoveryEmail())))
                .findFirst()
                .orElse(null);

        boolean passwordValid = false;
        if (user != null && user.getPasswordHash() != null && !user.getPasswordHash().isBlank()) {
            try {
                passwordValid = passwordEncoder.matches(inputPass, user.getPasswordHash());
            } catch (IllegalArgumentException ignored) {
                // Malformed legacy hashes are treated as invalid credentials.
            }
        }
        if (!passwordValid) {
            recordFailedLogin(inputUser);
            throw new org.springframework.security.authentication.BadCredentialsException("Invalid username or password");
        }

        recordSuccessfulLogin(inputUser);
        user.setLastLoginAt(Instant.now());
        userRepository.save(user);

        UserPrincipal userPrincipal = UserPrincipal.create(user);
        Authentication authentication = new UsernamePasswordAuthenticationToken(
                userPrincipal, null, userPrincipal.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(authentication);

        String accessToken = tokenProvider.generateAccessToken(authentication);
        String refreshToken = tokenProvider.generateRefreshToken(userPrincipal);
        List<String> roles = userPrincipal.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.toList());

        return new AuthResponse(accessToken, refreshToken, userPrincipal.getUsername(),
                userPrincipal.getEmail(), roles);
    }

    @Override
    public AuthResponse refreshToken(String refreshToken) {
        if (!tokenProvider.validateToken(refreshToken)) {
            throw new UnauthorizedException("Invalid or expired refresh token");
        }

        final UUID userId;
        try {
            userId = UUID.fromString(tokenProvider.getUserIdFromJWT(refreshToken));
        } catch (IllegalArgumentException ex) {
            throw new UnauthorizedException("Invalid refresh token identity");
        }

        AdminUser user = userRepository.findById(userId)
                .filter(candidate -> candidate.getDeletedAt() == null && candidate.isActive())
                .orElseThrow(() -> new UnauthorizedException("User not found or inactive"));

        UserPrincipal principal = UserPrincipal.create(user);
        Authentication auth = new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
        String newAccessToken = tokenProvider.generateAccessToken(auth);
        String newRefreshToken = tokenProvider.generateRefreshToken(principal);
        List<String> roles = principal.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.toList());

        return new AuthResponse(newAccessToken, newRefreshToken, user.getUsername(), user.getEmail(), roles);
    }

    @Override
    public Map<String, Object> requestCredentialOtp(String email, String mobileNumber, String purpose) {
        throw new UnauthorizedException("OTP recovery is disabled until verified email/SMS delivery is configured.");
    }

    @Override
    public Map<String, Object> verifyOtpAndUpdateCredentials(
            String email, String mobileNumber, String otpCode, String newUsername, String newPassword) {
        throw new UnauthorizedException("OTP recovery is disabled until verified email/SMS delivery is configured.");
    }

    @Override
    public Map<String, Object> getCredentialMetadata(String username) {
        AdminUser user = userRepository.findByUsernameAndDeletedAtIsNull(username)
                .or(() -> userRepository.findByEmailAndDeletedAtIsNull(username))
                .filter(candidate -> candidate.isActive())
                .orElseThrow(() -> new UnauthorizedException("Account not found or inactive"));

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("verified", true);
        meta.put("status", "ACTIVE");
        meta.put("roles", UserPrincipal.create(user).getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).collect(Collectors.toList()));
        Instant updated = user.getCredentialsUpdatedAt() != null ? user.getCredentialsUpdatedAt() : user.getUpdatedAt();
        meta.put("credentialsUpdatedAt", updated != null ? updated.toString() : null);
        return meta;
    }

    @Override
    public void changePassword(String username, PasswordChangeRequest request) {
        AdminUser user = userRepository.findByUsernameAndDeletedAtIsNull(username)
                .or(() -> userRepository.findByEmailAndDeletedAtIsNull(username))
                .filter(candidate -> candidate.isActive())
                .orElseThrow(() -> new UnauthorizedException("Account not found or inactive"));

        String currentPassword = request.getCurrentPassword();
        if (currentPassword == null || currentPassword.isBlank()) {
            throw new BadRequestException("Current password is required");
        }
        boolean currentPasswordValid;
        try {
            currentPasswordValid = passwordEncoder.matches(currentPassword, user.getPasswordHash());
        } catch (IllegalArgumentException ex) {
            currentPasswordValid = false;
        }
        if (!currentPasswordValid) {
            throw new BadRequestException("Current password does not match");
        }

        String newPassword = request.getNewPassword();
        if (newPassword == null || newPassword.length() < 12 || newPassword.length() > 100) {
            throw new BadRequestException("New password must be between 12 and 100 characters");
        }
        if (passwordEncoder.matches(newPassword, user.getPasswordHash())) {
            throw new BadRequestException("New password must be different from the current password");
        }

        if (request.getNewUsername() != null && !request.getNewUsername().isBlank()) {
            user.setUsername(request.getNewUsername().trim());
        }
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setCredentialsUpdatedAt(Instant.now());
        user.setUpdatedAt(Instant.now());
        userRepository.save(user);
    }
}
}