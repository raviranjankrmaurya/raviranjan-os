package com.raviranjan.os.security;

import com.raviranjan.os.domain.entity.AdminUser;
import com.raviranjan.os.domain.entity.Role;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class UserPrincipalTest {

    @Test
    void createUsesOnlyRolesAssignedToTheUser() {
        AdminUser user = new AdminUser();
        user.setId(UUID.randomUUID());
        user.setUsername("editor");
        user.setEmail("editor@example.test");
        user.setPasswordHash("not-used-by-this-test");
        user.setActive(true);

        Role editorRole = new Role();
        editorRole.setName("ROLE_EDITOR");
        user.setRoles(Set.of(editorRole));

        UserPrincipal principal = UserPrincipal.create(user);
        Set<String> authorities = principal.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.toSet());

        assertEquals(Set.of("ROLE_EDITOR"), authorities);
        assertFalse(authorities.contains("ROLE_ADMIN"));
        assertFalse(authorities.contains("ROLE_SUPER_ADMIN"));
        assertTrue(principal.isEnabled());
    }

    @Test
    void roleNamesWithoutPrefixAreNormalized() {
        AdminUser user = new AdminUser();
        user.setId(UUID.randomUUID());
        user.setUsername("member");
        user.setEmail("member@example.test");
        user.setPasswordHash("not-used-by-this-test");
        user.setActive(false);

        Role memberRole = new Role();
        memberRole.setName("member");
        user.setRoles(Set.of(memberRole));

        UserPrincipal principal = UserPrincipal.create(user);

        assertEquals(Set.of("ROLE_MEMBER"), principal.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.toSet()));
        assertFalse(principal.isEnabled());
    }
}
