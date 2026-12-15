package com.raviranjan.os.security;

import com.raviranjan.os.domain.entity.AdminUser;
import com.raviranjan.os.repository.AdminUserRepository;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class CustomUserDetailsService implements UserDetailsService {

    private final AdminUserRepository adminUserRepository;

    public CustomUserDetailsService(AdminUserRepository adminUserRepository) {
        this.adminUserRepository = adminUserRepository;
    }

    @Override
    public UserDetails loadUserByUsername(String usernameOrEmail) throws UsernameNotFoundException {
        AdminUser user = adminUserRepository.findByUsernameAndDeletedAtIsNull(usernameOrEmail)
                .or(() -> adminUserRepository.findByEmailAndDeletedAtIsNull(usernameOrEmail))
                .orElseThrow(() -> new UsernameNotFoundException("User not found"));

        if (!user.isActive()) {
            throw new UsernameNotFoundException("User is inactive");
        }
        return UserPrincipal.create(user);
    }

    public UserDetails loadUserById(UUID id) throws UsernameNotFoundException {
        AdminUser user = adminUserRepository.findById(id)
                .filter(candidate -> candidate.getDeletedAt() == null && candidate.isActive())
                .orElseThrow(() -> new UsernameNotFoundException("User not found or inactive"));

        return UserPrincipal.create(user);
    }
}
